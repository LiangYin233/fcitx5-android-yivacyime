cmake_minimum_required(VERSION 3.18)

project(fcitx5_android_yivacy VERSION 0.10.0 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(YIVACY_BUILD_TESTS "Build host C++ unit tests for yivacy_session_core" OFF)
option(YIVACY_ENABLE_RERANKER "Enable ONNX neural reranker integration" ON)
option(YIVACY_ENABLE_LEARNING_STORE "Enable persistent SQLite learning store" ON)

set(YIVACY_FFI_INCLUDE_DIR
    "${CMAKE_CURRENT_SOURCE_DIR}/../third_party/yivacy-ime/packages/ffi/include"
    CACHE PATH "Path to yivacy_ffi.h directory"
)
set(YIVACY_FFI_ROOT "" CACHE PATH "Root directory containing <ABI>/libyivacy_ffi.a")
set(YIVACY_FFI_LIB "" CACHE FILEPATH "Path to libyivacy_ffi static library")

if (NOT YIVACY_FFI_LIB AND YIVACY_FFI_ROOT AND ANDROID)
    set(YIVACY_FFI_LIB "${YIVACY_FFI_ROOT}/${ANDROID_ABI}/libyivacy_ffi.a")
endif()

if (NOT YIVACY_FFI_LIB OR NOT EXISTS "${YIVACY_FFI_LIB}")
    message(FATAL_ERROR "YIVACY_FFI_LIB must point to an existing static library: '${YIVACY_FFI_LIB}'")
endif()

add_library(yivacy_ffi STATIC IMPORTED GLOBAL)
set_target_properties(yivacy_ffi PROPERTIES
    IMPORTED_LOCATION "${YIVACY_FFI_LIB}"
    INTERFACE_INCLUDE_DIRECTORIES "${YIVACY_FFI_INCLUDE_DIR}"
)

if (ANDROID)
    set(YIVACY_DICT_COMPILER_LIB "${YIVACY_FFI_ROOT}/${ANDROID_ABI}/libyivacy_dict_compiler.a")
    if (NOT EXISTS "${YIVACY_DICT_COMPILER_LIB}")
        message(FATAL_ERROR "YIVACY_DICT_COMPILER_LIB must point to an existing static library: '${YIVACY_DICT_COMPILER_LIB}'")
    endif()
    add_library(yivacy_dict_compiler STATIC IMPORTED GLOBAL)
    set_target_properties(yivacy_dict_compiler PROPERTIES
        IMPORTED_LOCATION "${YIVACY_DICT_COMPILER_LIB}"
    )
    add_link_options("LINKER:--hash-style=gnu,--build-id=none,-z,max-page-size=16384")

    set(FCITX5_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../.deps/fcitx5" CACHE PATH "Path to fcitx5 source")
    set(FCITX5_PREBUILT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../.deps/prebuilt" CACHE PATH "Path to fcitx5-android prebuilt")

    set(CMAKE_MODULE_PATH
        "${CMAKE_CURRENT_SOURCE_DIR}/cmake/shims"
        ${CMAKE_MODULE_PATH}
    )

    set(LibIntl_DIR "${FCITX5_PREBUILT_DIR}/libintl-lite/${ANDROID_ABI}/lib/cmake")
    find_package(LibIntl REQUIRED CONFIG)

    set(libuv_DIR "${FCITX5_PREBUILT_DIR}/libuv/${ANDROID_ABI}/lib/cmake/libuv")
    find_package(libuv REQUIRED CONFIG)
    set(LIBUV_TARGET libuv::uv_a)

    include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/Fcitx5AndroidInstallDirs.cmake")
    set(CMAKE_INSTALL_LIBDATADIR "/usr/lib")

    set(ENABLE_TESTING_ADDONS OFF CACHE BOOL "" FORCE)
    set(ENABLE_TEST OFF CACHE BOOL "" FORCE)
    set(ENABLE_COVERAGE OFF CACHE BOOL "" FORCE)
    set(ENABLE_ENCHANT OFF CACHE BOOL "" FORCE)
    set(ENABLE_X11 OFF CACHE BOOL "" FORCE)
    set(ENABLE_WAYLAND OFF CACHE BOOL "" FORCE)
    set(ENABLE_DBUS OFF CACHE BOOL "" FORCE)
    set(ENABLE_DOC OFF CACHE BOOL "" FORCE)
    set(ENABLE_SERVER OFF CACHE BOOL "" FORCE)
    set(ENABLE_KEYBOARD OFF CACHE BOOL "" FORCE)
    set(USE_SYSTEMD OFF CACHE BOOL "" FORCE)
    set(ENABLE_XDGAUTOSTART OFF CACHE BOOL "" FORCE)
    set(ENABLE_EMOJI OFF CACHE BOOL "" FORCE)
    set(ENABLE_LIBUUID OFF CACHE BOOL "" FORCE)
    set(BUILD_SPELL_DICT OFF CACHE BOOL "" FORCE)

    add_subdirectory("${FCITX5_SRC_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/fcitx5" EXCLUDE_FROM_ALL)

    if (TARGET Fcitx5Utils)
        target_compile_options(Fcitx5Utils PRIVATE "-fexperimental-library")
    endif()

    add_library(yivacy SHARED
        src/yivacy_session_core.cpp
        src/yivacy_addon.cpp
    )

    target_include_directories(yivacy PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/src"
        "${YIVACY_FFI_INCLUDE_DIR}"
    )

    target_compile_definitions(yivacy PRIVATE
        YIVACY_ENABLE_RERANKER=$<BOOL:${YIVACY_ENABLE_RERANKER}>
        YIVACY_ENABLE_LEARNING_STORE=$<BOOL:${YIVACY_ENABLE_LEARNING_STORE}>
    )

    target_compile_options(yivacy PRIVATE -fexperimental-library -ffunction-sections -fdata-sections -Wall -Wextra)
    target_link_options(yivacy PRIVATE -Wl,--gc-sections)

    target_link_libraries(yivacy PRIVATE
        Fcitx5::Core
        yivacy_ffi
        log
        dl
        m
    )

    add_library(yivacy_dict_jni SHARED
        src/yivacy_dict_jni.c
    )
    set_target_properties(yivacy_dict_jni PROPERTIES LINKER_LANGUAGE C)
    target_compile_options(yivacy_dict_jni PRIVATE -ffunction-sections -fdata-sections -Wall -Wextra)
    target_link_options(yivacy_dict_jni PRIVATE -Wl,--gc-sections)
    target_link_libraries(yivacy_dict_jni PRIVATE
        yivacy_dict_compiler
        log
        dl
        m
    )
endif()

if (NOT ANDROID AND YIVACY_BUILD_TESTS)
    enable_testing()
    add_executable(yivacy_core_tests
        src/yivacy_session_core.cpp
        tests/yivacy_core_tests.cpp
    )
    target_include_directories(yivacy_core_tests PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/src"
        "${YIVACY_FFI_INCLUDE_DIR}"
    )
    target_compile_definitions(yivacy_core_tests PRIVATE
        YIVACY_ENABLE_RERANKER=$<BOOL:${YIVACY_ENABLE_RERANKER}>
        YIVACY_ENABLE_LEARNING_STORE=$<BOOL:${YIVACY_ENABLE_LEARNING_STORE}>
    )
    if (MSVC)
        target_compile_options(yivacy_core_tests PRIVATE /utf-8 /EHsc)
    endif()
    if (WIN32)
        target_link_libraries(yivacy_core_tests PRIVATE
            yivacy_ffi
            ws2_32
            bcrypt
            userenv
            ntdll
            advapi32
        )
    else()
        target_link_libraries(yivacy_core_tests PRIVATE
            yivacy_ffi
            pthread
            dl
            m
        )
    endif()
    add_test(NAME yivacy_core_tests COMMAND yivacy_core_tests)
endif()
