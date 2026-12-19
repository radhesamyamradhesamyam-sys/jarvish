cmake_minimum_required(VERSION 3.22.1)
project(1usha_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(
    1usha_engine
    SHARED
    usha_binary_core.cpp
)

# Max compiler optimization, dead-code elimination, compact stripped binary,
# and 16KB page-size alignment for Android 15/16+ ARM64 devices.
target_compile_options(
    1usha_engine
    PRIVATE
    -O3
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -Wall
    -Wextra
)

target_link_options(
    1usha_engine
    PRIVATE
    -Wl,--gc-sections
    -Wl,-s
    -Wl,-z,max-page-size=16384
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(
    1usha_engine
    ${log-lib}
    ${android-lib}
)
