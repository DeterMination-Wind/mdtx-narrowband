cmake_minimum_required(VERSION 3.18)
project(mdtx_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(MDTX_TP_LZ4 "${CMAKE_CURRENT_SOURCE_DIR}/third_party/lz4")
set(MDTX_TP_ZLIB "${CMAKE_CURRENT_SOURCE_DIR}/third_party/zlib")

set(MDTX_C_SOURCES
    "${MDTX_TP_LZ4}/lz4.c"
    "${MDTX_TP_LZ4}/lz4hc.c"
    "${MDTX_TP_ZLIB}/adler32.c"
    "${MDTX_TP_ZLIB}/compress.c"
    "${MDTX_TP_ZLIB}/crc32.c"
    "${MDTX_TP_ZLIB}/deflate.c"
    "${MDTX_TP_ZLIB}/infback.c"
    "${MDTX_TP_ZLIB}/inffast.c"
    "${MDTX_TP_ZLIB}/inflate.c"
    "${MDTX_TP_ZLIB}/inftrees.c"
    "${MDTX_TP_ZLIB}/trees.c"
    "${MDTX_TP_ZLIB}/uncompr.c"
    "${MDTX_TP_ZLIB}/zutil.c"
)

set(MDTX_CXX_SOURCES
    "${CMAKE_CURRENT_SOURCE_DIR}/src/mdtx_jni.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/mdtx_codec.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/mdtx_physics.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/mdtx_pathfinder.cpp"
)

add_library(mdtx_native SHARED ${MDTX_C_SOURCES} ${MDTX_CXX_SOURCES})

target_include_directories(mdtx_native PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/src"
    "${MDTX_TP_LZ4}"
    "${MDTX_TP_ZLIB}"
)

if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(mdtx_native PRIVATE ${JNI_INCLUDE_DIRS})
endif()

target_compile_definitions(mdtx_native PRIVATE LZ4LIB_VISIBILITY=)

target_compile_options(mdtx_native PRIVATE
    $<$<COMPILE_LANGUAGE:C>:-O3 -fvisibility=hidden -ffp-contract=off>
    $<$<COMPILE_LANGUAGE:CXX>:-O3 -fvisibility=hidden -fno-exceptions -fno-rtti -ffp-contract=off -Wall -Wextra -Werror=return-type>
)

if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64)$" AND NOT ANDROID)
    target_compile_options(mdtx_native PRIVATE -march=x86-64-v2)
endif()

if(WIN32)
    if(MINGW)
        target_link_options(mdtx_native PRIVATE -static-libgcc -static-libstdc++ -Wl,--kill-at)
    endif()
    set_target_properties(mdtx_native PROPERTIES PREFIX "")
endif()
