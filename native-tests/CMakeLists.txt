cmake_minimum_required(VERSION 3.22.1)
project(tvquiz_core_tests LANGUAGES CXX)

add_executable(tvquiz_core_tests
    test_tvquiz_core.cpp
    ../app/src/main/cpp/src/quiz_engine.cpp
    ../app/src/main/cpp/src/distractor_ranker.cpp
    ../app/src/main/cpp/src/answer_evaluator.cpp
    ../app/src/main/cpp/src/content_validator.cpp
)

target_include_directories(tvquiz_core_tests
    PRIVATE
        ../app/src/main/cpp/include
)

target_compile_features(tvquiz_core_tests PRIVATE cxx_std_20)
target_compile_options(tvquiz_core_tests PRIVATE
    -Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror
)

enable_testing()
add_test(NAME tvquiz_core_tests COMMAND tvquiz_core_tests)
