cmake_minimum_required(VERSION 3.22.1)
project(aeri_viper_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/ViPERDSP"
                 "${CMAKE_CURRENT_BINARY_DIR}/ViPERDSP")

add_library(viper_jni SHARED viper_jni.cpp)
target_compile_options(viper_jni PRIVATE -O2 -Wall -Wextra)
target_link_libraries(viper_jni PRIVATE ViPERDSP log)
