cmake_minimum_required(VERSION 3.22.1)

project(sanctum_shizuku_starter LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(boringssl REQUIRED CONFIG)

add_compile_options(-fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

add_executable(shizuku
    starter.cpp
    misc.cpp
    selinux.cpp
    cgroup.cpp
)

set_target_properties(shizuku PROPERTIES
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)

target_compile_options(shizuku PRIVATE -Wall -Wextra -Os -fPIE)
target_link_options(shizuku PRIVATE -pie -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(shizuku PRIVATE log)

add_library(adb SHARED
    adb_pairing.cpp
    misc.cpp
)

set_target_properties(adb PROPERTIES
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)

target_compile_options(adb PRIVATE -Wall -Wextra -Os -fPIC)
target_link_options(adb PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(adb PRIVATE log boringssl::crypto_static)
