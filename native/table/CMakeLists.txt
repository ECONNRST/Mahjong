cmake_minimum_required(VERSION 3.18)
project(RiichiTable LANGUAGES C CXX)

# Keep the unmodified C decoder separate from our C++ warning flags and JNI exports.
add_library(table_vorbis STATIC vendor/stb_vorbis.c)
set_target_properties(table_vorbis PROPERTIES C_VISIBILITY_PRESET hidden POSITION_INDEPENDENT_CODE ON)
target_compile_definitions(table_vorbis PUBLIC
    STB_VORBIS_NO_STDIO STB_VORBIS_NO_PUSHDATA_API STB_VORBIS_NO_COMMENTS STB_VORBIS_MAX_CHANNELS=2)

add_library(table SHARED table.cpp music_decoder.cpp)
target_compile_features(table PRIVATE cxx_std_17)
target_compile_options(table PRIVATE -fexceptions -Wall -Wextra -Wno-missing-field-initializers)
target_link_libraries(table PRIVATE android log vulkan EGL GLESv3 table_vorbis m)
target_include_directories(table PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")

# Compile the same source to SPIR-V and to an embedded GLSL ES string.
file(GLOB compilers "${CMAKE_ANDROID_NDK}/shader-tools/*/glslc" "${CMAKE_ANDROID_NDK}/shader-tools/*/glslc.exe")
find_program(GLSLC glslc HINTS "${CMAKE_ANDROID_NDK}/shader-tools/linux-x86_64" NO_CMAKE_FIND_ROOT_PATH)
if(NOT GLSLC)
    list(GET compilers 0 GLSLC)
endif()
foreach(stage vert frag)
    set(source "${CMAKE_CURRENT_SOURCE_DIR}/table.${stage}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${source}")
    file(READ "${source}" code)
    file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/es_${stage}.inc" "R\"GLSL(#version 300 es\n${code})GLSL\"")
    add_custom_command(OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/vk_${stage}.inc"
        COMMAND "${GLSLC}" -std=450 --target-env=vulkan1.0 -O -mfmt=c "${source}" -o "${CMAKE_CURRENT_BINARY_DIR}/vk_${stage}.inc"
        DEPENDS "${source}" VERBATIM)
    target_sources(table PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/vk_${stage}.inc")
endforeach()
