cmake_minimum_required(VERSION 3.4.1)

project("hybridfilexfer")

add_library(native-memory SHARED native-memory.cpp)

# Support 4 KiB and 16 KiB page sizes with the project's NDK r25.
set_property(TARGET native-memory APPEND_STRING PROPERTY LINK_FLAGS
        " -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")

find_library(log-lib log)

target_link_libraries(native-memory
        android
        log)