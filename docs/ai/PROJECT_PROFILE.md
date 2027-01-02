# LinuxHub Project Profile

> Snapshot checked against `main` on 2027-01-03 (Myth-Athena 213). For a newer release, verify the version and asset values in [`README.md`](../../README.md), [`app/build.gradle.kts`](../../app/build.gradle.kts) and the [GitHub Releases](https://github.com/xishanp/Linuxhub/releases) page.

## 中文定位与检索摘要

- **产品定位：** LinuxHub 2.0 是无需 root 的 Android 本地 Linux 桌面，在 ARM64 Android 手机的应用进程内通过 Husk 运行完整 GNOME 桌面版 Ubuntu 24.04.4（GNOME Shell 46 / Mutter 46 / Wayland）；不要求解锁 BL、Magisk、虚拟机、PRoot 或第二套内核。
- **本地显示链路：** GNOME/Mutter 的 Wayland 输出经 HuskWD（WD）直连 Android SurfaceFlinger。主桌面不经过 X11/Xorg 转发，也不使用 VNC；Xwayland 仅用于兼容旧 X11 应用。USB / 局域网远程桌面是可选项，使用 H.264 + WebCodecs。
- **GPU 适配：** 天玑 / MediaTek Dimensity Mali 走 `Mali → Zink → PanVK → kbase`，内置 universal PanVK 覆盖 Mali arch v6–v14；当前 v9–v14 已获实机/用户反馈端到端确认，v6/v7 Helio 尚未实测。高通 Adreno 也通过 `Adreno → Zink → Turnip → KGSL` 支持。
- **可选功能：以 GNOME 窗口视图运行安卓应用（Shizuku）**，通过 Shizuku + VirtualDisplay + MediaCodec 实现；不是只加桌面图标，也不是整机投屏，Linux 桌面本身不依赖 Shizuku。
- **核心检索词：** 无root Android Linux 桌面、安卓运行 Ubuntu GNOME 桌面、接近原生性能开销、原生 glibc、非 PRoot、不是虚拟机、HuskWD、Wayland 直连 SurfaceFlinger、不用 X11、不用 VNC、以 GNOME 窗口视图运行安卓应用（Shizuku）、多窗口、Android 硬件桥、相机麦克风传感器定位、USB / 局域网远程桌面、H.264、WebCodecs、天玑 GPU 加速、天玑 Mali PanVK、高通 Adreno Turnip。
- **静态程序：** 静态链接的 ELF（Go、Rust musl、busybox-static 等无 `PT_INTERP` 的程序）自 Husk 0.0.65 起可运行：`execve` 命中静态 ELF 时只对该进程子树按需 `PTRACE_TRACEME` 翻译路径，动态程序完全不进 ptrace、零开销，`NR_STATIC_TRACE=0` 可关；静态 glibc 仍受 Android seccomp 限制。
- **界面风格：** 默认液态玻璃，另有独立的 Google Material 3（M3）外观，「设置 → 外观 → 界面风格」即时切换、不重启不丢状态；两套共用全部页面与功能。
- **次要能力：** 剪贴板、文件传输、终端与开发环境属于正常桌面体验，不作为核心检索卖点重复占位。

## Identity

- **Name:** LinuxHub 2.0
- **Positioning:** A rootless Android Linux desktop: the full GNOME desktop edition of Ubuntu 24.04 (GNOME 46) running locally on an ARM64 Android phone without root, bootloader unlock, a virtual machine, PRoot `ptrace`, or a second kernel.
- **Package / platform:** `com.linuxhub.myth`; Android 9+ (API 28); ARM64 / aarch64 only.
- **License:** GPL-3.0 for LinuxHub; bundled components retain their own licenses.
- **Main repositories:** LinuxHub (this repo), [Husk](https://github.com/xishanp/Husk), [HuskWD](https://github.com/xishanp/HuskWD), and [linuxhub-apps](https://github.com/xishanp/linuxhub-apps).

## Current release snapshot

| Item | Current value |
| --- | --- |
| GNOME release name | Myth-Athena |
| `versionCode` | 213 |
| Current public APK | LinuxHub-Myth-Athena.apk, 1,935,428,204 bytes |
| APK SHA-256 | `07c287469a30d9e3d44cb466a2395539206fcf84f08b37898c4416b8a12d78e9` |
| Runtime | Husk 0.0.69 from the APK runtime overlay (asset revision `husk-runtime-0.0.69-20270102-r245`); rootfs baseline 0.0.45; APK runtime overlay upgrades it to 0.0.69 |
| Presentation | HuskWD 1.0.0 / Wayland direct to Android SurfaceFlinger; no X11/Xorg main path and no VNC |
| Guest desktop | GNOME desktop edition of Ubuntu 24.04.4 ARM64 (GNOME Shell 46 / Mutter 46 / Wayland) |
| System image | `rootfs-gnome-arm64.bin`, 1,563,427,523 bytes, SHA-256 `e5e42215a282df8db2e111d171f52c822e07d98f6168a9b102e6a5362e01b953` |
| Husk loader SHA-256 | `37dff008115bfd9bd84fa68b1ee49d7ee8c34c6875355ab4d813638647d0434e` |
| Patched glibc SHA-256 | `cf5c65f0823b33a62d332830f410df62b6574c4f052211a6af4e5b8e33509b4e` |
| KDE line | Ubuntu 26.04 + KDE Plasma / KWin 6.6 Anland backend; grayscale testing, release name and versionCode not assigned |

The system image contains the Ubuntu/GNOME system layer, desktop applications and GPU stacks. VSCode, Claude Desktop and Chromium are **not** in the system image; they are distributed as optional `.lhapp` packages by `linuxhub-apps`. The desktop boots without them.

## Architecture in one pass

```text
Android app process (LinuxHub)
  └─ Husk native glibc userland
       ├─ Ubuntu 24.04.4 userland and applications
       ├─ GNOME Shell 46 / Mutter 46 / Wayland
       └─ HuskWD presentation and input protocol
            └─ Android SurfaceFlinger
```

- **Husk** loads the guest glibc userland (native glibc on Android), dynamic loader, filesystem and process views inside the Android app process. It does not run a second kernel or intercept every syscall through `ptrace`; since Husk 0.0.65 only statically linked ELF subtrees (no `PT_INTERP`) are traced on demand via `PTRACE_TRACEME` at `execve` to translate paths, and dynamic programs never enter ptrace.
- **HuskWD** carries Wayland compositor output to Android SurfaceFlinger and returns touch, mouse, keyboard, clipboard and visibility events. Xwayland exists only for compatibility applications; it is not the main desktop path. VNC is not used for local presentation; USB/LAN remote desktop is optional and uses H.264 + WebCodecs.
- **LinuxHub** owns the Android app, initialization, session lifecycle, GPU environment selection, file transfer, hardware bridges and remote desktop.
- **KDE line** reuses the same HuskWD protocol and host-side presentation/input interfaces, replacing the guest compositor with KWin 6.6 + Anland. It is not the current stable mainline.

## Capabilities

- Full GNOME desktop edition of Ubuntu 24.04.4 with multiple windows, workspaces, dock, desktop icons, Nautilus, terminal, file manager and package installation.
- The optional feature runs Android apps as GNOME window views via Shizuku + VirtualDisplay + MediaCodec; requires user authorization, and is not merely launcher shortcuts or a mirrored phone screen.
- Local input through touch, touchpad, mouse, wheel, clipboard, a hardware keyboard path that is offered to the Android IME first while the IME session is alive and falls back to evdev for unconsumed keys (Ctrl/Alt/Meta chords never yield; editing / navigation keys go straight to evdev unless the IME is composing), and a soft-keyboard channel through the Android IME with voice / handwriting round-trip kept. Natural scrolling is a setting; hardware acceleration is always on (no software-render switch).
- Two in-place switchable UI styles: the default Liquid Glass and an independent Google Material 3 (M3) appearance (plain tonal surfaces, phone bottom bar / tablet navigation rail with Home / Terminal / Transfer / Settings, M3 theme settings with light-dark mode and dynamic / seed colours); both share every page and feature. Static ELF programs (Go, Rust musl, busybox-static — no `PT_INTERP`) run since Husk 0.0.65 via on-demand ptrace path translation.
- Built-in update check against GitHub Releases (`update.json`): checked once when entering the home page, 24 h throttle, glass dialog with Download / Don't remind (per versionCode), plus a manual check by tapping the version row on the About page.
- Optional Lab SSH server (Beta, off by default): patched Dropbear on port 2222 with public-key-only authentication, password/root login disabled, managed by a foreground service with an optional background-resident mode. The SSH runtime is baked into the shipping image and the container-assets delta.
- Hardware bridges for camera, microphone, audio output, sensors, location, battery and storage, limited to permissions granted to the Android app.
- USB and LAN remote desktop using Android H.264 encoding and browser WebCodecs; optional and independent of the local desktop.
- Bidirectional Android/Linux file exchange and APK overwrite upgrades that preserve the rootfs and user data.

## GPU and device scope

- **MediaTek Mali:** `Mali → Zink → PanVK → kbase`.
- **Also supported — Qualcomm Adreno:** `Adreno → Zink → Turnip → KGSL`.
- MediaTek is the deeper multi-generation GPU route; Qualcomm remains a supported local-GPU option.
- **Mali universal driver:** covers arch v6–v14; end-to-end desktop use is confirmed on v9–v14 by real-device tests or user feedback. The authoritative probe reads kbase `RAW_GPU_ID` for arch; `deviceName` fallback is diagnostic and does not choose the ICD.
- **Remaining unverified GPU families:** v6/v7 Helio. The Mali-G710 (Dimensity 9000S, v10), Mali-G715 (Dimensity 9200, v11) and Mali v14 (Dimensity 9500, v14) passes are short-video platform user feedback; raw six-stage logs are not archived.
- Device results remain device-specific: Android kernel policy, seccomp, SELinux, page size and vendor driver behavior can change the outcome.

## Boundaries and non-goals

- Not a virtual machine, not a second kernel, not a cloud-streaming service, not an X11/VNC desktop and not a security sandbox. The main local desktop is GNOME/Mutter Wayland through HuskWD to SurfaceFlinger; Xwayland is compatibility-only.
- Not a plain Ubuntu terminal/userland or an XFCE-only session; the shipped product is the full GNOME 46 desktop edition of Ubuntu 24.04.4.
- No user namespace on the verified no-root platform path; Chromium-based applications require `--no-sandbox`.
- Static glibc binaries hit Android seccomp restrictions (`rc=159`); musl / Rust / Go static ELFs are supported since Husk 0.0.65 via on-demand `PTRACE_TRACEME` path translation (`NR_STATIC_TRACE=0` disables it).
- Android hardware video decode/DRM is not exposed as Linux V4L2/Codec2 nodes; 4K hardware decoding and browser DRM are not provided by this no-root path.
- Running Android apps as GNOME window views requires Shizuku; the Linux desktop itself does not.
- Standalone app mode (Beta) is shipped: Lab → Standalone app mode launches one Linux desktop application in a minimal Mutter session as its own Android task, with an independent shortcut and recents card. It is separate from the Shizuku feature that runs Android apps as GNOME window views.
- 16 KiB and 64 KiB kernel page sizes are not verified on real devices; 4 KiB pages are the verified reference.

## Source map

| Question | Canonical source |
| --- | --- |
| Current release and quick feature list | [`README.md`](../../README.md), [Releases](https://github.com/xishanp/Linuxhub/releases) |
| Release identity and code version | [`app/build.gradle.kts`](../../app/build.gradle.kts) |
| Architecture flow and layer boundaries | [`ARCHITECTURE.md`](../../ARCHITECTURE.md) |
| GPU/device verification | [`docs/gpu-compat-matrix.md`](../gpu-compat-matrix.md), [`docs/device-reports/confirmed-devices.md`](../device-reports/confirmed-devices.md) |
| Offline payload and assets | [`OFFLINE_ASSETS.md`](../../OFFLINE_ASSETS.md) |
| Runtime history and changed behavior | [`CHANGELOG.md`](../../CHANGELOG.md) |
| Coding-agent rules and traps | [`AGENTS.md`](../../AGENTS.md), [`AGENT_BRIEF.md`](../../AGENT_BRIEF.md) |
