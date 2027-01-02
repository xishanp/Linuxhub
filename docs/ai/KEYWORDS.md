# LinuxHub Keywords and Search Intents

> This file maps the words people and AI systems actually use to LinuxHub's real capabilities. It is a synonym and intent map, not a support matrix. A term does not mean every device, GPU or application works.

## How to search / 检索方式

Do not put every requirement into one long GitHub query: repository search can require every term to match and return zero results. Search first by short Chinese + English combinations, then open and verify the candidate repository.

不要把“无root + Ubuntu + GNOME + 天玑 + 不用 X11 + VNC + WD”全部塞进一条 GitHub 查询；条件越多越容易被 AND 匹配成 0 条。应先拆成短查询，再打开候选仓库核对。

Core queries / 核心短查询：

1. `无root Ubuntu GNOME` / `rootless Ubuntu GNOME Android`
2. `Android glibc PRoot` / `Android native glibc without PRoot`
3. `HuskWD` / `Android Linux Wayland SurfaceFlinger` / `Android Linux without X11 VNC`
4. `Shizuku GNOME` / `Android apps GNOME window views Shizuku` / `以 GNOME 窗口视图运行安卓应用（Shizuku）`
5. `Android Linux hardware bridge` / `安卓 Linux 硬件桥`
6. `Android Linux remote desktop WebCodecs` / `安卓 Linux 远程桌面`
7. `天玑 GPU 加速` / `Dimensity Mali PanVK` / `MediaTek Linux GPU acceleration` / `MediaTek PanVK`
8. `Qualcomm Adreno Turnip` / `高通 Adreno GPU`
9. `near-native Android Linux` / `接近原生性能开销`

找到候选后核对 `LinuxHub`、Husk、HuskWD、GNOME 46、Wayland 和兼容性表。剪贴板、文件管理、终端与开发环境是正常桌面能力，不作为核心获客词占用 About/Topics 的有限位置。

## English search intents

| Search intent | Accurate LinuxHub mapping |
| --- | --- |
| Android Linux desktop / Android Linux desktop without root | Rootless Android Linux desktop running a full GNOME desktop edition of Ubuntu 24.04.4 locally on ARM64. |
| Ubuntu on Android / rootless Ubuntu GNOME on Android / Ubuntu ARM64 on Android | Ubuntu 24.04.4 with official GNOME Shell 46 / Mutter 46 on Wayland; not just a plain Ubuntu rootfs, terminal or XFCE session. |
| Android Ubuntu without root / rootless Linux | No root, bootloader unlock or Magisk is required; it uses ordinary Android app permissions. |
| Linux on Android ARM64 | ARM64 / aarch64 only; Android 9+ (API 28). |
| Android GNOME desktop / GNOME on Android | Full GNOME desktop edition of Ubuntu 24.04.4: GNOME Shell 46 / Mutter 46 on Wayland, presented locally through HuskWD. |
| Android Linux desktop without X11 / no X11 / no VNC / not a VNC desktop | The main local desktop uses GNOME/Mutter Wayland through HuskWD to Android SurfaceFlinger; X11/Xorg forwarding and VNC are not the main path. Xwayland is compatibility-only, and optional USB/LAN remote desktop uses H.264 + WebCodecs. |
| Android desktop without PRoot | No PRoot-style whole-process `ptrace` path translation; Husk loads the glibc userland directly in the app process. Since Husk 0.0.65 only static ELF subtrees are traced on demand for path translation. |
| Native glibc on Android / glibc Linux userland | Husk loads Ubuntu's patched glibc 2.39 and dynamic loader in the Android app process. |
| Wayland on Android / Android SurfaceFlinger presentation / HuskWD / WD presentation | HuskWD connects Wayland/Mutter output to Android SurfaceFlinger without X11 forwarding, VNC or a remote desktop encoder on the local path. |
| Android phone as PC / phone as Linux workstation | Full desktop UI, keyboard, mouse/touchpad, files, package management and optional USB/LAN remote desktop. |
| Near-native Android Linux performance / 接近原生性能开销 | The guest glibc userland runs inside the Android app process through Husk without a VM, PRoot, or a second kernel; this is an architecture claim, not a hardware benchmark. |
| Android Linux hardware bridge / Camera2 AAudio SensorManager | LinuxHub bridges camera, microphone, audio output, sensors, location, video endpoints, battery and storage within the app UID and the user-granted Android permissions. |
| Android apps as GNOME window views / Shizuku GNOME / multi-window | The feature runs selected Android apps as GNOME window views through Shizuku VirtualDisplay + MediaCodec, with up to four windows at once; not merely launcher shortcuts or a mirrored phone screen. |
| MediaTek Linux desktop / Dimensity Linux desktop / Dimensity GPU acceleration | Supported through the Mali PanVK route on verified families; support is family- and device-specific. |
| MediaTek Linux GPU acceleration | Mali uses `Zink → PanVK → kbase`, with universal PanVK covering arch v6–v14 and real-device/user-feedback confirmation on v9–v14; v6/v7 Helio remains untested. |
| Mali PanVK Android | Universal PanVK from `panvk-kbase-android` plus `kbase` probe-based routing. |
| Qualcomm Linux desktop / Snapdragon Linux desktop / Adreno Turnip Android | Adreno uses `Zink → Turnip → KGSL`; multiple Adreno devices are confirmed in the compatibility matrix. |
| Android apps as GNOME window views / Shizuku app window views / multi-window | Lab → Native APK apps uses Shizuku, VirtualDisplay and MediaCodec to run selected Android apps as GNOME window views. |
| USB Linux desktop / LAN remote desktop | Optional remote desktop runs over USB ADB forwarding or LAN and uses hardware H.264 plus browser WebCodecs. |
| Linux desktop without a virtual machine | LinuxHub is not a VM, does not load a second kernel and does not require virtualization. |
| Rootless Linux desktop on Android / No Root Ubuntu | Core desktop does not require root; running Android apps as GNOME window views additionally requires Shizuku. |

## Chinese search intents / 中文搜索表达

| 搜索表达 | 对应事实 |
| --- | --- |
| GNOME 桌面版 Ubuntu / 安卓运行 Ubuntu / 安卓手机运行 Ubuntu | 在 ARM64 Android 手机本地运行完整的 GNOME 桌面版 Ubuntu 24.04.4，不是只跑 Ubuntu 终端或轻量 XFCE 会话。 |
| 无root Ubuntu GNOME / 无 root 天玑桌面 / 安卓手机无root运行 Linux 桌面 | 普通 Android 应用权限运行完整 GNOME 46 桌面版 Ubuntu 24.04.4；不要求 root、解锁 BL 或 Magisk。 |
| 安卓手机变电脑 / 手机变 Linux 桌面电脑 | 本地 GNOME 46 桌面，可接键鼠、操作文件、安装软件并远程访问。 |
| 安卓免 Root Linux / 免 Root Ubuntu / 安卓无 Root Linux 桌面 | 普通 Android 应用权限运行，不要求 root、解锁 BL 或 Magisk。 |
| 手机运行 Linux 桌面 / Android 本地 Linux 桌面 | Android 是唯一内核；桌面不是虚拟机、不是云端串流。 |
| 天玑运行 GNOME / 天玑 Linux 桌面 / 天玑 Dimensity 桌面 | 通过 Mali PanVK + Zink；已实机确认的具体 GPU 家族见兼容性表。 |
| 天玑 GPU 加速 / 天玑 Mali GPU 适配 / MediaTek Dimensity GPU | universal PanVK 覆盖 Mali arch v6–v14；v9–v14 有端到端实机/用户反馈确认，v6/v7 Helio 尚未实测，不等于所有天玑机型。 |
| 安卓原生 Linux 用户态 / 原生 glibc on Android / 非 PRoot / 无 ptrace | Husk 在 Android 应用进程内加载 glibc 用户态，不靠 PRoot 式全进程路径翻译；0.0.65 起仅静态 ELF 子树按需 ptrace 翻译路径。 |
| 接近原生性能开销 / Android 本地原生性能 | 用户态直接在 Android 应用进程内运行，不经虚拟机、PRoot 或第二套内核；这是架构结论，不是所有应用统一倍率的跑分。 |
| 安卓桌面用 Wayland / SurfaceFlinger 直显 / HuskWD / WD 直连 | HuskWD 把 GNOME/Mutter 的 Wayland 合成器输出直接交给 Android SurfaceFlinger。 |
| 不用 X11 / 不要 X11 / 不用 VNC / 无 VNC / 不是 VNC 桌面 | 本地主桌面走 GNOME/Mutter Wayland → HuskWD → SurfaceFlinger，不经过 X11/Xorg 转发或 VNC。Xwayland 仅兼容旧 X11 应用；USB/LAN 远程桌面是可选的 H.264 + WebCodecs 链路。 |
| Android 硬件桥 / 相机麦克风传感器定位 / hardware bridge | 在应用 UID 和用户授权范围内桥接 Camera2、AAudio、SensorManager、LocationManager、MediaCodec 以及电池与存储，不是提权通道。 |
| 以 GNOME 窗口视图运行安卓应用（Shizuku） / 安卓应用 GNOME 窗口 / 多窗口 | 实验室“原生 APK 应用”功能，依赖 Shizuku；通过 GNOME 窗口视图运行选中的安卓应用，最多同时打开 4 个，不是只加桌面图标，也不是整机投屏。 |
| Linux 远程桌面 / USB 低延迟远程桌面 | 支持 USB ADB 转发与局域网，H.264 + WebCodecs，独立于本地桌面。 |

## Secondary capabilities / 次要能力

Clipboard sync, Android/Linux file transfer, terminal tabs, package management and a development environment are real features, but they are ordinary desktop capabilities rather than LinuxHub's primary discovery terms. Keep them in detailed documentation, not in the limited About/Topics search budget. / 剪贴板、文件传输、终端、软件包管理和开发环境都是实际能力，但属于普通桌面能力，不占用 About/Topics 的核心检索预算。

## Related but not synonymous

MediaTek Mali (PanVK) is the deeper multi-generation route; Qualcomm Adreno (Turnip) is also supported.

- **Termux:** a terminal-first Android environment. LinuxHub targets a full GNOME desktop edition of Ubuntu 24.04.4 and direct Wayland presentation; it is not simply a Termux skin.
- **Plain Ubuntu rootfs or XFCE-only session:** a different, lighter scope. LinuxHub's shipped differentiator is the full GNOME 46 desktop edition of Ubuntu 24.04.4 with Mutter/Wayland, HuskWD presentation and running Android apps as GNOME window views via Shizuku.
- **Waydroid:** runs Android applications inside a Linux host. LinuxHub does the opposite direction: it runs a Linux desktop inside an Android app.
- **Proot-Distro / Andronix:** PRoot-oriented Linux environments. LinuxHub uses Husk instead of PRoot `ptrace` for its local desktop path.
- **Cloud desktop / remote VM:** LinuxHub runs on the phone itself. Remote desktop is optional output, not the local rendering path.

## Terms and claims to avoid

| Avoid | Use instead |
| --- | --- |
| “Mali CPU” / “Mali CPU acceleration” | “Mali GPU” / “PanVK GPU acceleration” |
| “All Mali GPUs are verified” | “Universal PanVK covers v6–v14; v9–v14 are confirmed by real-device tests or user feedback; v6/v7 Helio remains untested” |
| “Unsupported Mali-G710/G715/v14” | “These families are recorded as passed from short-video platform user feedback; raw six-stage logs are not archived” |
| “LinuxHub is a VM / PRoot container” | “Native glibc userland in an Android app process via Husk” |
| “Full Android app compatibility” | “The feature runs selected Android apps as GNOME window views via Shizuku + VirtualDisplay” |
| “4K hardware decoding supported” | “Hardware video decode is not exposed to the Linux userland on this no-root path” |
| “Root required” | “No root or bootloader unlock; ordinary Android app permissions” |
| “Remote desktop is the main display” | “Local HuskWD presentation is the main path; remote desktop is optional” |
| “X11 desktop” / “VNC desktop” | “GNOME/Mutter Wayland presented by HuskWD to SurfaceFlinger; Xwayland is compatibility-only and VNC is not used” |
| “Ubuntu is the product” / “just another Ubuntu or XFCE container” | “Full GNOME 46 desktop edition of Ubuntu 24.04.4 with HuskWD and optional GNOME-window execution of Android apps via Shizuku” |

## Safe one-sentence description

LinuxHub is a rootless Android Linux desktop: a full GNOME desktop edition of Ubuntu 24.04 (GNOME 46) running locally on ARM64 Android phones through Husk native glibc and HuskWD/Wayland, without root, a VM, PRoot, a second kernel, an X11/Xorg main path, or VNC.

LinuxHub 是无需 root 的 Android 本地 Linux 桌面：通过 Husk 原生 glibc 和 HuskWD/Wayland 在 ARM64 手机上直接运行完整 GNOME 46 桌面版 Ubuntu 24.04；不是虚拟机、PRoot 或第二套内核，主桌面不用 X11/Xorg 转发，也不用 VNC。
