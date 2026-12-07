cmake_minimum_required(VERSION 3.22.1)
project(flac_sentinel_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Ensure CMake 4.x configures older FetchContent subprojects cleanly
set(CMAKE_POLICY_VERSION_MINIMUM 3.5 CACHE STRING "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

include(FetchContent)

# Force static builds for fetched dependencies; flac_sentinel_native is explicitly SHARED
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# 1. libFLAC 1.4.3
set(WITH_OGG OFF CACHE BOOL "" FORCE)
set(BUILD_CXXLIBS OFF CACHE BOOL "" FORCE)
set(BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(BUILD_DOCS OFF CACHE BOOL "" FORCE)
set(INSTALL_MANPAGES OFF CACHE BOOL "" FORCE)
set(INSTALL_PKGCONFIG_MODULES OFF CACHE BOOL "" FORCE)
set(INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    flac
    GIT_REPOSITORY https://github.com/xiph/flac.git
    GIT_TAG 1.4.3
    GIT_SHALLOW TRUE
)

# 2. KissFFT 131.2.0
set(KISSFFT_DATATYPE "float" CACHE STRING "" FORCE)
set(KISSFFT_STATIC ON CACHE BOOL "" FORCE)
set(KISSFFT_TOOLS OFF CACHE BOOL "" FORCE)
set(KISSFFT_TEST OFF CACHE BOOL "" FORCE)
set(KISSFFT_PKGCONFIG OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    kissfft
    GIT_REPOSITORY https://github.com/mborgerding/kissfft.git
    GIT_TAG 131.2.0
    GIT_SHALLOW TRUE
)

# 3. Google Oboe 1.9.3
FetchContent_Declare(
    oboe
    GIT_REPOSITORY https://github.com/google/oboe.git
    GIT_TAG 1.9.3
    GIT_SHALLOW TRUE
)

# Prevent duplicate custom target collisions (e.g. 'uninstall' and 'docs' in TagLib & Chromaprint) under Ninja
if(NOT COMMAND _add_custom_target_orig_sentinel)
    function(_add_custom_target_orig_sentinel)
    endfunction()
    macro(add_custom_target target_name)
        if(NOT TARGET "${target_name}")
            _add_custom_target(${target_name} ${ARGN})
        endif()
    endmacro()
endif()

# 4. TagLib v1.13.1
set(WITH_ZLIB ON CACHE BOOL "" FORCE)
set(ENABLE_STATIC_RUNTIME OFF CACHE BOOL "" FORCE)
set(BUILD_BINDINGS OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    taglib
    GIT_REPOSITORY https://github.com/taglib/taglib.git
    GIT_TAG v1.13.1
    GIT_SHALLOW TRUE
)

# Fetch first four so kissfft_SOURCE_DIR is populated before configuring chromaprint
FetchContent_MakeAvailable(flac kissfft oboe taglib)

# 5. Chromaprint v1.6.2 (using kissfft directly compiled into chromaprint)
set(FFT_LIB "kissfft" CACHE STRING "" FORCE)
set(KISSFFT_ROOT "${kissfft_SOURCE_DIR}" CACHE PATH "" FORCE)
set(KISSFFT_SOURCE_DIR "${kissfft_SOURCE_DIR}" CACHE PATH "" FORCE)
set(KISSFFT_FOUND TRUE CACHE BOOL "" FORCE)
set(KISSFFT_INCLUDE_DIRS "${kissfft_SOURCE_DIR}" CACHE PATH "" FORCE)
set(KISSFFT_SOURCES "${kissfft_SOURCE_DIR}/kiss_fft.c;${kissfft_SOURCE_DIR}/kiss_fftr.c" CACHE STRING "" FORCE)
set(BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTS OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    chromaprint
    GIT_REPOSITORY https://github.com/acoustid/chromaprint.git
    GIT_TAG v1.6.2
    GIT_SHALLOW TRUE
)

FetchContent_MakeAvailable(chromaprint)

set(ENGINE_SOURCES
    FlacAuditorEngine.cpp
    OboeBitPerfectEngine.cpp
    FlacMetadataTagEngine.cpp
    WavDecoder.cpp
    AlacDecoder.cpp
)

set(COMMON_INCLUDE_DIRS
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${kissfft_SOURCE_DIR}
    ${flac_SOURCE_DIR}/include
    ${flac_BINARY_DIR}/include
    ${taglib_BINARY_DIR}
    ${taglib_SOURCE_DIR}/taglib
    ${taglib_SOURCE_DIR}/taglib/toolkit
    ${taglib_SOURCE_DIR}/taglib/flac
    ${taglib_SOURCE_DIR}/taglib/mp4
    ${taglib_SOURCE_DIR}/taglib/ogg
    ${taglib_SOURCE_DIR}/taglib/ogg/vorbis
    ${taglib_SOURCE_DIR}/taglib/mpeg/id3v2
    ${taglib_SOURCE_DIR}/taglib/mpeg/id3v2/frames
    ${taglib_SOURCE_DIR}/taglib/riff
    ${taglib_SOURCE_DIR}/taglib/riff/wav
    ${taglib_SOURCE_DIR}/taglib/riff/aiff
    ${chromaprint_SOURCE_DIR}/src
)

set(COMMON_COMPILE_DEFS
    CHROMAPRINT_NODLL
    TAGLIB_STATIC
    FLAC__NO_DLL
    kiss_fft_scalar=float
)

# Shared JNI library
add_library(flac_sentinel_native SHARED
    ${ENGINE_SOURCES}
    JniBridge.cpp
)

target_include_directories(flac_sentinel_native PRIVATE ${COMMON_INCLUDE_DIRS})
target_compile_definitions(flac_sentinel_native PRIVATE
    ${COMMON_COMPILE_DEFS}
    $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:NDEBUG>
)
target_compile_options(flac_sentinel_native PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
    $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:-O3>
)

# IMPORTANT: Do NOT link kissfft-float alongside chromaprint (chromaprint compiles kiss_fft.c & kiss_fftr.c)
target_link_libraries(flac_sentinel_native PRIVATE
    FLAC
    oboe
    tag
    chromaprint
    z
    log
    android
    mediandk
    m
    atomic
)

# Standalone NDK unit test executable
add_executable(flac_sentinel_tests
    ${ENGINE_SOURCES}
    tests/ForensicUnitTests.cpp
)

target_include_directories(flac_sentinel_tests PRIVATE ${COMMON_INCLUDE_DIRS})
target_compile_definitions(flac_sentinel_tests PRIVATE
    ${COMMON_COMPILE_DEFS}
    $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:NDEBUG>
)
target_compile_options(flac_sentinel_tests PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
    $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:-O3>
)

target_link_libraries(flac_sentinel_tests PRIVATE
    FLAC
    oboe
    tag
    chromaprint
    z
    log
    android
    mediandk
    m
    atomic
)
