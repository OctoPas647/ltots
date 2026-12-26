# ltots_dsp_core: LToTS's portable signal processing as a static library, without JNI, Android or
# Linux. The Android build (../CMakeLists.txt) links it into its JNI library; on its own this
# directory builds what iOS and macOS need, the core and Rubber Band (through its C interface,
# rubberband/rubberband-c.h):
#
#   cmake -S app/src/main/cpp/ltots -B build/ios -G Xcode \
#         -DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=16.0
#   cmake --build build/ios --config Release -- -sdk iphoneos
cmake_minimum_required(VERSION 3.22)
project(ltots_dsp_core CXX)

option(LTOTS_BUILD_RUBBERBAND "Also build Rubber Band as a static library" ${PROJECT_IS_TOP_LEVEL})

# The same settings for both as everywhere else LToTS builds them: -ffast-math lets the compiler
# vectorise the float loops.
set(LTOTS_DSP_OPTIONS -O3 -ffast-math -fno-math-errno)

add_library(ltots_dsp_core STATIC ltots_dsp_core.cpp ltots_dsp_core.h)
target_include_directories(ltots_dsp_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(ltots_dsp_core PRIVATE cxx_std_17)
target_compile_options(ltots_dsp_core PRIVATE ${LTOTS_DSP_OPTIONS})
# It ends up inside a shared library on Android.
set_target_properties(ltots_dsp_core PROPERTIES POSITION_INDEPENDENT_CODE ON CXX_EXTENSIONS OFF)

if(LTOTS_BUILD_RUBBERBAND)
    set(LTOTS_RB ${CMAKE_CURRENT_SOURCE_DIR}/../rubberband)
    add_library(ltots_rubberband STATIC ${LTOTS_RB}/single/RubberBandSingle.cpp)
    target_include_directories(ltots_rubberband PUBLIC ${LTOTS_RB} PRIVATE ${LTOTS_RB}/src)
    target_compile_features(ltots_rubberband PRIVATE cxx_std_17)
    target_compile_options(ltots_rubberband PRIVATE ${LTOTS_DSP_OPTIONS} -Wno-unused-parameter)
    set_target_properties(ltots_rubberband PROPERTIES POSITION_INDEPENDENT_CODE ON)
    if(APPLE)
        # Its FFT there is Apple's own (vDSP).
        target_link_libraries(ltots_rubberband PUBLIC "-framework Accelerate")
    endif()
endif()
