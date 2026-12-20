cmake_minimum_required(VERSION 3.22.1)

project(xingrui_dsp LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(
    xingrui_dsp
    SHARED
    xingrui_dsp.cpp
)

target_compile_options(
    xingrui_dsp
    PRIVATE
    -O3
    -Wall
    -Wextra
    -fno-exceptions
    -fno-rtti
    -fvisibility=hidden
)

# 16KB page-size alignment for modern Android NDK 28 toolchains
target_link_options(
    xingrui_dsp
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)

find_library(log-lib log)

target_link_libraries(
    xingrui_dsp
    PRIVATE
    ${log-lib}
)
