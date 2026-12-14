# 新代 Mali PanVK（universal，v6–v14）资产来源

**状态：已接线。** `app/src/main/assets/husk/mali-vk-newgen/` 由 `HuskRuntime`
安装，`GpuRuntimeEnvironment` 在会话启动时按 kbase 的 `RAW_GPU_ID` 选路：
universal 新驱动默认使用本目录；只有 kbase `RAW_GPU_ID` 权威判定 arch ≤9 时才保留 `mali-vk/`（FristOneRR 1.2.0）。arch 不可读或候选 ICD 枚举失败仍保留新版，并记录明确原因。
旧路径仍是已验证 v9 设备的保守后备；v10 起使用 universal 驱动。

## 为什么加这一份

现用的 FristOneRR 1.2.0 是"单档"实现（只在 Mali-G77 / arch v9 上调通），它的
`panvk_physical_device.c` 里：

- `case 6/7/9/14` 需要 `PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1` 才放行；
- `case 10/12/13` 直接放行；
- `case 11`（Immortalis-G715 / Mali-G615 = 天玑 9200/8300 系）落 `default:` → **硬拒绝**；
- 型号表没有 `G925`，v13 的 `PAN_PROD_ID(13,8,0)` 只能匹配到 `G725` 那条。

后果：Mali 家族 6 档里我们只在 v9 上验证过（1/6），新芯片一律不可用。

## 这份文件是什么

| 项 | 值 |
|---|---|
| 上游项目 | `zenithblue-oss/panvk-kbase-android` |
| 版本 | `panvk-kbase-v26.3.1`（build 122i） |
| 驱动身份 | Mesa 26.3.0-devel (git-795ca7ff3e, p0175, 2026-10-31) |
| 资产 | `libvulkan_panfrost-glibc-aarch64.so` → 本地改名 `libvulkan_panfrost_newgen.so` |
| SHA-256 | `063bcf0cacd6605458f01530e7fc4f4de43cda7d7a995d9518e1a6e38f5d0db6`（与 release `SHA256SUMS` 一致） |
| ABI | Linux aarch64 / glibc；最高需要 `GLIBC_2.38` |
| 共享库依赖 | 上游 ICD 的 `DT_NEEDED` 还包含 `libSPIRV-Tools.so`、Wayland 1.24、libxcb 1.17 的 DRI3/Present（以及 rootfs 已有的 X11/XCB/DRM/expat/zlib/libstdc++ 等）；缺任一依赖会让 `dlopen` 失败 |
| 随包补丁库 | `libSPIRV-Tools.so`（`079f3344…6c`）、`libwayland-client.so.0`（`71579a32…11`）、`libxcb-dri3.so.0`（`4570e7ca…b9`）、`libxcb-present.so.0`（`b0f5da60…06`）；均 `p_align=0x10000` |
| SPIRV-Tools 来源 | Ubuntu 24.04 arm64 `spirv-tools 2023.6~rc1-2` 静态包重建为 shared object，Apache-2.0 |
| Wayland/XCB 来源 | Ubuntu 26.04 arm64 `libwayland-client0 1.24.0-2`、`libxcb-dri3-0/libxcb-present0 1.17.0-2ubuntu1`；ABI SONAME 不变，最高需要 `GLIBC_2.38` |
| 覆盖 | arch v6–v14 一颗通吃（含 v11、v13、v14） |
| WSI | `VK_KHR_xcb_surface` / `xlib_surface` / `wayland_surface` / `android_surface` |
| 型号表 | 含 `G925-Immortalis`（按核数 + 光追区分，不再误报 G725） |
| 上游实测 | v13 Immortalis-G925 MC12（Galaxy Tab S11 Ultra）PanProbe 41/41；v9/v10/v11/v12/v14 亦有真机记录 |
| 许可 | Mesa / 上游 MIT（`LICENSE-Mesa.txt` 随资产）；SPIRV-Tools Apache-2.0（`LICENSE-Apache-2.0.txt` 随资产） |

参考实现（上游 Credits 里点名的同圈子项目，共享补丁）：
`bmdhacks/malisx2`（v7/v9/v11，最活跃）、`wonderkast02/panvk-g720-kbase-csf`（v10/v12）、
`Noysz/panvk-g99-jm`（v9）、`LukeValen/panvk-mali-g52`（v7）、`FristOneRR-Panvk-Source`（JM 基础）。

## 2026-12-14 实机进展

- 天玑 9500S（arch v13）与天玑 8200（Mali-G610，arch v10）均已由用户实机确认“完美运行”。
- 这证明 v10 与 v13 的 guest kbase + universal 驱动 + 桌面链路至少各有一条可走通；
  但不等于所有同 arch 机型、长时间稳定性或全程硬件加速都已覆盖。
- 天玑 9400E 的官方 GPU 是 Immortalis-G720 MC12，`arch v12`，不是 G925/v13；其“能进桌面但切换页面有白横线”的反馈，纳入新代 Mali 宿主 AHB 呈现路径的最终包复测。
- LinuxHub App 在权威探针确认 `arch >= 10` 后，本地 SurfaceView 复用远程呈现的宿主线性 AHB 环：guest 写入 AHB，宿主 lock / cache sync 后用 GL 上传并由 `eglSwapBuffers` 输出；GLES3 直接按 gralloc stride 上传，GLES2 保留逐行打包兜底。桌面分辨率与 `desktopFps` 仍取设置页。高通、旧 v9 与远程编码器 ES2 路径不变。

## 尚未验证（UNVERIFIED）

1. 9500S / 8200 已由用户实机确认正常使用，但仍需日志确认会话实际使用的是硬件 Zink/EGL 还是 llvmpipe。
   新探针把“内核 arch 可读”和“候选驱动可枚举”分开记录；`authority=authoritative_arch`
   只对 arch 负责，不能当成桌面可用证明。arch ≥ 10 时还会用 `--vk` 实测候选 ICD；
   枚举失败会记录 `reason=newgen_vk_unavailable_default_newgen`，仍保留新版。`source=vk_name /
   authority=fallback_name` 只用于诊断，**不参与 ICD 选择**。
2. 桌面（Mutter 46 → Cogl → Zink → PanVK）实际帧率与稳定性。
3. 与 `mali-vk/`（FristOneRR）在同一次会话里共存时的 ICD 选择结果。

v10 的天玑 8200 与 v13 的天玑 9500S 已完成用户侧端到端验收；G710、v11、其余 v13 / v14 机型以及长时间稳定性仍需真机验收，不能用 v9 / 高通机代替。

2026-12-14 备注：9400E（G720 / v12）的早期小窗或大窗 139、白横线与 AFBC/WSI pitch 的关系尚未证实；历史 9500S 小窗 139 需按最终宿主 AHB 呈现包复测。全局 32/16 客户区对齐继续保持撤回，不能改变高通或 MediaTek 的 `exact / custom / scaled` 桌面尺寸。

## 发布前 ABI/加载检查（2026-12-14）

对 APK 资产目录和 rootfs 的同名运行库做了一次离线加载审计：

```text
$ LD_LIBRARY_PATH=<assets>/husk/mali-vk-newgen:<rootfs>/usr/lib/aarch64-linux-gnu \
    ldd -r libvulkan_panfrost_newgen.so
# 无 undefined symbol / not found

$ dlopen(libvulkan_panfrost_newgen.so, RTLD_NOW)
dlopen=ok vk_icdGetInstanceProcAddr=ok
```

这证明**动态依赖闭包和 ICD 入口能被加载**，不证明 `/dev/mali0` ioctl、Vulkan 物理设备、
EGL/Zink 或 Mutter 上屏成功。后者仍必须在 v13/v11 真机验收。首轮检查曾实际发现：

- 原 rootfs 缺 `libSPIRV-Tools.so`；
- 原 Wayland 1.22 缺 `wl_fixes_interface` / `wl_display_create_queue_with_name`；
- 原 libxcb 1.15 缺 `xcb_dri3_import_syncobj_checked` / `xcb_dri3_free_syncobj` / `xcb_present_pixmap_synced`。

上述四类资产已按 SHA-256 钉进 `newgenVkFiles`，安装后仍由 `ldd -r` + `dlopen` 复核。
