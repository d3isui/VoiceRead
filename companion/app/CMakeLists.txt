# VoiceRead PC companion: the program that runs the servers and serves the control page.
# It uses the HTTP and JSON libraries that already come with the speech engine, and nothing else.
cmake_minimum_required(VERSION 3.16)
project(voiceread-companion C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(VENDOR ${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/qwentts.cpp/vendor)

add_library(companion-vendor STATIC ${VENDOR}/cpp-httplib/httplib.cpp ${VENDOR}/yyjson/yyjson.c)
target_include_directories(companion-vendor PUBLIC ${VENDOR}/cpp-httplib ${VENDOR}/yyjson)
if(MSVC)
    target_compile_options(companion-vendor PRIVATE /w)
else()
    target_compile_options(companion-vendor PRIVATE -w)
endif()

add_executable(voiceread-companion main.cpp platform.h)
find_package(Threads REQUIRED)
target_link_libraries(voiceread-companion PRIVATE companion-vendor Threads::Threads)
if(WIN32)
    target_link_libraries(voiceread-companion PRIVATE ws2_32 shell32 advapi32 secur32)
    target_compile_definitions(voiceread-companion PRIVATE _CRT_SECURE_NO_WARNINGS)
    target_compile_definitions(companion-vendor PRIVATE _CRT_SECURE_NO_WARNINGS)
else()
    target_compile_options(voiceread-companion PRIVATE -Wall -Wextra)
    # no dependence on the C++ library version of the computer it runs on
    target_link_options(voiceread-companion PRIVATE -static-libstdc++ -static-libgcc)
endif()
