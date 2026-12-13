/* SPDX-License-Identifier: GPL-2.0 WITH Linux-syscall-note */
/*
 * Minimal Mali kbase UAPI used by husk-gpu-probe.
 *
 * Source: ARM Mali kbase userspace API, assembled by
 * zenithblue-oss/panvk-kbase-android at tag panvk-kbase-v26.3.1
 * (patches/kbase-common/files/include/drm-uapi/mali_kbase_ioctl.h).
 * Only the definitions needed for VERSION_CHECK, SET_FLAGS and GET_GPUPROPS
 * are included here. The Linux-syscall-note keeps normal userspace ioctl use
 * outside the kernel's GPL requirements.
 */
#pragma once

#include <linux/ioctl.h>
#include <stdint.h>

#define KBASE_IOCTL_TYPE 0x80

struct kbase_ioctl_version_check {
    uint16_t major;
    uint16_t minor;
};

#define KBASE_IOCTL_VERSION_CHECK_JM \
    _IOWR(KBASE_IOCTL_TYPE, 0, struct kbase_ioctl_version_check)
#define KBASE_IOCTL_VERSION_CHECK_CSF \
    _IOWR(KBASE_IOCTL_TYPE, 52, struct kbase_ioctl_version_check)

struct kbase_ioctl_set_flags {
    uint32_t create_flags;
};

#define BASE_CONTEXT_CREATE_FLAG_NONE 0u
#define KBASE_IOCTL_SET_FLAGS \
    _IOW(KBASE_IOCTL_TYPE, 1, struct kbase_ioctl_set_flags)

struct kbase_ioctl_get_gpuprops {
    uint64_t buffer;
    uint32_t size;
    uint32_t flags;
};

#define KBASE_IOCTL_GET_GPUPROPS \
    _IOW(KBASE_IOCTL_TYPE, 3, struct kbase_ioctl_get_gpuprops)

#define BASE_MEM_MAP_TRACKING_HANDLE (3ull << 12)

#define KBASE_GPUPROP_PRODUCT_ID 1
#define KBASE_GPUPROP_VERSION_STATUS 2
#define KBASE_GPUPROP_MINOR_REVISION 3
#define KBASE_GPUPROP_MAJOR_REVISION 4
#define KBASE_GPUPROP_RAW_GPU_ID 55
