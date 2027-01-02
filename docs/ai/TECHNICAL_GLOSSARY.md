# LinuxHub Technical Glossary

Short, implementation-oriented definitions for terms used in LinuxHub, Husk and HuskWD documentation.

## 中文术语速查

| 中文 / 检索词 | 对应含义 |
| --- | --- |
| **无root / rootless / without root** | 普通 Android 应用权限路线，不需要 root、解锁 BL 或 Magisk；来宾里的 `root` 只是应用 UID 内的身份。 |
| **Husk / 原生 glibc 用户态** | 在 Android 应用进程内加载 Ubuntu 的 glibc 用户态和动态链接器，不做 PRoot 式全进程 `ptrace`，也不启动第二套内核；0.0.65 起仅静态 ELF 子树在 `execve` 时按需 `PTRACE_TRACEME` 翻译路径。 |
| **HuskWD / WD / Wayland 直连显示** | 把 GNOME/Mutter 的 Wayland 输出直接交给 Android SurfaceFlinger，并回传触控、鼠标、键盘、剪贴板和窗口状态。 |
| **GNOME / Mutter / Wayland** | 当前主线桌面为 GNOME Shell 46 + Mutter 46 的 Wayland 会话，不是只跑 Ubuntu 终端或轻量 XFCE。 |
| **X11 / Xorg / Xwayland / VNC** | 主桌面不使用 X11/Xorg 转发或 VNC；Xwayland 仅用于兼容旧 X11 应用，远程桌面是可选的 H.264 + WebCodecs 链路。 |
| **天玑 / MediaTek Dimensity / Mali** | 天玑 Mali GPU 走 `Mali → Zink → PanVK → kbase`；universal PanVK 覆盖 arch v6–v14，v9–v14 已获实机/用户反馈确认，v6/v7 Helio 尚未实测。 |
| **PanVK / kbase / Zink** | MediaTek Mali 的 Vulkan 驱动、内核 GPU 接口和 OpenGL-on-Vulkan 层。 |
| **Turnip / KGSL / Adreno** | 高通 Adreno 的 Vulkan 驱动与内核 GPU 接口；LinuxHub 同时保留这条本地 GPU 路线。 |
| **PRoot / 虚拟机** | 都不是 LinuxHub 的本地桌面路径；Android 是唯一内核，Husk 直接加载 glibc 用户态。 |
| **硬键盘 / 软键盘（输入层）** | 硬键盘会话活着时先让路给 Android 外部输入法（Termux:X11 模型：锚点常驻焦点、IME 先看、上屏文字走 `textInput`、输入法不收的键回落 evdev）；Ctrl/Alt/Meta 组合与 CapsLock 永不让路；回车/退格/Tab/Esc/方向/Home-End/翻页等编辑与导航键在没组字时直接进 evdev，只有组字中才让路给输入法。软键盘走 Android 输入法（含语音/手写），只同步本次组字的增量。 |
| **静态 ELF / 静态程序** | 没有 `PT_INTERP`、不经过 Husk 加载器的静态链接程序（Go、Rust musl、busybox-static 等）。Husk 0.0.65 起 `execve` 命中静态 ELF 时只对这一棵进程子树按需 `PTRACE_TRACEME` 做路径翻译，动态程序零 ptrace；`NR_STATIC_TRACE=0` 可关。静态 glibc 仍受 seccomp 限制。 |
| **Material 3 / M3 / 界面风格** | 第二套独立外观：纯色 tonal surface、`NavigationBar` / `NavigationRail` 四入口（首页 / 终端 / 传输 / 设置）、M3 主题设置（明暗模式 + 动态取色 / 种子色）。在「设置 → 外观 → 界面风格」与默认液态玻璃即时切换，不重启不丢状态。 |
| **SSH 服务 / Dropbear** | 实验室可选 Beta 功能：补丁版 Dropbear 监听 2222，仅公钥认证、禁用密码与 root；默认关闭，由前台服务托管并可选择后台常驻，运行时随整包镜像和 container-assets 分发。 |
| **update.json / 自动检查更新** | GitHub Release 附带的更新清单；app 进主页读取并比较 `versionCode`，有新版本弹玻璃小窗（前往下载 / 不再提醒），关于页点版本号可手动检查。 |

| Term | Meaning in LinuxHub |
| --- | --- |
| **LinuxHub 2.0** | The Android application, initialization orchestration, offline assets, session lifecycle, GPU environment selection, hardware bridges and optional remote desktop. |
| **Husk** | The native runtime that loads the Ubuntu glibc userland, dynamic linker, filesystem view and process identity inside the Android app process. It does not run a second kernel and is not a PRoot `ptrace` replacement; since 0.0.65 only static ELF subtrees are traced on demand via `PTRACE_TRACEME` at `execve` for path translation, and dynamic programs never enter ptrace. |
| **HuskWD** | Wayland direct-presentation bridge. It carries compositor output to Android SurfaceFlinger and returns touch, pointer, keyboard, clipboard and window-visibility events. |
| **Anland** | The upstream protocol/component family used by HuskWD and the patched Mutter/KWin presentation backends. |
| **Mutter** | GNOME's Wayland compositor. LinuxHub ships a patched Mutter 46.2 build with the HuskWD/Anland backend. |
| **GNOME Shell** | The GNOME desktop shell and compositor session on top of Mutter. The current GNOME mainline uses GNOME Shell 46. |
| **Wayland** | The display-server protocol used by GNOME and Linux applications. It is the main local desktop path; Xwayland is compatibility-only. |
| **SurfaceFlinger** | Android's system compositor. HuskWD submits the desktop output to it on the Android side. |
| **AHardwareBuffer / AHB** | Android's shared hardware-buffer object. The new-generation Mali presentation path uses a host AHB ring for local SurfaceView output. |
| **PRoot / ptrace** | A userspace path-translation technique based on `ptrace`. LinuxHub does not use PRoot-style whole-process ptrace as its main desktop route; since Husk 0.0.65 only static ELF subtrees are traced on demand (`NR_STATIC_TRACE=0` disables that layer). |
| **glibc** | The GNU C Library used by Ubuntu. LinuxHub runs a patched glibc 2.39 asset inside the Husk userland. |
| **Static glibc binary** | A fully statically linked glibc program with no dynamic loader. On Android seccomp this can fail with `rc=159`; use musl / Rust / Go static binaries instead — since Husk 0.0.65 those `PT_INTERP`-less static ELFs get path translation from the on-demand ptrace layer. |
| **Vulkan** | Low-level GPU API. A Vulkan device can enumerate without proving that EGL, Zink, Mutter and presentation all work; check all compatibility stages. |
| **Mesa** | The open-source graphics stack providing Vulkan/OpenGL drivers and supporting libraries. |
| **PanVK** | Mesa's Panfrost-derived Vulkan driver for Mali GPUs. LinuxHub ships both a legacy 1.2.0 ICD for v9 and the universal `panvk-kbase-android` package covering v6–v14. |
| **Turnip** | Mesa's Vulkan driver for Qualcomm Adreno. LinuxHub's Adreno route is `Adreno → Zink → Turnip → KGSL`. |
| **Zink** | Mesa's OpenGL-on-Vulkan translation layer. LinuxHub uses it on both Adreno and Mali so OpenGL applications can use the Vulkan driver. |
| **kbase / KGSL** | MediaTek Mali (`kbase`) and Qualcomm Adreno (`KGSL`) kernel GPU interfaces used by the Vulkan drivers. |
| **VirtualDisplay** | Android API used by the Shizuku-based feature that runs Android apps as GNOME window views to create a per-app virtual display. |
| **MediaCodec** | Android hardware media codec used for the optional Android app GNOME window-view stream and remote desktop video. |
| **Shizuku** | Optional Android service used by Lab → Native APK apps to create virtual displays for running Android apps as GNOME window views. It is not required for the Linux desktop itself. |
| **`.lhapp`** | Optional application package format distributed through `linuxhub-apps`; used for Electron-family and other applications that are not baked into the system image. |
| **SSH server / Dropbear** | Optional off-by-default Lab Beta service: patched Dropbear on port 2222, public-key-only authentication, password/root login disabled, with an optional foreground-service background-resident mode; runtime files ship in the image, delta and APK asset. |
| **Myth-Athena** | Current GNOME desktop release name (`versionCode 213`) for LinuxHub 2.0. |
| **VersionCode / versionName** | Android's monotonically increasing internal upgrade number and the public release name. The current pair is `213` / `Myth-Athena`. |
| **KDE line** | Ubuntu 26.04 + KDE Plasma / KWin 6.6 Anland output backend sharing HuskWD. It is in grayscale testing and is not the stable shipping desktop. |
| **Universal PanVK** | The new-generation `panvk-kbase-android` Mali Vulkan driver asset covering Mali arch v6–v14; used by default, with legacy FristOneRR only for authoritative `arch <= 9`. v9–v14 are confirmed by real-device tests or user feedback; v6/v7 Helio remains untested. |
| **Authoritative probe** | The LinuxHub kbase probe that reads `RAW_GPU_ID` and reports arch with `authority=authoritative_arch`. Device-name fallback is diagnostic only. |
| **No-root platform ceiling** | Limits shared by ordinary Android apps: missing user namespaces, seccomp/SELinux restrictions and no Linux-userland access to Android hardware video decode nodes. |
| **Static ELF** | A statically linked ELF without `PT_INTERP` (Go, Rust musl, busybox-static). Since Husk 0.0.65, `execve` on a static ELF traces only that subtree on demand with `PTRACE_TRACEME` to translate paths; dynamic programs never enter ptrace; `NR_STATIC_TRACE=0` disables the layer. Static glibc still fails under Android seccomp. |
| **Material 3 / M3** | Second in-place UI style: plain tonal surfaces, `NavigationBar` / `NavigationRail` with four destinations (Home / Terminal / Transfer / Settings), M3 theme settings (light-dark mode plus dynamic colour / seed colours), switched from Settings → Appearance → UI style without restarting. |
