/*
 * husk-gpu-probe — authoritative Mali architecture probe.
 *
 * Selection order:
 *   1. Ask the Android mali_kbase kernel driver for the raw GPU_ID through
 *      KBASE_IOCTL_GET_GPUPROPS. pan_arch(gpu_id) is then computed with the
 *      same Midgard special cases and arch field as Mesa. This is independent
 *      of any ICD and does not depend on a candidate Vulkan driver being able
 *      to initialise.
 *   2. Only if the kernel path is unavailable, optionally probe the supplied
 *      Vulkan ICD and infer arch from its canonical Mesa deviceName. This path
 *      is explicitly marked authority=fallback_name. The kernel result is
 *      authoritative for *architecture only*; it says nothing about whether
 *      the candidate Vulkan/EGL/Mutter path can render.
 *
 * No GPU jobs are submitted and no user files are written. The process opens a
 * fresh /dev/mali0 fd, performs the required version/flags handshake, reads GPU
 * properties, then closes the fd.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#include "mali_kbase_uapi.h"

#define PROP_BUF_LIMIT (1u << 20)
#define TRACKING_PAGE_BYTES 4096u

typedef void *VkInstance;
typedef void *VkPhysicalDevice;

typedef struct {
    int32_t sType;
    const void *pNext;
    const char *pApplicationName;
    uint32_t applicationVersion;
    const char *pEngineName;
    uint32_t engineVersion;
    uint32_t apiVersion;
} VkApplicationInfo;

typedef struct {
    int32_t sType;
    const void *pNext;
    uint32_t flags;
    const VkApplicationInfo *pApplicationInfo;
    uint32_t enabledLayerCount;
    const char *const *ppEnabledLayerNames;
    uint32_t enabledExtensionCount;
    const char *const *ppEnabledExtensionNames;
} VkInstanceCreateInfo;

typedef int32_t (*PFN_vkCreateInstance)(const VkInstanceCreateInfo *, const void *, VkInstance *);
typedef int32_t (*PFN_vkEnumeratePhysicalDevices)(VkInstance, uint32_t *, VkPhysicalDevice *);
typedef void (*PFN_vkGetPhysicalDeviceProperties)(VkPhysicalDevice, void *);
typedef void (*PFN_vkDestroyInstance)(VkInstance, const void *);
typedef void *(*PFN_vkGetInstanceProcAddr)(VkInstance, const char *);

struct kbase_info {
    int ok;
    int csf;
    int set_flags_ok;
    int tracking_ok;
    uint16_t major;
    uint16_t minor;
    uint64_t gpu_id;
    char error[128];
};

struct vk_info {
    int ok;
    int arch;
    uint32_t api;
    uint32_t devices;
    char name[257];
    char error[128];
};

#ifndef HUSK_GPU_PROBE_SELFTEST
static void set_error(char *dst, size_t cap, const char *what, int err)
{
    if (cap == 0)
        return;
    if (err)
        snprintf(dst, cap, "%s:%d", what, err);
    else
        snprintf(dst, cap, "%s", what);
}
#endif

static uint64_t gpuprop_get(const uint8_t *buf, size_t buf_size,
                            uint32_t target_key, uint64_t default_val)
{
    size_t offset = 0;

    while (offset + 4 <= buf_size) {
        uint32_t hdr;
        memcpy(&hdr, buf + offset, sizeof hdr);
        offset += 4;

        const uint32_t key = hdr >> 2;
        const uint32_t size_code = hdr & 3u;
        const uint32_t val_size = 1u << size_code;
        if (offset + val_size > buf_size)
            break;

        if (key == target_key) {
            uint64_t value = 0;
            memcpy(&value, buf + offset, val_size);
            return value;
        }
        offset += val_size;
    }
    return default_val;
}

static uint64_t gpu_id_from_props(const uint8_t *buf, size_t size)
{
    uint64_t gpu_id = gpuprop_get(buf, size, KBASE_GPUPROP_RAW_GPU_ID, 0);
    if (gpu_id)
        return gpu_id;

    const uint32_t product_id =
        (uint32_t)gpuprop_get(buf, size, KBASE_GPUPROP_PRODUCT_ID, 0);
    const uint32_t major =
        (uint32_t)gpuprop_get(buf, size, KBASE_GPUPROP_MAJOR_REVISION, 0);
    const uint32_t minor =
        (uint32_t)gpuprop_get(buf, size, KBASE_GPUPROP_MINOR_REVISION, 0);
    const uint32_t status =
        (uint32_t)gpuprop_get(buf, size, KBASE_GPUPROP_VERSION_STATUS, 0);

    return ((uint64_t)product_id << 16) | ((uint64_t)(major & 0xfu) << 12) |
           ((uint64_t)(minor & 0xffu) << 4) | (uint64_t)(status & 0xfu);
}

static int valid_arch(int arch)
{
    return arch >= 6 && arch <= 15;
}

static int gpu_id_arch(uint64_t gpu_id)
{
    /* Keep the Midgard cases identical to Mesa's pan_arch(). Modern Mali
     * (Bifrost and later) use the architecture major field directly. */
    switch ((uint32_t)((gpu_id >> 16) & 0xffffu)) {
    case 0x600:
    case 0x620:
    case 0x720:
        return 4;
    case 0x750:
    case 0x820:
    case 0x830:
    case 0x860:
    case 0x880:
        return 5;
    default:
        return (int)((gpu_id >> 28) & 0xfu);
    }
}

/* Canonical Mesa/upstream model names. Used only as an explicitly-marked
 * fallback when the kbase UAPI cannot return GPU_ID. */
static int arch_from_name(const char *name)
{
    if (!name)
        return -1;
    /* G725/G925 share the same upstream arch but some old userspaces report
     * both under the same name. Do not use that ambiguous string for selection;
     * only kbase GPU_ID is authoritative. Keep this fallback conservative. */
    if (strstr(name, "G925") || strstr(name, "G625"))
        return 13;
    /* G725 is historically emitted for both v12/v13 hardware by older
     * userspaces. It is not safe to invent an arch from that string. */
    if (strstr(name, "G725"))
        return -1;
    if (strstr(name, "G1-Ultra") || strstr(name, "G1-Premium") ||
        strstr(name, "G1-Pro"))
        return 14;
    if (strstr(name, "G720") || strstr(name, "G620"))
        return 12;
    if (strstr(name, "G715") || strstr(name, "G615"))
        return 11;
    if (strstr(name, "G710") || strstr(name, "G610") ||
        strstr(name, "G510") || strstr(name, "G310"))
        return 10;
    if (strstr(name, "G77") || strstr(name, "G78") ||
        strstr(name, "G68") || strstr(name, "G57"))
        return 9;
    if (strstr(name, "G76") || strstr(name, "G52") ||
        strstr(name, "G51") || strstr(name, "G31"))
        return 7;
    if (strstr(name, "G72") || strstr(name, "G71"))
        return 6;
    return -1;
}

#ifndef HUSK_GPU_PROBE_SELFTEST
static void kbase_query(struct kbase_info *out)
{
    memset(out, 0, sizeof *out);
    out->gpu_id = 0;

    int fd = open("/dev/mali0", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        set_error(out->error, sizeof out->error, "open", errno);
        return;
    }

    struct kbase_ioctl_version_check ver;
    memset(&ver, 0, sizeof ver);
    if (ioctl(fd, KBASE_IOCTL_VERSION_CHECK_CSF, &ver) == 0) {
        out->csf = 1;
    } else {
        const int csf_errno = errno;
        memset(&ver, 0, sizeof ver);
        if (ioctl(fd, KBASE_IOCTL_VERSION_CHECK_JM, &ver) != 0) {
            const int jm_errno = errno;
            snprintf(out->error, sizeof out->error,
                     "version_check:csf=%d,jm=%d", csf_errno, jm_errno);
            close(fd);
            return;
        }
    }
    out->major = ver.major;
    out->minor = ver.minor;

    struct kbase_ioctl_set_flags flags;
    memset(&flags, 0, sizeof flags);
    flags.create_flags = BASE_CONTEXT_CREATE_FLAG_NONE;
    out->set_flags_ok = ioctl(fd, KBASE_IOCTL_SET_FLAGS, &flags) == 0;
    const int set_flags_errno = out->set_flags_ok ? 0 : errno;

    void *tracking = mmap(NULL, TRACKING_PAGE_BYTES, PROT_NONE, MAP_SHARED,
                          fd, BASE_MEM_MAP_TRACKING_HANDLE);
    out->tracking_ok = tracking != MAP_FAILED;
    const int tracking_errno = out->tracking_ok ? 0 : errno;

    struct kbase_ioctl_get_gpuprops gp;
    memset(&gp, 0, sizeof gp);
    int size_ret = ioctl(fd, KBASE_IOCTL_GET_GPUPROPS, &gp);
    if (size_ret <= 0 || size_ret > (int)PROP_BUF_LIMIT) {
        const int size_errno = size_ret < 0 ? errno : 0;
        snprintf(out->error, sizeof out->error,
                 "gpuprops_size:%d/%d,set_flags=%d/%d,tracking=%d/%d",
                 size_ret, size_errno, out->set_flags_ok, set_flags_errno,
                 out->tracking_ok, tracking_errno);
        if (out->tracking_ok)
            munmap(tracking, TRACKING_PAGE_BYTES);
        close(fd);
        return;
    }

    const size_t size = (size_t)size_ret;
    uint8_t *props = calloc(1, size);
    if (!props) {
        snprintf(out->error, sizeof out->error, "gpuprops_alloc");
        if (out->tracking_ok)
            munmap(tracking, TRACKING_PAGE_BYTES);
        close(fd);
        return;
    }

    gp.buffer = (uint64_t)(uintptr_t)props;
    gp.size = (uint32_t)size;
    int filled = ioctl(fd, KBASE_IOCTL_GET_GPUPROPS, &gp);
    if (filled <= 0) {
        const int err = filled < 0 ? errno : 0;
        if (err)
            set_error(out->error, sizeof out->error, "gpuprops_fill", err);
        else
            snprintf(out->error, sizeof out->error, "gpuprops_fill:empty");
    } else {
        const size_t used = (size_t)filled < size ? (size_t)filled : size;
        out->gpu_id = gpu_id_from_props(props, used);
        if (!out->gpu_id)
            snprintf(out->error, sizeof out->error, "gpuprops_no_gpu_id");
        else
            out->ok = 1;
    }

    free(props);
    if (out->tracking_ok)
        munmap(tracking, TRACKING_PAGE_BYTES);
    close(fd);
}

static void vk_query(const char *path, struct vk_info *out)
{
    memset(out, 0, sizeof *out);
    out->arch = -1;
    if (!path || !*path) {
        snprintf(out->error, sizeof out->error, "no_path");
        return;
    }

    void *handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        const char *why = dlerror();
        snprintf(out->error, sizeof out->error, "dlopen:%s", why ? why : "unknown");
        return;
    }

    PFN_vkGetInstanceProcAddr gipa =
        (PFN_vkGetInstanceProcAddr)dlsym(handle, "vk_icdGetInstanceProcAddr");
    if (!gipa)
        gipa = (PFN_vkGetInstanceProcAddr)dlsym(handle, "vkGetInstanceProcAddr");
    if (!gipa) {
        snprintf(out->error, sizeof out->error, "no_entry");
        dlclose(handle);
        return;
    }

    PFN_vkCreateInstance create =
        (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance");
    if (!create) {
        snprintf(out->error, sizeof out->error, "no_create");
        dlclose(handle);
        return;
    }

    VkApplicationInfo app;
    memset(&app, 0, sizeof app);
    app.sType = 0; /* VK_STRUCTURE_TYPE_APPLICATION_INFO */
    app.pApplicationName = "husk-gpu-probe";
    app.apiVersion = 1u << 22; /* Vulkan 1.0 */

    VkInstanceCreateInfo ci;
    memset(&ci, 0, sizeof ci);
    ci.sType = 1; /* VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO */
    ci.pApplicationInfo = &app;

    VkInstance instance = NULL;
    int32_t result = create(&ci, NULL, &instance);
    if (result != 0 || !instance) {
        snprintf(out->error, sizeof out->error, "create:%d", result);
        dlclose(handle);
        return;
    }

    PFN_vkEnumeratePhysicalDevices enumerate =
        (PFN_vkEnumeratePhysicalDevices)gipa(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties get_properties =
        (PFN_vkGetPhysicalDeviceProperties)gipa(instance,
                                                "vkGetPhysicalDeviceProperties");
    PFN_vkDestroyInstance destroy =
        (PFN_vkDestroyInstance)gipa(instance, "vkDestroyInstance");
    if (!enumerate || !get_properties) {
        snprintf(out->error, sizeof out->error, "no_enum");
        if (destroy)
            destroy(instance, NULL);
        dlclose(handle);
        return;
    }

    uint32_t count = 0;
    result = enumerate(instance, &count, NULL);
    if (result != 0 || count == 0) {
        snprintf(out->error, sizeof out->error, "enum:%d count=%u", result, count);
        if (destroy)
            destroy(instance, NULL);
        dlclose(handle);
        return;
    }

    VkPhysicalDevice devices[8];
    if (count > 8)
        count = 8;
    result = enumerate(instance, &count, devices);
    if (result != 0 || count == 0) {
        snprintf(out->error, sizeof out->error, "enum2:%d count=%u", result, count);
        if (destroy)
            destroy(instance, NULL);
        dlclose(handle);
        return;
    }

    union {
        uint64_t align;
        unsigned char bytes[4096];
    } props;
    memset(&props, 0, sizeof props);
    get_properties(devices[0], props.bytes);

    memcpy(&out->api, props.bytes, sizeof out->api);
    memcpy(out->name, props.bytes + 20, 256);
    out->name[256] = 0;
    out->devices = count;
    out->arch = arch_from_name(out->name);
    out->ok = 1;
    if (destroy)
        destroy(instance, NULL);
    dlclose(handle);
}
#endif

#ifdef HUSK_GPU_PROBE_SELFTEST
static size_t append_prop(uint8_t *buf, size_t offset, uint32_t key,
                          uint32_t size_code, uint64_t value)
{
    uint32_t hdr = (key << 2) | size_code;
    const size_t value_size = (size_t)1 << size_code;
    memcpy(buf + offset, &hdr, sizeof hdr);
    memcpy(buf + offset + sizeof hdr, &value, value_size);
    return offset + sizeof hdr + value_size;
}

static int selftest(void)
{
    uint8_t props[128];
    size_t used = 0;
    used = append_prop(props, used, KBASE_GPUPROP_RAW_GPU_ID, 2, 0xc8700010u);
    if (gpu_id_arch(gpu_id_from_props(props, used)) != 12)
        return 1;

    used = 0;
    used = append_prop(props, used, KBASE_GPUPROP_PRODUCT_ID, 2, 0xc870u);
    used = append_prop(props, used, KBASE_GPUPROP_MAJOR_REVISION, 0, 4);
    used = append_prop(props, used, KBASE_GPUPROP_MINOR_REVISION, 0, 0);
    used = append_prop(props, used, KBASE_GPUPROP_VERSION_STATUS, 0, 1);
    if (gpu_id_arch(gpu_id_from_props(props, used)) != 12)
        return 2;

    if (arch_from_name("Mali-G720-Immortalis") != 12) return 3;
    if (arch_from_name("Mali-G620") != 12) return 4;
    if (arch_from_name("Mali-G76") != 7) return 5;
    if (arch_from_name("Mali-G52 r1") != 7) return 6;
    if (arch_from_name("Mali-G310v5") != 10) return 7;
    if (arch_from_name("Mali-G925-Immortalis") != 13) return 8;
    if (arch_from_name("Mali-G725") != -1) return 9;
    if (arch_from_name("Mali-G1-Ultra") != 14) return 10;
    if (arch_from_name("unknown") != -1) return 11;
    if (gpu_id_arch(0x06000000u) != 4) return 12;
    if (gpu_id_arch(0x07500000u) != 5) return 13;
    if (!valid_arch(6) || valid_arch(5) || valid_arch(16)) return 14;
    return 0;
}

int main(void)
{
    const int result = selftest();
    printf("selftest=%s\n", result ? "FAIL" : "PASS");
    return result;
}
#else
int main(int argc, char **argv)
{
    struct kbase_info kbase;
    struct vk_info vk;
    const char *vk_path = NULL;
    int force_vk = 0;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--vk") == 0)
            force_vk = 1;
        else if (!vk_path)
            vk_path = argv[i];
    }

    kbase_query(&kbase);
    const int kbase_arch = kbase.ok ? gpu_id_arch(kbase.gpu_id) : -1;
    const int kbase_usable = kbase.ok && valid_arch(kbase_arch);
    const int vk_queried = !kbase_usable || force_vk;
    if (vk_queried)
        vk_query(vk_path, &vk);
    else
        memset(&vk, 0, sizeof vk);

    int arch = -1;
    const char *source = NULL;
    const char *authority = NULL;
    if (kbase_usable) {
        arch = kbase_arch;
        source = "kbase";
        authority = "authoritative_arch";
    } else if (kbase.ok) {
        snprintf(kbase.error, sizeof kbase.error,
                 "gpu_id_arch_invalid:%d", kbase_arch);
    }
    if (arch < 0 && vk_queried && vk.ok && valid_arch(vk.arch)) {
        arch = vk.arch;
        source = "vk_name";
        authority = "fallback_name";
    }

    if (arch < 0) {
        printf("status=err reason=no_arch");
        if (kbase.error[0])
            printf(" kbase_err=%s", kbase.error);
        else
            printf(" kbase_err=gpu_id_unavailable");
        if (vk_queried && vk.error[0])
            printf(" vk_err=%s", vk.error);
        else if (vk_queried && vk.ok)
            printf(" vk_err=unknown_name");
        printf("\n");
        return 1;
    }

    printf("status=ok arch=%d source=%s authority=%s scope=arch",
           arch, source, authority);
    if (kbase.ok) {
        printf(" gpu_id=0x%016" PRIx64 " backend=%s uapi=%u.%u",
               kbase.gpu_id, kbase.csf ? "CSF" : "JM",
               kbase.major, kbase.minor);
        if (!kbase.set_flags_ok)
            printf(" handshake=partial");
    } else if (kbase.error[0]) {
        printf(" kbase_err=%s", kbase.error);
    }

    if (!vk_queried) {
        printf(" vk=skipped");
    } else if (vk.ok) {
        printf(" vk=ok name=%s api=%u.%u.%u devices=%u",
               vk.name, vk.api >> 22, (vk.api >> 12) & 0x3ffu,
               vk.api & 0xfffu, vk.devices);
    } else if (vk.error[0]) {
        printf(" vk_err=%s", vk.error);
    }
    printf("\n");
    /* --vk is the runtime gate used before selecting the universal ICD.
     * Arch probing alone must never turn a non-enumerable driver into a
     * successful selection. */
    return (force_vk && !vk.ok) ? 2 : 0;
}
#endif
