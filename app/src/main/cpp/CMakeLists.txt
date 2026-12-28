# Builds libheif and libde265 (LGPL-3.0) from their official sources, pinned by commit. Each stays a
# separate shared library, so it can be replaced with a modified build. See README.md, "License".
cmake_minimum_required(VERSION 3.22)
project(shutterline_heic CXX C)
include(FetchContent)

set(CMAKE_POLICY_DEFAULT_CMP0077 NEW) # let the settings below override the libraries' options
set(CMAKE_CXX_STANDARD 20)
set(BUILD_SHARED_LIBS ON)
set(BUILD_TESTING OFF)

FetchContent_Declare(libde265
    GIT_REPOSITORY https://github.com/strukturag/libde265.git
    GIT_TAG ba62bf4cfb3242f3bf0a45617ff09e35236e4d82) # v1.1.3
set(ENABLE_SDL OFF)
set(ENABLE_ENCODER OFF)
set(ENABLE_DECODER OFF) # the command-line tool; the library is always built
FetchContent_MakeAvailable(libde265)
include_directories(${libde265_BINARY_DIR}) # its generated version header

FetchContent_Declare(libheif
    GIT_REPOSITORY https://github.com/strukturag/libheif.git
    GIT_TAG 12a259a5882dd99d45ec5fc77e296a3b620d1e2e) # v1.23.7
set(LIBDE265_INCLUDE_DIR ${libde265_SOURCE_DIR} CACHE PATH "" FORCE)
set(LIBDE265_LIBRARY de265 CACHE STRING "" FORCE)
set(WITH_LIBDE265 ON)
set(WITH_LIBDE265_PLUGIN OFF)
foreach(unused X265 X264 KVAZAAR UVG266 VVDEC VVENC OpenH264_DECODER DAV1D AOM_DECODER AOM_ENCODER
        SvtEnc RAV1E JPEG_DECODER JPEG_ENCODER OpenJPEG_ENCODER OpenJPEG_DECODER FFMPEG_DECODER OPENJPH_ENCODER)
    set(WITH_${unused} OFF)
endforeach()
set(ENABLE_PLUGIN_LOADING OFF)
set(WITH_LIBSHARPYUV OFF)
set(WITH_EXAMPLES OFF)
set(WITH_GDK_PIXBUF OFF)
set(BUILD_DOCUMENTATION OFF)
FetchContent_MakeAvailable(libheif)

add_library(heic_core STATIC heic_core.cpp)
set_target_properties(heic_core PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(heic_core PUBLIC ${libheif_SOURCE_DIR}/libheif/api ${libheif_BINARY_DIR} ${libheif_BINARY_DIR}/libheif/api)
target_link_libraries(heic_core PUBLIC heif)

if(ANDROID)
    add_library(shutterline_heic SHARED heic_jni.cpp)
    target_link_libraries(shutterline_heic heic_core jnigraphics)
else()
    add_executable(heic_check heic_check.cpp) # try the decoder on a computer: heic_check photo.heic out.ppm
    target_link_libraries(heic_check heic_core)
endif()
