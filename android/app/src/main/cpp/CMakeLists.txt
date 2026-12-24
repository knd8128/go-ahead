# libopus (BSD, xiph.org) and one JNI function over it: Opus packets to 16 kHz PCM for the
# speech gate (ADR 0007). The source is downloaded by CMake, pinned by its published SHA-256.
cmake_minimum_required(VERSION 3.22)
project(goahead_opus C)

include(FetchContent)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
FetchContent_Declare(opus
    URL https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz
    URL_HASH SHA256=65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1
    DOWNLOAD_EXTRACT_TIMESTAMP ON)
FetchContent_MakeAvailable(opus)

add_library(goaheadopus SHARED opus_jni.c)
target_link_libraries(goaheadopus PRIVATE opus)
