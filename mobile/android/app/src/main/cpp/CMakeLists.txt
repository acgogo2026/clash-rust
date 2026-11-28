cmake_minimum_required(VERSION 3.22.1)
project(coreprocess LANGUAGES CXX)

add_library(coreprocess SHARED core_process.cpp)
target_compile_features(coreprocess PRIVATE cxx_std_17)
target_compile_options(coreprocess PRIVATE -Wall -Wextra -Werror)
target_link_options(coreprocess PRIVATE -Wl,-z,max-page-size=16384)
