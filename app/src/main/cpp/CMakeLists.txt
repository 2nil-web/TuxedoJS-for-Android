cmake_minimum_required(VERSION 3.22.1)
project(tuxjs_native)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)

add_library(tuxjs SHARED
    quickjs_jni.c
    third_party/quickjs/quickjs.c
    third_party/quickjs/libregexp.c
    third_party/quickjs/libunicode.c
    third_party/quickjs/cutils.c
    third_party/quickjs/dtoa.c
)

target_include_directories(tuxjs PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/quickjs
)

target_compile_definitions(tuxjs PRIVATE
    CONFIG_VERSION="2026-06-04"
    _GNU_SOURCE
)

# QuickJS is C; JNI glue is C.
set_source_files_properties(quickjs_jni.c PROPERTIES LANGUAGE C)

find_library(log-lib log)
target_link_libraries(tuxjs ${log-lib} m)
