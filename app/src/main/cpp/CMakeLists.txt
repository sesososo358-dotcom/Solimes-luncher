cmake_minimum_required(VERSION 3.22.1)
project("solimes_native")

add_library(
    solimes_native
    SHARED
    NativeBridge.cpp
)

find_library(
    log-lib
    log
)

find_library(
    android-lib
    android
)

target_link_libraries(
    solimes_native
    ${log-lib}
    ${android-lib}
)
