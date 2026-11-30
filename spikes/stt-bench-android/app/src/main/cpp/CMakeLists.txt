cmake_minimum_required(VERSION 3.22)
project(whispercpp_jni C CXX)

# whisper.cpp is a pinned source dependency, fetched at configure time into a gitignored
# directory (spikes/stt-bench-android/third_party/). Bump WHISPER_CPP_TAG to update.
# v1.9.5 is what `brew install whisper-cpp` runs in the desktop eval, so decoding matches eval/.
set(WHISPER_CPP_TAG "v1.9.5")
set(FETCHCONTENT_BASE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)      # cross-compiling: never probe the host CPU
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)      # ggml's own thread pool; no libomp to ship
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
# dotprod + fp16 is the conservative floor of every modern Pixel (the Pixel 11 Pro is ARMv9).
# i8mm on since 2026-11-30: the Pixel 11 Pro (Tensor G6) reports it, and the .so carries smmla.
# The first runs (small RTF 1.47, turbo > 4) were WITHOUT it; the i8mm run is not measured yet.
# ⚠️ A CPU without i8mm dies with SIGILL: drop it before running on such a phone.
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm" CACHE STRING "" FORCE)

include(FetchContent)
FetchContent_Declare(whisper
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp.git
    GIT_TAG ${WHISPER_CPP_TAG}
    GIT_SHALLOW TRUE
    SOURCE_DIR "${FETCHCONTENT_BASE_DIR}/whisper.cpp-src")
FetchContent_MakeAvailable(whisper)

add_library(whispercpp_jni SHARED whisper_jni.cpp)
target_compile_options(whispercpp_jni PRIVATE -O3 -fvisibility=hidden)
target_link_libraries(whispercpp_jni PRIVATE whisper log)
# 16 KB page-size alignment (required on API 35+ devices).
target_link_options(whispercpp_jni PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
