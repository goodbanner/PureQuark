#pragma once

#include <string>

namespace subtitle_probe {
void observeLibraryLoad(const char* name, void* handle);
// Returns only an already loaded, unique FFmpeg library. Never loads media or SO files.
void* findLoadedFfmpeg();
std::string libraryResolution();
}  // namespace subtitle_probe
