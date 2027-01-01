cmake_minimum_required(VERSION 3.22.1)
project("tinyasr_jni" C)

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libtinyasr.a"
)

add_library(tinyasr_jni SHARED tinyasr_jni.c)

target_include_directories(tinyasr_jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_compile_options(tinyasr_jni PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
target_link_options(tinyasr_jni PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(tinyasr_jni tinyasr_static log m dl)
