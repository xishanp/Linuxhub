# LinuxHub Compatibility Summary

> This is a readable summary. The canonical evidence tables are [`docs/gpu-compat-matrix.md`](../gpu-compat-matrix.md) and [`docs/device-reports/confirmed-devices.md`](../device-reports/confirmed-devices.md). A confirmed GPU family is not a promise that every phone with that GPU will work.

## 中文兼容性摘要

- **天玑 / MediaTek Dimensity Mali：** 走 `Mali → Zink → PanVK → kbase`。内置 universal PanVK 覆盖 Mali arch v6–v14；当前 v9–v14 对应的 Mali-G77、G610/G710、G615/G715、G720 MC12、G925 MC12 与 Mali v14 均已获实机或用户反馈确认可进 GNOME 桌面。天玑 9000S（G710 / v10）、9200（G715 / v11）与 9500（Mali v14 / v14）来自短视频平台用户反馈，原始六台阶日志未归档；v6/v7 Helio 仍未实测。
- **高通 Adreno：** 也支持，走 `Adreno → Zink → Turnip → KGSL`；天玑路线覆盖代际更多、适配更深，但高通同样是正式支持的本地 GPU 路线。
- **无root 前提：** Android 9+、ARM64；无需 root、解锁 BL 或 Magisk。受普通 Android 应用权限限制，Linux 用户态没有 Android 硬件视频解码/DRM 节点，也不能把 Vulkan 设备枚举当成桌面必然可用。
- **本地显示：** 完整 GNOME 46 / Mutter 46 / Wayland 桌面，由 HuskWD 直连 SurfaceFlinger；不是 X11/Xorg 或 VNC 桌面，远程桌面是可选项。

## GPU driver routes

| Platform | Route | Notes |
| --- | --- | --- |
| MediaTek Mali (deeper multi-generation route) | `Mali → Zink → PanVK → kbase` | Vulkan through PanVK; OpenGL through Zink. |
| Qualcomm Adreno (also supported) | `Adreno → Zink → Turnip → KGSL` | Vulkan through Turnip; OpenGL through Zink. |
| Mali universal driver | PanVK `panvk-kbase-v26.3.1` package, Mesa 26.3-devel | Covers Mali arch v6–v14; selected by default. |
| Mali legacy fallback | FristOneRR 1.2.0 PanVK | Only selected when the authoritative kbase probe reports `arch <= 9`. |

MediaTek Mali is the deeper multi-generation GPU route; Qualcomm Adreno is also supported as a separate Turnip path. The authoritative probe reads kbase `RAW_GPU_ID` and computes arch from the Mesa `pan_arch()` rules. If kbase UAPI is unavailable, `deviceName` is diagnostic only and does not select an ICD; the universal driver remains the default. [`docs/vendor-panvk-newgen.md`](../vendor-panvk-newgen.md) records asset provenance and ABI checks.

## Mali / Dimensity status

Current evidence summary (matrix updated 2026-12-28):

| GPU family | Arch | Driver route | Current status |
| --- | --- | --- | --- |
| Mali-G77 MC9 (RMX3357) | v9 | Legacy FristOneRR 1.2.0 | **Verified** — end-to-end desktop, 30-minute stability and presentation evidence |
| Mali-G610 (Dimensity 8200) | v10 | Universal PanVK | **Verified** — user end-to-end desktop confirmation |
| Mali-G615 (Dimensity 8300 family) | v11 | Universal PanVK | **Verified** — user end-to-end desktop confirmation |
| Mali-G720 MC12 (Dimensity 9300 / 9300+ / 9400E) | v12 | Universal PanVK | **Verified** — user confirms the V12 family works |
| Mali-G925 MC12 (Dimensity 9400 / 9500S) | v13 | Universal PanVK | **Verified** — user confirms the V13 family works; 9500S PanProbe is 41/41 |
| Mali-G710 (Dimensity 9000S) | v10 | Universal PanVK | **Verified — short-video platform user feedback** (raw six-stage logs not archived) |
| Mali-G715 (Dimensity 9200) | v11 | Universal PanVK | **Verified — short-video platform user feedback** (raw six-stage logs not archived) |
| Mali v14 (Dimensity 9500) | v14 | Universal PanVK | **Verified — short-video platform user feedback** (raw six-stage logs not archived) |

Important boundaries:

- “v6–v14 driver coverage” describes the driver's supported architecture range; v9–v14 have real-device or user-feedback end-to-end confirmation, while v6/v7 Helio remains untested.
- “v9–v14 confirmed” means the listed GPU families have real-device or user-feedback end-to-end confirmation; it does not mean every Dimensity model is verified.
- The merged `Mali-G725/G925` device name in the new driver is expected. The legacy driver lacks a G925 entry and is only a fallback for `arch <= 9`.
- The G710 / G715 / Mali v14 confirmations are short-video platform user end-to-end feedback; raw six-stage logs and 30-minute traces have not been archived. v12/v13 confirmations likewise do not all have raw logs. Do not invent per-stage numbers for those families.

## Qualcomm / Adreno status

| Device / GPU | Current status |
| --- | --- |
| PLE110 / Adreno 825 (SM8735) | Verified end-to-end desktop use |
| iQOO Neo 11 / Adreno 830v1 (Snapdragon 8 Elite class) | Verified end-to-end desktop use |
| vivo S20 (V2429A) / third-generation Snapdragon 7 / Adreno | Verified end-to-end desktop use; GPU sub-model not recorded |
| Other Adreno devices | May use the Turnip route, but require device-specific evidence before claiming support |

## Platform requirements

| Requirement | Current position |
| --- | --- |
| Android | API 28 / Android 9 and above |
| ABI | ARM64 / aarch64 only |
| Root / bootloader | No root, no bootloader unlock, no Magisk |
| App-private directory | Must be writable and executable; `noexec` blocks the runtime |
| Kernel reference | Android 13 / kernel 4.19 / 4 KiB pages verified; 16 KiB and 64 KiB pages unverified |
| Seccomp / SELinux | Vendor policy must allow the runtime's required system calls |
| Linux desktop | Ubuntu 24.04.4 + GNOME Shell 46 / Mutter 46 / Wayland; local presentation uses HuskWD, not X11/Xorg forwarding or VNC |
| KDE desktop | Ubuntu 26.04 + KDE Plasma / KWin 6.6 Anland; grayscale testing, not the stable default |

## How to report a new device

Follow [`docs/device-reports/README.md`](../device-reports/README.md): add one row to [`confirmed-devices.md`](../device-reports/confirmed-devices.md) with device, SoC, GPU, arch (or `UNKNOWN`), version and result. No logs are required for the simple success register. Only claim a GPU family or device after the user actually reaches the GNOME desktop.
