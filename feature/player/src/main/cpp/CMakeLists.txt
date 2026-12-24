cmake_minimum_required(VERSION 3.22.1)
project("tagplayer_npu")

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(QNN_LOCAL_INC "${CMAKE_CURRENT_SOURCE_DIR}/include")
set(QNN_ENV_SDK "$ENV{QNN_SDK_ROOT}")
set(TAGPLAYER_HAS_QNN_SDK 0)

if(EXISTS "${QNN_LOCAL_INC}/QNN/QnnInterface.h")
    set(TAGPLAYER_HAS_QNN_SDK 1)
    include_directories(
        ${QNN_LOCAL_INC}
        ${QNN_LOCAL_INC}/QNN
    )
    message(STATUS "TagVideoPlayer NPU: Qualcomm QNN headers found in ${QNN_LOCAL_INC}/QNN (HTP NPU ENABLED)")
elseif(NOT "${QNN_ENV_SDK}" STREQUAL "" AND EXISTS "${QNN_ENV_SDK}/include/QNN/QnnInterface.h")
    set(TAGPLAYER_HAS_QNN_SDK 1)
    include_directories(
        "${QNN_ENV_SDK}/include"
        "${QNN_ENV_SDK}/include/QNN"
    )
    message(STATUS "TagVideoPlayer NPU: Qualcomm QNN headers found in QNN_SDK_ROOT (HTP NPU ENABLED)")
else()
    message(STATUS "TagVideoPlayer NPU: Qualcomm QNN SDK headers not found — building GPU-only fallback stub. "
                   "Run npu-tools/setup_qnn_sdk.ps1 (or .sh) with QAIRT SDK to enable Hexagon HTP NPU.")
endif()

add_library(tagplayer_npu SHARED
    QnnVideoEngine.cpp
    NpuNativeBridge.cpp
)

target_compile_definitions(tagplayer_npu PRIVATE
    TAGPLAYER_HAS_QNN_SDK=${TAGPLAYER_HAS_QNN_SDK}
)

target_compile_options(tagplayer_npu PRIVATE
    -O3
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_libraries(tagplayer_npu
    android
    log
    dl
)
