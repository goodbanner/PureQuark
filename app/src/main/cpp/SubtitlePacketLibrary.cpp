#include "SubtitlePacketLibrary.h"

#include <android/dlext.h>
#include <array>
#include <cstring>
#include <dlfcn.h>
#include <link.h>
#include <mutex>

namespace subtitle_probe {
namespace {
using LoaderOpen = void* (*)(const char*, int, const android_dlextinfo*, const void*);
constexpr const char* names[]{"libffmpeg.so", "libapolloffmpeg.so"};
struct Library { std::string path; const void* caller = nullptr; };
struct Inventory {
    std::array<Library, 8> ffmpeg{}, player{};
    unsigned ffmpegCount = 0, playerCount = 0;
    bool overflow = false;
};
std::mutex callbackLock;
std::array<void*, 8> callbacks{};
unsigned callbackCount = 0;
bool callbackOverflow = false;
std::string resolution = "lookup=not_attempted";
void* cached = nullptr;

const char* baseName(const char* name) {
    if (!name) return "";
    const char* base = strrchr(name, '/');
    return base ? base + 1 : name;
}
bool ffmpegName(const char* path) {
    const char* base = baseName(path);
    return strcmp(base, names[0]) == 0 || strcmp(base, names[1]) == 0;
}
bool exportsMatch(void* handle) {
    return handle && dlsym(handle, "av_read_frame") && dlsym(handle, "avformat_version") &&
        dlsym(handle, "avcodec_version") && dlsym(handle, "avformat_open_input");
}
int inventory(dl_phdr_info* info, std::size_t, void* data) {
    auto& out = *static_cast<Inventory*>(data);
    const bool isFfmpeg = ffmpegName(info->dlpi_name);
    if (!isFfmpeg && strcmp(baseName(info->dlpi_name), "libu3player.so")) return 0;
    auto& list = isFfmpeg ? out.ffmpeg : out.player;
    auto& count = isFfmpeg ? out.ffmpegCount : out.playerCount;
    if (count == list.size()) { out.overflow = true; return 0; }
    auto& entry = list[count++];
    entry.path = info->dlpi_name;
    for (unsigned i = 0; i < info->dlpi_phnum; ++i) {
        const auto& segment = info->dlpi_phdr[i];
        if (segment.p_type == PT_LOAD && (segment.p_flags & PF_X) && segment.p_memsz) {
            entry.caller = reinterpret_cast<void*>(info->dlpi_addr + segment.p_vaddr);
            break;
        }
    }
    return 0;
}
}  // namespace

void observeLibraryLoad(const char* name, void* handle) {
    if (!handle || !ffmpegName(name)) return;
    std::lock_guard guard(callbackLock);
    for (unsigned i = 0; i < callbackCount; ++i) if (callbacks[i] == handle) return;
    if (callbackCount == callbacks.size()) callbackOverflow = true;
    else callbacks[callbackCount++] = handle;
}

void* findLoadedFfmpeg() {
    if (cached) return cached;
    Inventory found;
    dl_iterate_phdr(inventory, &found);
    void* libdl = dlopen("libdl.so", RTLD_NOW | RTLD_NOLOAD);
    auto loader = reinterpret_cast<LoaderOpen>(libdl ? dlsym(libdl, "__loader_android_dlopen_ext") : nullptr);
    void* match = nullptr;
    void* identity = nullptr;
    unsigned attempts = 0, matches = 0;
    bool ambiguous = false;
    bool borrowed = false;
    const char* route = "none";
    auto consider = [&](void* handle, const char* method) {
        if (!handle) return;
        if (!exportsMatch(handle)) { dlclose(handle); return; }
        void* symbol = dlsym(handle, "av_read_frame");
        if (identity == symbol) { dlclose(handle); return; }
        matches++;
        if (match) { ambiguous = true; dlclose(handle); return; }
        match = handle; identity = symbol; route = method;
    };
    for (const char* name : names) { attempts++; consider(dlopen(name, RTLD_NOW | RTLD_NOLOAD), "module_scope"); }
    for (unsigned i = 0; i < found.ffmpegCount; ++i) {
        const auto& entry = found.ffmpeg[i];
        attempts++; consider(dlopen(entry.path.c_str(), RTLD_NOW | RTLD_NOLOAD), "mapped_path");
        // Same mechanism as QAuxiliary linker_utils.cc: use a mapped executable
        // address as the caller to request the defining library's namespace.
        if (loader && entry.caller) {
            attempts++;
            consider(loader(entry.path.c_str(), RTLD_NOW | RTLD_NOLOAD, nullptr, entry.caller), "defining_scope");
        }
    }
    if (loader) for (unsigned i = 0; i < found.playerCount; ++i) for (const char* name : names) {
        if (!found.player[i].caller) continue;
        attempts++;
        consider(loader(name, RTLD_NOW | RTLD_NOLOAD, nullptr, found.player[i].caller), "player_scope");
    }
    // Framework callback handles are borrowed; use them only if direct lookup
    // could not recover a unique owned reference. No callback handle is closed.
    bool callbackTooMany = false;
    std::array<void*, 8> recorded{};
    unsigned recordedCount = 0;
    {
        std::lock_guard guard(callbackLock);
        callbackTooMany = callbackOverflow;
        recorded = callbacks;
        recordedCount = callbackCount;
    }
    for (unsigned i = 0; i < recordedCount; ++i) if (exportsMatch(recorded[i])) {
        void* symbol = dlsym(recorded[i], "av_read_frame");
        if (identity && identity != symbol) { ambiguous = true; matches++; }
        if (!identity) { match = recorded[i]; identity = symbol; matches++; route = "framework_callback"; borrowed = true; }
    }
    resolution = "lookup=" + std::string(route) + " mappedFfmpeg=" + std::to_string(found.ffmpegCount) +
        " mappedPlayers=" + std::to_string(found.playerCount) + " loaderApi=" + (loader ? "available" : "missing") +
        " callbackHandles=" + std::to_string(recordedCount) +
        " attempts=" + std::to_string(attempts) + " definitions=" + std::to_string(matches) +
        " ambiguous=" + std::to_string(ambiguous) + " overflow=" + std::to_string(found.overflow || callbackTooMany);
    if (libdl) dlclose(libdl);
    if (!ambiguous && !found.overflow && !callbackTooMany) cached = match;
    else if (match && !borrowed) dlclose(match);
    return cached;
}
std::string libraryResolution() { return resolution; }
}  // namespace subtitle_probe
