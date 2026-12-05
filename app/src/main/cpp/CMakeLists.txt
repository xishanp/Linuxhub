cmake_minimum_required(VERSION 3.22.1)
project(husk_wd C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

# WD = Wayland 直连呈现链（Anland 协议，GPL-3.0）。
#   common/           协议与 socket 工具（上游 anland）
#   libdisplay_daemon fd 中转 broker（上游 anland）
#   libdisplay_consumer 宿主侧客户端（上游 anland）
#   wd/wd_bridge.c    JNI 桥 + AHardwareBuffer 环 + SurfaceControl 上屏
set(ANLAND ${CMAKE_CURRENT_SOURCE_DIR}/wdproto)

add_library(husk_wd SHARED
        wd/wd_bridge.c
        wd/gbm_alloc.c
        ${ANLAND}/common/socket_utils.c
        ${ANLAND}/libdisplay_daemon/display_daemon.c
        ${ANLAND}/libdisplay_consumer/display_consumer.c)

target_include_directories(husk_wd PRIVATE ${ANLAND})

# memfd_create 在 bionic 里 API 30 才声明，这里统一走 syscall 兜底。
target_compile_options(husk_wd PRIVATE
        -include ${ANLAND}/memfd_compat.h
        -O2 -fvisibility=default -Wall -Wextra
        -Wno-unused-parameter -Wno-sign-compare)

# aaudio: WD 的音频通道把 guest 混好的 PCM 直接写进本进程的 AAudio 流，
# 不经过宿主侧的 PulseAudio/PipeWire 服务。
target_link_libraries(husk_wd android log aaudio EGL GLESv2)
