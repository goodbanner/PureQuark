#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

// Read-only prefixes of FFmpeg 6's public ABI; checked against host-allocated
// objects and a two-track local fixture before any live observation is enabled.
namespace subtitle_probe {
// Corrupt-header/read budget for ALL container streams, not a subtitle count.
    constexpr unsigned kMaxStreams = 256;
    struct Rational { int num, den; };
    struct Packet {
        void* buffer;
        int64_t pts, dts;
        uint8_t* data;
        int size, stream;
        int flags;
        void* sideData;
        int sideDataCount;
        int64_t duration;
    };
    struct Parameters { int type, codec; };
    struct Stream {
        const void* avClass;
        int index, id;
        Parameters* parameters;
        void* privateData;
        Rational timeBase;
    };
    struct Format {
        const void* avClass;
        const void* input;
        const void* output;
        void* privateData;
        void* io;
        int flags;
        unsigned count;
        Stream** streams;
        char* url;
        int64_t start, duration;
    };
    struct Api {
        unsigned (*formatVersion)();
        unsigned (*codecVersion)();
        unsigned (*utilVersion)();
        Format* (*allocateFormat)();
        void (*freeFormat)(Format*);
        Stream* (*newStream)(Format*, const void*);
        Packet* (*allocatePacket)();
        int (*newPacket)(Packet*, int);
        Packet* (*clonePacket)(const Packet*);
        void (*freePacket)(Packet**);
        int (*read)(Format*, Packet*);
        int (*open)(Format**, const char*, const void*, void**);
        void (*close)(Format**);
        const char* (*codecName)(int);
        int (*seek)(Format*, int, int64_t, int);
        int (*seekFile)(Format*, int, int64_t, int64_t, int64_t, int);
    };
    using Hook = int (*)(void*, void*, void**);
    extern Api api;

    bool readMemory(const void* source, void* destination, std::size_t bytes);
    template <typename T> bool readObject(const T* source, T& value) {
        return readMemory(source, &value, sizeof(T));
    }
    bool sameString(const char* source, const std::string& expected);
// Only wrappers established by the Apollo open-input path may preserve identity.
    enum class SourceRelation { Different, Exact, CacheWrapped };
    SourceRelation sourceRelation(const char* source, const std::string& expected);
    const char* sourceKind(const char* source);
    bool inspectStreams(Format* format, Format& header, std::vector<Stream>& streams, std::vector<Parameters>& parameters);
    std::string checkAbi(const char* fixture);
    bool installObserver(Hook hook);
    std::string begin(const std::string& source, const int* indexes, const std::string* codecs, int count, int selected,
                      int secondary = -1);
    std::string report(bool stop);
}  // namespace subtitle_probe
