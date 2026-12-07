cmake_minimum_required(VERSION 3.22.1)

project(sanctum_shizuku_starter LANGUAGES CXX)

# UPSTREAM_PLACEHOLDER: Reconcile exact Shizuku-Next 14.0.43-next CMake flags and native
# starter / cgroup / SELinux helper sources at upstream sync time.
add_executable(shizuku
    starter.cpp
)

set_target_properties(shizuku PROPERTIES
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)

target_compile_options(shizuku PRIVATE -Wall -Wextra -O2 -fPIE)
target_link_options(shizuku PRIVATE -pie)
target_link_libraries(shizuku PRIVATE log)
