cmake_minimum_required(VERSION 3.18)
project(camera_jni)

# Loaded on demand when the optional assistant's full portrait is displayed.
add_library(iris_model SHARED iris/iris_jni.c)
target_link_libraries(iris_model m)
target_compile_options(iris_model PRIVATE -Os -fvisibility=hidden)
target_link_options(iris_model PRIVATE "-Wl,-z,max-page-size=16384")

# Build the compute shader with the host tool shipped in the pinned Android NDK.
if(CMAKE_HOST_WIN32)
    set(GLSLC_HOST "windows-x86_64/glslc.exe")
elseif(CMAKE_HOST_APPLE)
    set(GLSLC_HOST "darwin-x86_64/glslc")
else()
    set(GLSLC_HOST "linux-x86_64/glslc")
endif()
set(BAYER_SHADER "${CMAKE_CURRENT_SOURCE_DIR}/vulkan_bayer/bayer.comp")
set(BAYER_SPIRV "${CMAKE_CURRENT_BINARY_DIR}/bayer.spv.inc")
add_custom_command(OUTPUT "${BAYER_SPIRV}"
    COMMAND "${CMAKE_ANDROID_NDK}/shader-tools/${GLSLC_HOST}" --target-env=vulkan1.0 -O -mfmt=num
        "${BAYER_SHADER}" -o "${BAYER_SPIRV}"
    DEPENDS "${BAYER_SHADER}" VERBATIM)
add_library(vulkan_bayer SHARED vulkan_bayer/vulkan_bayer.cpp "${BAYER_SPIRV}")
target_compile_features(vulkan_bayer PRIVATE cxx_std_17)
target_include_directories(vulkan_bayer PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
target_link_libraries(vulkan_bayer vulkan)

# PHD2's original GaussianProcessGuider, isolated from all camera SDK libraries.
add_library(phd2_guiding SHARED phd2_guiding_jni.cpp
    phd2/src/gaussian_process_guider.cpp phd2/src/gaussian_process.cpp
    phd2/src/covariance_functions.cpp phd2/src/zfilterfactory.cpp phd2/tools/math_tools.cpp)
target_include_directories(phd2_guiding PRIVATE phd2/eigen phd2/src phd2/tools)
target_compile_features(phd2_guiding PRIVATE cxx_std_17)
target_compile_definitions(phd2_guiding PRIVATE EIGEN_MPL2_ONLY EIGEN_DONT_PARALLELIZE)

# --- ToupTek ---
add_library(toupcam SHARED IMPORTED)
set_target_properties(toupcam PROPERTIES
    IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libtoupcam.so
)

add_library(toupcam_jni SHARED toupcam_jni.cpp)
target_include_directories(toupcam_jni PRIVATE ${CMAKE_SOURCE_DIR})
target_link_libraries(toupcam_jni toupcam log)

# --- QHYCCD (arm64-v8a only for now) ---
if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_library(qhyccd STATIC IMPORTED)
    set_target_properties(qhyccd PROPERTIES
        IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libqhyccd.a
    )

    add_library(qhyccd_jni SHARED qhyccd_jni.cpp qhy_usb_transfers.cpp)
    target_include_directories(qhyccd_jni PRIVATE ${CMAKE_SOURCE_DIR})
    target_link_options(qhyccd_jni PRIVATE -nostdlib++
        -Wl,--wrap=libusb_alloc_transfer -Wl,--wrap=libusb_free_transfer -Wl,--wrap=libusb_cancel_transfer)
    target_link_libraries(qhyccd_jni
        qhyccd
        ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libusb1.0.so
        ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libc++_shared.so
        log
    )
endif()

# USB fd helper used by ZWO (and optionally other USB open paths).
add_library(usb_helper_jni SHARED usb_helper_jni.cpp)
target_link_libraries(usb_helper_jni log dl)
