cmake_minimum_required(VERSION 3.22.1)
project(tvquiz_core LANGUAGES CXX)

add_library(tvquiz_core SHARED
    jni/native_bridge.cpp
    src/quiz_engine.cpp
    src/distractor_ranker.cpp
    src/answer_evaluator.cpp
    src/content_validator.cpp
)

target_include_directories(tvquiz_core
    PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_features(tvquiz_core PRIVATE cxx_std_20)
target_compile_options(tvquiz_core PRIVATE
    -Wall -Wextra -Wpedantic -Wconversion -Wshadow
)

# Ensure 16 KB ELF page alignment compatibility for 64-bit Android 15+/TV quality gates.
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(tvquiz_core PRIVATE
        "-Wl,-z,max-page-size=16384"
    )
endif()

find_library(android_log_lib log)
target_link_libraries(tvquiz_core PRIVATE ${android_log_lib})
