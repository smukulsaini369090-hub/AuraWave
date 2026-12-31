cmake_minimum_required(VERSION 3.22.1)
project(aurawave_dsp LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(pffft STATIC
    third_party/pffft/pffft.c
    third_party/pffft/pffft_common.c
)

target_include_directories(pffft PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/pffft
)

target_compile_definitions(pffft PRIVATE
    PFFFT_ENABLE_FLOAT
    PFFFT_DISABLE_DOUBLE
    PFFFT_COMMON_NO_DOUBLE
    PFFFT_STATIC_DEFINE
)

target_compile_options(pffft PRIVATE
    -O3
    -fno-fast-math
    -fPIC
    -w
)

add_library(aurawave_dsp SHARED
    AuraWaveDspJni.cpp
)

target_include_directories(aurawave_dsp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/dsp
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/pffft
)

target_compile_options(aurawave_dsp PRIVATE
    -O3
    -fno-fast-math
    -Wall
    -Wextra
    -Werror
    -fvisibility=hidden
)

# Strip symbols and enforce 16 KB ELF LOAD alignment for Android 15+ / 16+ devices.
target_link_options(aurawave_dsp PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--build-id=sha1"
    "-Wl,-s"
)

target_link_libraries(aurawave_dsp
    pffft
    log
)
