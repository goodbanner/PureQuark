#pragma once
#include "SubtitlePacketAbi.h"

namespace subtitle_probe {
// FFmpeg 6 public subtitle ABI; AVCodecContext stays opaque.
    struct SubtitleRect {
        // Keep unused fields in place to preserve FFmpeg's struct layout.
        [[maybe_unused]] int x, y, width, height, colors;
        uint8_t* data[4];
        [[maybe_unused]] int lines[4];
        int type;
        char* text;
        char* ass;
        [[maybe_unused]] int flags;
    };
    struct Subtitle {
        uint16_t format;
        uint32_t start, end;
        unsigned count;
        SubtitleRect** rects;
        int64_t pts;
    };
    struct DecoderApi {
        Parameters* (*allocateParameters)();
        int (*copyParameters)(Parameters*, const Parameters*);
        void (*freeParameters)(Parameters**);
        const void* (*findDecoder)(int);
        void* (*allocateContext)(const void*);
        int (*parametersToContext)(void*, const Parameters*);
        int (*setRational)(void*, const char*, Rational, int);
        int (*openCodec)(void*, const void*, void**);
        int (*decode)(void*, Subtitle*, int*, const Packet*);
        void (*freeSubtitle)(Subtitle*);
        void (*freeContext)(void**);
        int (*makeWritable)(Packet*);
        int64_t (*rescale)(int64_t, Rational, Rational);
    };
    extern DecoderApi decoderApi;
    bool resolveDecoder(void* handle);
    bool textCodec(const std::string& codec);
    Parameters* copyParameters(const Parameters* source);
    struct DecodedCue {
        int result = 0;
        unsigned rects = 0;
        uint64_t bytes = 0;
        std::string text;
        int64_t startUs = INT64_MIN, endUs = INT64_MIN;
        bool got = false, clear = false, valid = true, expectedText = false;
    };
    class SubtitleDecoder {
    public:
        ~SubtitleDecoder();
        SubtitleDecoder() = default;
        SubtitleDecoder(const SubtitleDecoder&) = delete;
        SubtitleDecoder& operator=(const SubtitleDecoder&) = delete;
        bool open(const Parameters* parameters, Rational timeBase);
        DecodedCue decode(Packet* packet, const char* expected = nullptr);
    private:
        void* context = nullptr;
        int codec = 0;
        Rational timeBase{};
    };
    std::string checkDecoder(const char* fixture);

// Bounded copies go to one worker. No borrowed host pointers survive offerDecode.
    void startDecode(int secondary);
    void cancelDecode(int reason); // 1 stop, 2 seek, 3 close, 4 ambiguous
// Seek recovery is enabled only by the manual live preview. No media is reopened.
    uint64_t requestDecodeSeek();
    uint64_t beginNativeDecodeSeek();
    void endNativeDecodeSeek(uint64_t session, int result);
    bool resumeDecodeSeek(uint64_t epoch);
    uint64_t decodeEpoch();
    void offerDecode(Format* format, Packet* packet, const Packet& value, Rational timeBase, uint64_t epoch);
    std::string decoderReport();
// Version 2: version/state, uint64 epoch, count, length-prefixed UTF-8 events.
// Never log or persist this byte vector. try_lock returns status -1 when busy.
    std::vector<uint8_t> drainDecoded();
    void enableDecodedOutput(bool enabled);
}  // namespace subtitle_probe
