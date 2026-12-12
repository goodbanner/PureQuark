#include "SubtitlePacketAbi.h"

#include <algorithm>
#include <cstddef>
#include <cstring>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

namespace subtitle_probe {
Api api{};
static_assert(offsetof(Format, count) == 44 && offsetof(Format, url) == 56,
              "Unexpected FFmpeg format prefix layout");
static_assert(offsetof(Stream, parameters) == 16 && offsetof(Stream, timeBase) == 32,
              "Unexpected FFmpeg stream prefix layout");
static_assert(offsetof(Packet, size) == 32 && offsetof(Packet, stream) == 36,
              "Unexpected FFmpeg packet prefix layout");

// Invalid or changed host pointers must fail the diagnostic, not crash playback.
// No /proc memory files, signal handlers, or borrowed-pointer retention.
bool readMemory(const void* source, void* destination, std::size_t bytes) {
    if (!source || !destination || !bytes) return false;
    iovec local{destination, bytes};
    iovec remote{const_cast<void*>(source), bytes};
    return syscall(__NR_process_vm_readv, getpid(), &local, 1, &remote, 1, 0) == static_cast<ssize_t>(bytes);
}

bool sameString(const char* source, const std::string& expected) {
    if (!source || expected.empty() || expected.size() > 32768) return false;
    char chunk[128];
    for (std::size_t offset = 0; offset < expected.size(); offset += sizeof(chunk)) {
        const std::size_t size = std::min(sizeof(chunk), expected.size() - offset);
        if (!readMemory(source + offset, chunk, size) || memcmp(chunk, expected.data() + offset, size)) return false;
    }
    char terminator;
    return readMemory(source + expected.size(), &terminator, 1) && terminator == 0;
}

SourceRelation sourceRelation(const char* source, const std::string& expected) {
    if (sameString(source, expected)) return SourceRelation::Exact;
    char prefix[6];
    if (readMemory(source, prefix, sizeof(prefix)) && memcmp(prefix, "cache:", sizeof(prefix)) == 0 &&
        sameString(source + sizeof(prefix), expected)) return SourceRelation::CacheWrapped;
    return SourceRelation::Different;
}

const char* sourceKind(const char* source) {
    if (!source) return "absent";
    char first;
    if (!readMemory(source, &first, 1)) return "unreadable";
    if (!first) return "empty";
    if (first == '/') return "absolute_path";
    char prefix[8];
    for (const char* value : {"cache:", "https://", "http://", "file:"}) {
        const auto length = strlen(value);
        if (readMemory(source, prefix, length) && memcmp(prefix, value, length) == 0) {
            if (length == 6) return "cache";
            if (length == 8) return "https";
            if (length == 7) return "http";
            return "file";
        }
    }
    return "other";
}

bool inspectStreams(Format* format, Format& header, std::vector<Stream>& streams, std::vector<Parameters>& parameters) {
    if (!readObject(format, header) || !header.avClass || !header.input || !header.streams ||
        header.count == 0 || header.count > kMaxStreams) return false;
    std::vector<Stream*> pointers(header.count);
    if (!readMemory(header.streams, pointers.data(), header.count * sizeof(void*))) return false;
    streams.resize(header.count);
    parameters.resize(header.count);
    for (unsigned i = 0; i < header.count; ++i) {
        if (!readObject(pointers[i], streams[i]) || streams[i].index != static_cast<int>(i) ||
            !readObject(streams[i].parameters, parameters[i]) || parameters[i].type < 0 ||
            parameters[i].type > 4 || parameters[i].codec <= 0 ||
            streams[i].timeBase.num <= 0 || streams[i].timeBase.den <= 0) return false;
    }
    return true;
}

std::string checkAbi(const char* fixture) {
    if ((api.formatVersion() >> 16) != 60 || (api.codecVersion() >> 16) != 60 ||
        (api.utilVersion() >> 16) != 58) return "state=unsupported reason=abi_major";
    int sentinel = 2468, copied = 0;
    if (!readObject(&sentinel, copied) || copied != sentinel) return "state=unsupported reason=self_memory_read_denied";
    Format* temporary = api.allocateFormat();
    if (!temporary) return "state=failed reason=allocation";
    Stream* first = api.newStream(temporary, nullptr);
    Stream* second = api.newStream(temporary, nullptr);
    Format format{};
    Stream a{}, b{};
    Stream* pointers[2]{};
    bool ok = first && second && readObject(temporary, format) && format.count == 2 &&
        readMemory(format.streams, pointers, sizeof(pointers)) && pointers[0] == first && pointers[1] == second &&
        readObject(first, a) && readObject(second, b) && a.index == 0 && b.index == 1 && a.parameters && b.parameters;
    api.freeFormat(temporary);
    if (!ok) return "state=unsupported reason=format_stream_prefix";

    Packet* packet = api.allocatePacket();
    Packet* clone = nullptr;
    Packet original{}, duplicate{};
    ok = packet && api.newPacket(packet, 7) == 0 && readObject(packet, original) && original.size == 7 && original.data;
    if (ok) {
        clone = api.clonePacket(packet);
        ok = clone && readObject(clone, duplicate) && duplicate.size == 7 && duplicate.data == original.data;
    }
    api.freePacket(&clone);
    api.freePacket(&packet);
    if (!ok) return "state=unsupported reason=packet_prefix";

    // One explicit module-owned, local-only open. It is not the remote media
    // and it runs BEFORE the host observation window. No find_stream_info drain.
    Format* input = nullptr;
    if (api.open(&input, fixture, nullptr, nullptr) < 0 || !input) {
        if (input) api.close(&input);
        return "state=failed reason=fixture_open";
    }
    std::vector<Stream> streams;
    std::vector<Parameters> parameters;
    ok = inspectStreams(input, format, streams, parameters) && format.count == 3;
    if (ok) ok = parameters[0].type == 0 && parameters[1].type == 3 && parameters[2].type == 3 &&
        sameString(api.codecName(parameters[1].codec), "subrip") &&
        sameString(api.codecName(parameters[2].codec), "subrip");
    int counts[2]{};
    packet = api.allocatePacket();
    if (!packet) ok = false;
    if (ok && packet) for (int i = 0; i < 128; ++i) {
        if (api.read(input, packet) < 0) break;
        Packet value{};
        if (!readObject(packet, value) || value.stream < 0 || value.stream >= 3 || value.size < 0) { ok = false; break; }
        if (value.stream == 1 || value.stream == 2) counts[value.stream - 1]++;
    }
    api.freePacket(&packet);
    api.close(&input);
    if (!ok || counts[0] != 2 || counts[1] != 2) return "state=unsupported reason=fixture_stream_packet_validation";
    return "state=ready abi=60_60_58 fixtureTracks=2 fixturePackets=2,2 fixtureLocalOpens=1";
}
}  // namespace subtitle_probe
