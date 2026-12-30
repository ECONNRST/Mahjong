cmake_minimum_required(VERSION 3.18)
project(player LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
set(MIKIRI_BUILD_CLI OFF CACHE BOOL "" FORCE)
set(MIKIRI_BUILD_SHARED OFF CACHE BOOL "" FORCE)
add_subdirectory(upstream)

# Keep Mikiri's original per-architecture implementation as the serial kernel.
# On x86 the public entry point is in the run-time ISA dispatcher instead.
option(MIAI_PARALLEL_DEFAULT "Use one additional thread for large Mikiri matrices" OFF)
set(core "${CMAKE_CURRENT_SOURCE_DIR}/upstream/src/mikiri/core")
if(TARGET mikiri_gemm_baseline)
    set_source_files_properties("${core}/gemm_dispatch.cpp" TARGET_DIRECTORY mikiri_core
        PROPERTIES COMPILE_DEFINITIONS "linear_f32=linear_f32_serial")
else()
    set_source_files_properties("${core}/gemm.cpp" TARGET_DIRECTORY mikiri_core
        PROPERTIES COMPILE_DEFINITIONS "MIKIRI_GEMM=linear_f32_serial")
endif()
find_package(Threads REQUIRED)
target_link_libraries(mikiri_core PRIVATE Threads::Threads)
target_sources(mikiri_core PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/parallel_gemm.cpp")
target_compile_definitions(mikiri_core PRIVATE MIAI_PARALLEL_DEFAULT=$<BOOL:${MIAI_PARALLEL_DEFAULT}>)
if(ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a" AND CMAKE_CXX_COMPILER_ID STREQUAL "Clang")
    include(attention.cmake)
endif()

# The APK may load a .so directly out of its ZIP. Keep the upstream
# parser but give it an explicit app-private path instead of using dladdr.
set(loader "${CMAKE_CURRENT_SOURCE_DIR}/upstream/src/mikiri/riichi/bots.cpp")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${loader}")
file(READ "${loader}" source)
string(FIND "${source}" "using Bots =" offset)
if(offset LESS 0)
    message(FATAL_ERROR "Unexpected Mikiri catalog loader")
endif()
string(SUBSTRING "${source}" ${offset} -1 parser)
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/catalog.cpp" [=[
#include "mikiri/riichi/mjai_session.hpp"
#include <fstream>
#include <iterator>
namespace mikiri::riichi {
std::string catalog_path;
namespace {
const std::string& config_file() { return catalog_path; }
]=] "${parser}")
set_source_files_properties("${loader}" TARGET_DIRECTORY mikiri_core PROPERTIES HEADER_FILE_ONLY TRUE)
target_sources(mikiri_core PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/catalog.cpp")
add_library(player SHARED player.cpp)
target_link_libraries(player PRIVATE mikiri_core)
# Optional, standalone matrix parity/latency probe. Never bundled in the APK.
add_executable(miai-bench EXCLUDE_FROM_ALL test/mobile_bench.cpp)
target_link_libraries(miai-bench PRIVATE mikiri_core)
if(ANDROID)
    target_link_options(player PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
else()
    find_package(JNI REQUIRED COMPONENTS JVM)
    target_include_directories(player PRIVATE ${JNI_INCLUDE_DIRS})
endif()
