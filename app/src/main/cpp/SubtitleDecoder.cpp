#include "SubtitleDecoder.h"
#include <cstddef>
#include <cstring>
#include <dlfcn.h>

namespace subtitle_probe {
DecoderApi decoderApi{};
static_assert(sizeof(Subtitle) == 32 && offsetof(Subtitle, pts) == 24, "Unexpected subtitle ABI");
static_assert(offsetof(SubtitleRect, type) == 72 && offsetof(SubtitleRect, ass) == 88, "Unexpected subtitle rect ABI");
static_assert(offsetof(Packet, duration) == 64, "Unexpected packet duration ABI");
namespace {
template <typename T> bool symbol(void* handle, const char* name, T& target) {
    target = reinterpret_cast<T>(dlsym(handle, name));
    return target != nullptr;
}
bool boundedText(const char* source, std::string& text) {
    if (!source) return true;
    const auto length = strnlen(source, 65537);
    if (length > 65536) return false;
    text.assign(source, length);
    return true;
}
}  // namespace
bool resolveDecoder(void* handle) {
    bool ok = true;
#define RESOLVE(field, name) ok = symbol(handle, name, decoderApi.field) && ok
    RESOLVE(allocateParameters, "avcodec_parameters_alloc"); RESOLVE(copyParameters, "avcodec_parameters_copy");
    RESOLVE(freeParameters, "avcodec_parameters_free"); RESOLVE(findDecoder, "avcodec_find_decoder");
    RESOLVE(allocateContext, "avcodec_alloc_context3"); RESOLVE(parametersToContext, "avcodec_parameters_to_context");
    RESOLVE(setRational, "av_opt_set_q"); RESOLVE(openCodec, "avcodec_open2");
    RESOLVE(decode, "avcodec_decode_subtitle2"); RESOLVE(freeSubtitle, "avsubtitle_free");
    RESOLVE(freeContext, "avcodec_free_context"); RESOLVE(makeWritable, "av_packet_make_writable");
    RESOLVE(rescale, "av_rescale_q");
#undef RESOLVE
    return ok;
}
bool textCodec(const std::string& name) { return name == "subrip" || name == "mov_text"; }
Parameters* copyParameters(const Parameters* source) {
    struct Prefix { int type, codec; uint32_t tag; uint8_t* extra; int extraSize; } prefix{};
    if (!readMemory(source, &prefix, sizeof(prefix)) || prefix.type != 3 ||
        prefix.extraSize < 0 || prefix.extraSize > 65536 || !textCodec(api.codecName(prefix.codec))) return nullptr;
    auto* copy = decoderApi.allocateParameters();
    if (copy && decoderApi.copyParameters(copy, source) < 0) decoderApi.freeParameters(&copy);
    return copy;
}
SubtitleDecoder::~SubtitleDecoder() { if (context) decoderApi.freeContext(&context); }
bool SubtitleDecoder::open(const Parameters* parameters, Rational base) {
    if (context || !parameters || parameters->type != 3 || base.num <= 0 || base.den <= 0) return false;
    codec = parameters->codec;
    if (!textCodec(api.codecName(codec))) return false;
    const auto* decoder = decoderApi.findDecoder(codec);
    if (!decoder) return false;
    context = decoderApi.allocateContext(decoder);
    timeBase = base;
    return context && decoderApi.parametersToContext(context, parameters) >= 0 &&
        decoderApi.setRational(context, "pkt_timebase", base, 0) >= 0 &&
        decoderApi.openCodec(context, decoder, nullptr) >= 0;
}
DecodedCue SubtitleDecoder::decode(Packet* packet, const char* expected) {
    DecodedCue cue;
    Packet value{};
    if (!context || !readObject(packet, value)) { cue.valid = false; return cue; }
    Subtitle subtitle{};
    int got = 0;
    cue.result = decoderApi.decode(context, &subtitle, &got, packet);
    cue.got = got != 0;
    if (cue.result < 0 || subtitle.count > 128 || (subtitle.count && !subtitle.rects)) cue.valid = false;
    std::string payload;
    if (cue.valid && got) for (unsigned i = 0; i < subtitle.count; ++i) {
        const auto* rect = subtitle.rects[i];
        if (!rect || (rect->type != 2 && rect->type != 3)) { cue.valid = false; break; }
        std::string text;
        if (!boundedText(rect->type == 3 ? rect->ass : rect->text, text)) { cue.valid = false; break; }
        if (rect->type == 3) {
            std::size_t offset = 0;
            for (int field = 0; field < (text.rfind("Dialogue: ", 0) == 0 ? 9 : 8); ++field) {
                const auto comma = text.find(',', offset);
                if (comma == std::string::npos) { cue.valid = false; break; }
                offset = comma + 1;
            }
            if (!cue.valid) break;
            text.erase(0, offset);
            while (!text.empty() && (text.back() == '\r' || text.back() == '\n')) text.pop_back();
        }
        if (payload.size() + text.size() > 65536) { cue.valid = false; break; }
        payload += text;
        if (!text.empty()) cue.rects++;
    }
    cue.bytes = payload.size();
    cue.expectedText = expected && payload == expected;
    cue.text = std::move(payload);
    // mov_text's two zero bytes explicitly clear the previous caption; FFmpeg
    // intentionally returns no AVSubtitle for them. They are not text cues.
    cue.clear = std::strcmp(api.codecName(codec), "mov_text") == 0 && value.size == 2 && value.data &&
        value.data[0] == 0 && value.data[1] == 0 && cue.result >= 0 && !got;
    const auto pts = got ? subtitle.pts : value.pts == INT64_MIN ? INT64_MIN :
        decoderApi.rescale(value.pts, timeBase, Rational{1, 1000000});
    constexpr int64_t limit = 7LL * 24 * 3600 * 1000000;
    if (pts != INT64_MIN && pts >= -limit && pts <= limit) {
        cue.startUs = pts + (got ? static_cast<int64_t>(subtitle.start) * 1000 : 0);
        if (got && subtitle.end != UINT32_MAX && subtitle.end > subtitle.start)
            cue.endUs = pts + static_cast<int64_t>(subtitle.end) * 1000;
    }
    if (got && subtitle.count == 0) cue.clear = true;
    decoderApi.freeSubtitle(&subtitle);
    return cue;
}
std::string checkDecoder(const char* fixture) {
    Format* input = nullptr;
    if (api.open(&input, fixture, nullptr, nullptr) < 0 || !input) {
        if (input) api.close(&input);
        return "state=failed reason=decoder_fixture_open";
    }
    Format header{};
    std::vector<Stream> streams;
    std::vector<Parameters> parameters;
    bool ok = inspectStreams(input, header, streams, parameters) && header.count == 3 &&
        sameString(api.codecName(parameters[2].codec), "subrip");
    auto* copy = ok ? copyParameters(streams[2].parameters) : nullptr;
    SubtitleDecoder decoder;
    ok = copy && decoder.open(copy, streams[2].timeBase);
    if (copy) decoderApi.freeParameters(&copy);
    auto* packet = api.allocatePacket();
    ok = ok && packet;
    int cues = 0;
    const char* expected[]{"PQ 中文一", "PQ 中文二"};
    const int64_t starts[]{1000000, 4000000}, ends[]{3500000, 5500000};
    if (ok) for (int i = 0; i < 128 && api.read(input, packet) >= 0; ++i) {
        if (packet->stream != 2) continue;
        if (cues >= 2) { ok = false; break; }
        auto cue = decoder.decode(packet, expected[cues]);
        if (!cue.valid || !cue.got || !cue.expectedText || cue.startUs != starts[cues] || cue.endUs != ends[cues]) {
            ok = false; break;
        }
        cues++;
    }
    api.freePacket(&packet);
    api.close(&input);
    if (!ok || cues != 2) return "state=unsupported reason=subtitle_decoder_fixture";
    return "state=ready decoderFixture=subrip cues=2 exactText=true exactTimes=true codecContext=independent";
}
}  // namespace subtitle_probe
