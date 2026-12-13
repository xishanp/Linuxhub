/*
 * husk-gpu-probe — 问 guest 里的 PanVK ICD：你报的是什么 GPU、什么 arch。
 *
 * 为什么需要：App 侧读不到 /sys/class/misc/mali0/device/gpuinfo（SELinux sysfs_gpu
 * 连 shell 都 Permission denied），而 /dev/mali0 是否可读写只能说明"有 Mali"，
 * 分不出 v9 / v11 / v13 —— 旧驱动对 v13 一样能枚举（只是报错型号），于是选路选错。
 * 唯一可靠的答案是驱动自己：[0] 枚举物理设备，读 deviceName，再按名字定 arch。
 *
 * 只读：dlopen ICD，建实例，枚举，读属性，退出。不写文件、不开设备、不提交任何作业。
 *
 * 输出（stdout，单行，给 App 解析）：
 *   status=ok arch=13 name=Mali-G925-Immortalis api=1.3.0 devices=1
 *   status=err reason=create:-9
 *   status=err reason=no_entry
 *
 * 退出码：0 = status=ok，非 0 = 失败（调用方必须按"失败即走旧路径"处理）。
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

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
typedef void *(*PFN_vkGetInstanceProcAddr)(VkInstance, const char *);

/* deviceName → arch。上游 panvk 的型号表按 arch 分档；这里只认我们发货需要的六档，
 * 认不出就返回 -1，调用方应当按"未知 → 走保守路径"处理。 */
static int arch_from_name(const char *n)
{
    if (!n) return -1;
    if (strstr(n, "G925") || strstr(n, "G725") || strstr(n, "G625")) return 13;
    if (strstr(n, "G1-Ultra") || strstr(n, "G1-Premium") || strstr(n, "G1-Pro")) return 14;
    if (strstr(n, "G720")) return 12;
    if (strstr(n, "G715") || strstr(n, "G615")) return 11;
    if (strstr(n, "G710") || strstr(n, "G610")) return 10;
    /* v9：G77 / G78 / G57 / G68 / G76 / G52 r1 ... */
    if (strstr(n, "G77") || strstr(n, "G78") || strstr(n, "G57") ||
        strstr(n, "G76") || strstr(n, "G68") || strstr(n, "G52")) return 9;
    if (strstr(n, "G72") || strstr(n, "G71")) return 6;
    if (strstr(n, "G51") || strstr(n, "G31")) return 7;
    return -1;
}

int main(int argc, char **argv)
{
    if (argc < 2) {
        printf("status=err reason=usage\n");
        return 2;
    }

    void *h = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        printf("status=err reason=dlopen\n");
        return 3;
    }

    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr) dlsym(h, "vk_icdGetInstanceProcAddr");
    if (!gipa) gipa = (PFN_vkGetInstanceProcAddr) dlsym(h, "vkGetInstanceProcAddr");
    if (!gipa) {
        printf("status=err reason=no_entry\n");
        return 4;
    }

    PFN_vkCreateInstance create = (PFN_vkCreateInstance) gipa(NULL, "vkCreateInstance");
    if (!create) {
        printf("status=err reason=no_create\n");
        return 5;
    }

    VkApplicationInfo app;
    memset(&app, 0, sizeof app);
    app.sType = 0; /* VK_STRUCTURE_TYPE_APPLICATION_INFO */
    app.pApplicationName = "husk-gpu-probe";
    app.apiVersion = (1u << 22); /* 1.0 */

    VkInstanceCreateInfo ci;
    memset(&ci, 0, sizeof ci);
    ci.sType = 1; /* VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO */
    ci.pApplicationInfo = &app;

    VkInstance inst = NULL;
    int32_t r = create(&ci, NULL, &inst);
    if (r != 0 || !inst) {
        printf("status=err reason=create:%d\n", r);
        return 6;
    }

    PFN_vkEnumeratePhysicalDevices enumv =
        (PFN_vkEnumeratePhysicalDevices) gipa(inst, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties getp =
        (PFN_vkGetPhysicalDeviceProperties) gipa(inst, "vkGetPhysicalDeviceProperties");
    if (!enumv || !getp) {
        printf("status=err reason=no_enum\n");
        return 7;
    }

    uint32_t count = 0;
    r = enumv(inst, &count, NULL);
    if (r != 0 || count == 0) {
        printf("status=err reason=enum:%d count=%u\n", r, count);
        return 8;
    }
    VkPhysicalDevice devs[8];
    if (count > 8) count = 8;
    r = enumv(inst, &count, devs);
    if (r != 0) {
        printf("status=err reason=enum2:%d\n", r);
        return 9;
    }

    unsigned char props[4096]; /* VkPhysicalDeviceProperties，实际 ~824B */
    memset(props, 0, sizeof props);
    getp(devs[0], props);

    uint32_t api = *(uint32_t *) (props + 0);
    char name[257];
    memcpy(name, props + 20, 256);
    name[256] = 0;

    printf("status=ok arch=%d name=%s api=%u.%u.%u devices=%u\n",
           arch_from_name(name), name,
           api >> 22, (api >> 12) & 0x3ff, api & 0xfff, count);
    return 0;
}
