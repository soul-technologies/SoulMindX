cmake_minimum_required(VERSION 3.22.1)
project(soulmindx_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Wireless debugging pairing: the SPAKE2 exchange Android's own adbd expects,
# ported from Shizuku (Apache 2.0). BoringSSL arrives as a prefab package, so
# the pairing socket uses the same crypto Android uses.
if(ANDROID)
    find_package(boringssl REQUIRED CONFIG)
    add_library(harness_adb SHARED adb_pairing.cpp)
    target_link_libraries(harness_adb PRIVATE log boringssl::crypto_static)
    target_link_options(harness_adb PRIVATE "-Wl,-z,max-page-size=16384")
endif()

# On-device inference: llama.cpp, pinned to the revision this bridge was written
# against. CPU only, so it runs on any phone without a GPU driver agreement.
include(FetchContent)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_REVISION 19cce6919992fdffd92e0ac152caaf1e2b8f254e)
FetchContent_Declare(llama
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/${LLAMA_REVISION}
    URL_HASH SHA256=e16c6d1076af7a2bdb351e22176dd4b302f244ac4c3822604e2ec64a8a783d44
)
FetchContent_MakeAvailable(llama)

if(ANDROID)
    # local_model.cpp is the simple generate path; local_chat.cpp is the chat path that
    # renders tool definitions through the model's own template (llama.cpp common).
    add_library(harness_local SHARED local_model.cpp local_chat.cpp)
    target_link_libraries(harness_local PRIVATE llama llama-common mtmd android log)
    target_link_options(harness_local PRIVATE "-Wl,-z,max-page-size=16384")
endif()
