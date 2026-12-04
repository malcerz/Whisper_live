cmake_minimum_required(VERSION 3.10)
project(whisper_files)

set(CMAKE_CXX_STANDARD 17)
set(WHISPER_LIB_DIR ${CMAKE_SOURCE_DIR}/../../../../../../../)

set(SOURCE_FILES
    ${CMAKE_SOURCE_DIR}/bench_whisper.cpp
    ${CMAKE_SOURCE_DIR}/jni.c
)

find_library(LOG_LIB log)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
if(WHISPER_BENCH STREQUAL "cpuopt" OR WHISPER_BENCH STREQUAL "snapcpu")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
    if(WHISPER_BENCH STREQUAL "snapcpu")
        set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)
    endif()
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
elseif(WHISPER_BENCH STREQUAL "vulkan")
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(Vulkan_INCLUDE_DIR "${BENCH_DEPS}/vulkan/include" CACHE PATH "" FORCE)
    set(Vulkan_GLSLC_EXECUTABLE "/usr/bin/glslc" CACHE FILEPATH "" FORCE)
    set(SPIRV-Headers_DIR "/usr/share/cmake/SPIRV-Headers" CACHE PATH "" FORCE)
elseif(WHISPER_BENCH STREQUAL "opencl")
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(OpenCL_INCLUDE_DIR "${BENCH_DEPS}/opencl/include" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY "${BENCH_DEPS}/opencl/lib/libOpenCL.so" CACHE FILEPATH "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
elseif(WHISPER_BENCH STREQUAL "hexagon")
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
endif()
include(FetchContent)
FetchContent_Declare(ggml SOURCE_DIR ${WHISPER_LIB_DIR}/ggml)
FetchContent_MakeAvailable(ggml)

add_library(whisper SHARED ${SOURCE_FILES})
target_link_libraries(whisper ${LOG_LIB} android ggml)
if(WHISPER_BENCH STREQUAL "hexagon")
    add_dependencies(whisper htp-v73 htp-v75 htp-v79 htp-v81)
endif()
# The standalone Android target bypasses whisper.cpp's top-level CMakeLists.txt,
# so provide the version macro normally generated there.
target_compile_definitions(whisper PUBLIC GGML_USE_CPU WHISPER_VERSION=\"1.9.3-dev\")
target_compile_options(whisper PRIVATE -O3 -fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections)

if (${ANDROID_ABI} STREQUAL "arm64-v8a")
    target_compile_options(whisper PRIVATE -march=armv8.2-a+fp16)
endif()

include_directories(${WHISPER_LIB_DIR})
include_directories(${WHISPER_LIB_DIR}/src)
include_directories(${WHISPER_LIB_DIR}/include)
include_directories(${WHISPER_LIB_DIR}/ggml/include)
include_directories(${WHISPER_LIB_DIR}/ggml/src)
include_directories(${WHISPER_LIB_DIR}/ggml/src/ggml-cpu)
