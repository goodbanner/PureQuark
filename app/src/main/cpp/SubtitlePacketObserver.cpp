#include "SubtitlePacketAbi.h"
#include "SubtitleDecoder.h"

#include <atomic>
#include <array>
#include <chrono>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <sstream>

namespace subtitle_probe {
    namespace {
        constexpr int kContexts = 16;
        int64_t nowMs() {
            return std::chrono::duration_cast<std::chrono::milliseconds>(
                    std::chrono::steady_clock::now().time_since_epoch()).count();
        }
        struct TrackCount {
            int index = -1;
            std::string codec;
            uint64_t packets = 0, bytes = 0, selected = 0, unselected = 0;
            int64_t first = INT64_MIN, last = INT64_MIN;
            Rational timeBase{};
        };
        struct Capture {
            std::string source;
            int64_t started = 0;
            uintptr_t context = 0;
            uintptr_t seen[kContexts]{};
            int seenCount = 0, matches = 0, selected = -1, count = 0;
            uint64_t reads = 0, packets = 0, opens = 0, closeEvents = 0, errors = 0;
            int rejectedAbi = 0, rejectedSource = 0, rejectedTracks = 0;
            SourceRelation relation = SourceRelation::Different;
            const char* lastSourceKind = "unobserved";
            int metadataMatched = 0;
            uint64_t validatedEpoch = 0;
            bool ambiguous = false, overflow = false, closed = false, invalidated = false;
            std::vector<TrackCount> tracks;
            std::array<int, kMaxStreams> lookup{};
        };
        std::mutex lock;
        Capture capture;
        std::atomic<bool> active{false};
        std::atomic<uint64_t> skipped{0};
        std::atomic<uintptr_t> observedContext{0};
        decltype(Api::read) originalRead = nullptr;
        decltype(Api::open) originalOpen = nullptr;
        decltype(Api::close) originalClose = nullptr;
        decltype(Api::seek) originalSeek = nullptr;
        decltype(Api::seekFile) originalSeekFile = nullptr;
        bool installed = false;

        bool hostCaller(void* address) {
            Dl_info info{};
            if (!dladdr(address, &info) || !info.dli_fname) return false;
            const char* base = strrchr(info.dli_fname, '/');
            return strcmp(base ? base + 1 : info.dli_fname, "libu3player.so") == 0;
        }
        bool running() { return active.load(std::memory_order_relaxed); }

        bool matchContext(Format* context) {
            Format format{};
            std::vector<Stream> streams;
            std::vector<Parameters> parameters;
            if (!inspectStreams(context, format, streams, parameters)) { capture.rejectedAbi++; return false; }
            const auto relation = sourceRelation(format.url, capture.source);
            capture.lastSourceKind = sourceKind(format.url);
            int subtitleCount = 0;
            for (unsigned i = 0; i < format.count; ++i) if (parameters[i].type == 3) subtitleCount++;
            if (subtitleCount != capture.count) { capture.rejectedTracks++; return false; }
            for (int i = 0; i < capture.count; ++i) {
                auto& track = capture.tracks[i];
                if (track.index < 0 || track.index >= static_cast<int>(format.count) ||
                    parameters[track.index].type != 3 || !sameString(api.codecName(parameters[track.index].codec), track.codec)) {
                    capture.rejectedTracks++; return false;
                }
            }
            // Validate metadata even for a rejected URL, so zero counts are not confused
            // with missing tracks. Never accept metadata alone as source identity.
            capture.metadataMatched++;
            if (relation == SourceRelation::Different) { capture.rejectedSource++; return false; }
            capture.relation = relation;
            for (int i = 0; i < capture.count; ++i) capture.tracks[i].timeBase = streams[capture.tracks[i].index].timeBase;
            return true;
        }

        void observe(Format* context, Packet* packet, int result, uint64_t readEpoch) {
            std::unique_lock guard(lock, std::try_to_lock);
            if (!guard.owns_lock()) { skipped++; return; }
            if (!running()) return;
            const auto identity = reinterpret_cast<uintptr_t>(context);
            bool seen = false;
            for (int i = 0; i < capture.seenCount; ++i) if (capture.seen[i] == identity) seen = true;
            if (!seen) {
                if (capture.seenCount == kContexts) { capture.overflow = true; cancelDecode(4); return; }
                capture.seen[capture.seenCount++] = identity;
                if (matchContext(context)) {
                    capture.matches++;
                    if (capture.context && capture.context != identity) { capture.ambiguous = true; cancelDecode(4); }
                    else { capture.context = identity; capture.validatedEpoch = readEpoch; observedContext.store(identity); }
                }
            }
            if (capture.context != identity || capture.ambiguous || capture.closed || capture.overflow || capture.invalidated) return;
            const auto epoch = decodeEpoch();
            if (readEpoch != epoch) return;
            if (capture.validatedEpoch != epoch) {
                if (!matchContext(context)) { capture.invalidated = true; cancelDecode(13); return; }
                capture.validatedEpoch = epoch;
            }
            capture.reads++;
            if (result < 0) return;
            Packet value{};
            if (!readObject(packet, value) || value.size < 0 || value.size > 64 * 1024 * 1024) { capture.errors++; return; }
            capture.packets++;
            if (value.stream < 0 || static_cast<unsigned>(value.stream) >= kMaxStreams) { capture.errors++; return; }
            const int slot = capture.lookup[value.stream];
            if (slot >= 0) {
                auto& track = capture.tracks[slot];
                track.packets++;
                track.bytes += value.size;
                offerDecode(context, packet, value, track.timeBase, readEpoch);
                if (capture.selected >= 0) {
                    if (capture.selected == track.index) track.selected++;
                    else track.unselected++;
                }
                if (value.pts != INT64_MIN) {
                    if (track.first == INT64_MIN) track.first = value.pts;
                    track.last = value.pts;
                }
            }
        }

        __attribute__((noinline)) int readHook(Format* context, Packet* packet) {
            void* caller = __builtin_extract_return_addr(__builtin_return_address(0));
            const auto epoch = decodeEpoch();
            const int result = originalRead(context, packet);
            if (running() && hostCaller(caller)) observe(context, packet, result, epoch);
            return result;
        }
        __attribute__((noinline)) int openHook(Format** context, const char* url, const void* format, void** options) {
            void* caller = __builtin_extract_return_addr(__builtin_return_address(0));
            if (running() && hostCaller(caller)) {
                std::unique_lock guard(lock, std::try_to_lock);
                if (guard.owns_lock() && running()) capture.opens++; else skipped++;
            }
            return originalOpen(context, url, format, options);
        }
        __attribute__((noinline)) void closeHook(Format** context) {
            if (running()) {
                Format* pointer = nullptr;
                if (readObject(context, pointer)) {
                    if (observedContext.load() == reinterpret_cast<uintptr_t>(pointer)) cancelDecode(3);
                    std::unique_lock guard(lock, std::try_to_lock);
                    if (guard.owns_lock() && running() && capture.context == reinterpret_cast<uintptr_t>(pointer)) {
                        capture.closed = true;
                        capture.closeEvents++;
                    }
                }
            }
            originalClose(context);
        }
        __attribute__((noinline)) int seekHook(Format* context, int index, int64_t timestamp, int flags) {
            const auto session = running() && observedContext.load() == reinterpret_cast<uintptr_t>(context) ? beginNativeDecodeSeek() : 0;
            const int result = originalSeek(context, index, timestamp, flags);
            if (session) endNativeDecodeSeek(session, result);
            return result;
        }
        __attribute__((noinline)) int seekFileHook(Format* context, int index, int64_t minimum,
                                                   int64_t timestamp, int64_t maximum, int flags) {
            const auto session = running() && observedContext.load() == reinterpret_cast<uintptr_t>(context) ? beginNativeDecodeSeek() : 0;
            const int result = originalSeekFile(context, index, minimum, timestamp, maximum, flags);
            if (session) endNativeDecodeSeek(session, result);
            return result;
        }
    }  // namespace

    bool installObserver(Hook hook) {
        if (installed) return true;
        // Any partial success is left as an idle pass-through. Never unhook while a
        // host worker might be executing the trampoline.
        if (!originalRead && hook(reinterpret_cast<void*>(api.read), reinterpret_cast<void*>(readHook),
                                  reinterpret_cast<void**>(&originalRead)) != 0) return false;
        if (!originalOpen && hook(reinterpret_cast<void*>(api.open), reinterpret_cast<void*>(openHook),
                                  reinterpret_cast<void**>(&originalOpen)) != 0) return false;
        if (!originalClose && hook(reinterpret_cast<void*>(api.close), reinterpret_cast<void*>(closeHook),
                                   reinterpret_cast<void**>(&originalClose)) != 0) return false;
        if (!originalSeek && hook(reinterpret_cast<void*>(api.seek), reinterpret_cast<void*>(seekHook),
                                  reinterpret_cast<void**>(&originalSeek)) != 0) return false;
        if (!originalSeekFile && hook(reinterpret_cast<void*>(api.seekFile), reinterpret_cast<void*>(seekFileHook),
                                      reinterpret_cast<void**>(&originalSeekFile)) != 0) return false;
        installed = originalRead && originalOpen && originalClose && originalSeek && originalSeekFile;
        return installed;
    }

    std::string begin(const std::string& source, const int* indexes, const std::string* codecs, int count, int selected, int secondary) {
        active.store(false);
        std::lock_guard guard(lock);
        capture = Capture{};
        observedContext.store(0);
        startDecode(-1);
        skipped.store(0);
        if (!installed || source.empty() || !indexes || !codecs || count < 2) return "state=failed reason=not_ready_or_tracks";
        if (static_cast<unsigned>(count) > kMaxStreams) return "state=unsupported reason=container_stream_budget maximum=" + std::to_string(kMaxStreams);
        capture.lookup.fill(-1);
        capture.tracks.resize(count);
        for (int i = 0; i < count; ++i) {
            if (indexes[i] < 0 || static_cast<unsigned>(indexes[i]) >= kMaxStreams || codecs[i].empty() || codecs[i].size() > 64)
                return "state=failed reason=invalid_track";
            if (capture.lookup[indexes[i]] >= 0) return "state=failed reason=duplicate_track";
            capture.lookup[indexes[i]] = i;
            capture.tracks[i].index = indexes[i];
            capture.tracks[i].codec = codecs[i];
        }
        if (secondary >= 0) {
            if (secondary == selected || static_cast<unsigned>(secondary) >= kMaxStreams ||
                capture.lookup[secondary] < 0 || !textCodec(capture.tracks[capture.lookup[secondary]].codec))
                return "state=failed reason=secondary_track";
        }
        startDecode(secondary);
        capture.source = source;
        capture.started = nowMs();
        capture.selected = selected;
        capture.count = count;
        active.store(true);
        return "state=armed lifetime=session timeLimit=none scope=verified_source_and_all_embedded_tracks sourcePolicy=exact_or_single_cache_wrapper moduleRemoteOpens=0 tracks=" + std::to_string(count);
    }
    std::string report(bool stop) {
        if (stop) { active.store(false); cancelDecode(1); }
        std::lock_guard guard(lock);
        std::ostringstream out;
        out << "state=" << (capture.ambiguous ? "ambiguous" : capture.overflow ? "overflow" : capture.invalidated ? "source_changed" : capture.closed ? "closed" :
                                                                                                                                       capture.matches == 1 ? "matched" : "unmatched")
            << " running=" << running() << " contexts=" << capture.seenCount << " matchedContexts=" << capture.matches
            << " elapsedMs=" << (capture.started ? nowMs() - capture.started : 0)
            << " reads=" << capture.reads << " packets=" << capture.packets << " observedHostOpens=" << capture.opens
            << " closeEvents=" << capture.closeEvents << " skipped=" << skipped.load() << " errors=" << capture.errors
            << " rejectedAbi=" << capture.rejectedAbi << " rejectedSource=" << capture.rejectedSource
            << " rejectedTracks=" << capture.rejectedTracks
            << " sourceMatch=" << (capture.relation == SourceRelation::Exact ? "exact" :
                                   capture.relation == SourceRelation::CacheWrapped ? "cache_exact" : "none")
            << " nativeSourceKind=" << capture.lastSourceKind << " metadataMatched=" << capture.metadataMatched
            << " moduleRemoteOpens=0 selectionAttribution=hint";
        for (int i = 0; i < capture.count; ++i) {
            const auto& track = capture.tracks[i];
            out << "\nstream=" << track.index << " codec=" << track.codec << " packets=" << track.packets
                << " bytes=" << track.bytes << " selectedHintPackets=" << track.selected
                << " unselectedHintPackets=" << track.unselected << " firstPts=" << track.first << " lastPts=" << track.last
                << " timeBase=" << track.timeBase.num << '/' << track.timeBase.den;
        }
        out << decoderReport();
        if (stop) capture.source.clear();
        return out.str();
    }
}  // namespace subtitle_probe
