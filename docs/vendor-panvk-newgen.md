# 新代 Mali PanVK（universal，v6–v14）资产来源

**状态：只入库，未接线。** `app/src/main/assets/husk/mali-vk-newgen/` 里的文件目前
没有任何代码引用；现有 `mali-vk/`（FristOneRR 1.2.0）路径与行为不变。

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
| ABI | Linux aarch64 / glibc；`DT_NEEDED` 只有 `libc.so.6` `libm.so.6`；最高需要 `GLIBC_2.38` |
| 覆盖 | arch v6–v14 一颗通吃（含 v11、v13、v14） |
| WSI | `VK_KHR_xcb_surface` / `xlib_surface` / `wayland_surface` / `android_surface` |
| 型号表 | 含 `G925-Immortalis`（按核数 + 光追区分，不再误报 G725） |
| 上游实测 | v13 Immortalis-G925 MC12（Galaxy Tab S11 Ultra）PanProbe 41/41；v9/v10/v11/v12/v14 亦有真机记录 |
| 许可 | Mesa / 上游 MIT（`LICENSE-Mesa.txt` 随资产） |

参考实现（上游 Credits 里点名的同圈子项目，共享补丁）：
`bmdhacks/malisx2`（v7/v9/v11，最活跃）、`wonderkast02/panvk-g720-kbase-csf`（v10/v12）、
`Noysz/panvk-g99-jm`（v9）、`LukeValen/panvk-mali-g52`（v7）、`FristOneRR-Panvk-Source`（JM 基础）。

## 尚未验证（UNVERIFIED）

1. 在我们的 husk 环境（guest 里的 `/dev/mali0` 视图 + seccomp + 自研 loader）下能否打开设备。
   上游只证明过 Android bionic App 与其自带 loader。
2. 桌面（Mutter 46 → Cogl → Zink → PanVK）实际帧率与稳定性。
3. 与 `mali-vk/`（FristOneRR）在同一次会话里共存时的 ICD 选择结果。

以上必须在 v13/v11 真机上验，不能在已验证的 v9 / 高通机上代替。
