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
