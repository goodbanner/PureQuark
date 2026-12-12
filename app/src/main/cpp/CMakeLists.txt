cmake_minimum_required(VERSION 3.22.1)
project(purequark_subtitle_probe LANGUAGES CXX)

add_library(purequark_subtitle_probe SHARED
    SubtitlePacketBridge.cpp SubtitlePacketAbi.cpp SubtitlePacketObserver.cpp SubtitlePacketLibrary.cpp
    SubtitleDecoder.cpp SubtitleDecodeWorker.cpp)
set_target_properties(purequark_subtitle_probe PROPERTIES
    CXX_STANDARD 17 CXX_STANDARD_REQUIRED YES CXX_EXTENSIONS NO)
target_compile_options(purequark_subtitle_probe PRIVATE
    -Wall -Wextra -Werror -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_libraries(purequark_subtitle_probe PRIVATE dl)
target_link_options(purequark_subtitle_probe PRIVATE "-Wl,-z,max-page-size=16384")
