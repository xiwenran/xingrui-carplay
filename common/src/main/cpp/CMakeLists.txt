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
    -ffunction-sections
    -fdata-sections
)

# 16KB page-size alignment + 剥离未导出内部算法符号（仅保留 JNIEXPORT 入口）
target_link_options(
    xingrui_dsp
    PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--gc-sections"
    "-Wl,--exclude-libs,ALL"
)

find_library(log-lib log)

target_link_libraries(
    xingrui_dsp
    PRIVATE
    ${log-lib}
)
