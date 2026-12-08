cmake_minimum_required(VERSION 3.22.1)
project(sanctum_mirage_native C)

add_library(tun2socks SHARED
    tun2socks_jni.c
)

target_compile_options(tun2socks PRIVATE
    -O2
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_options(tun2socks PRIVATE
    -Wl,-z,max-page-size=16384
)

find_library(log-lib log)

target_link_libraries(tun2socks
    ${log-lib}
    dl
)
