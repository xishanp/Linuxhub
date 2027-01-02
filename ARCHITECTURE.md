# Architecture / 技术架构

[简体中文](#简体中文) · [English](#english)

## 简体中文

### 总览

LinuxHub 2.0 不再使用 PRoot 运行 Linux。Android 应用进程直接载入 Husk 运行时，Husk 把 Ubuntu 24.04 的 glibc 用户态、动态链接器、文件系统和进程视图接到 Android 内核上。桌面会话使用 GNOME Shell 46 / Mutter 46 和 Wayland，画面通过 HuskWD 直接进入 Android SurfaceFlinger。

```mermaid
flowchart TB
    UI[Android 控制台 / Jetpack Compose]
    Session[初始化 / 会话 / 生命周期管理]
    Husk[Husk 原生 glibc 用户态]
    Ubuntu[Ubuntu 24.04 ARM64]
    GNOME[GNOME Shell 46 / Mutter 46]
    Apps[Linux 桌面应用]
    WD[HuskWD / Wayland 直连]
    SF[Android SurfaceFlinger]
    HW[GPU / 输入 / 音频 / 相机 / 传感器 / 定位]

    UI --> Session
    Session --> Husk
    Husk --> Ubuntu
    Ubuntu --> GNOME
    Ubuntu --> Apps
    GNOME --> WD
    Apps --> WD
    WD --> SF
    SF --> HW
```

### 设计约束

1. **单内核**：Android 是设备上唯一的 Linux 内核，不创建虚拟机，不加载第二套内核。
2. **单用户态**：Ubuntu 的 glibc、动态库和应用直接运行，不使用 PRoot 的全进程 `ptrace` 路径翻译；Husk 0.0.65 起仅静态 ELF（无 `PT_INTERP`）子树在 `execve` 时按需 `PTRACE_TRACEME` 做路径翻译，动态程序零 ptrace。
3. **普通应用权限**：不要求 root、解锁 Bootloader、Magisk 或系统分区写入。
4. **原生呈现**：本地桌面通过 Wayland / HuskWD 直接进入 Android SurfaceFlinger，不经过 X11 转发或远程编码。
5. **权限即边界**：相机、麦克风、定位、传感器等能力只使用 Android 已授予该应用的权限。

### 启动链

```text
LinuxHub APK
   │
   ├─ 初始化检查：rootfs、权限、空间、资源指纹
   ├─ 展开 Ubuntu rootfs 与离线资产
   ├─ 写入用户、locale、时区、XDG 目录
   ├─ 启动 D-Bus / PipeWire / WirePlumber
   └─ Husk loader 启动 GNOME 会话
          │
          ├─ GNOME Shell / Mutter
          ├─ Wayland 客户端
          ├─ HuskWD 呈现
          └─ Android SurfaceFlinger
```

Husk loader 负责建立根目录视图、加载 guest 动态链接器、映射宿主路径并拉起会话进程。上层会话管理器负责初始化任务、资源校验、桌面启动、前台服务和失败恢复。

### 文件系统与加载器

- Ubuntu 24.04 ARM64 rootfs 位于应用私有目录。
- Husk loader 把 guest 根目录、动态库搜索路径和宿主共享目录映射到正确位置。
- guest 读取自己的 `/etc/ld.so.cache`，避免误用 Android 宿主的库缓存。
- `/storage/emulated/0` 与 `/sdcard` 以受控路径进入用户空间。
- 合成 `/proc/version`、`/proc/sys/kernel/osrelease` 等文件视图，并让 `stat()` / `statx()` 与读取内容保持一致。
- 初始化与升级按内容指纹校验关键文件、动态库、桌面入口和 GPU 资产。

### 进程与身份

- Linux 进程与 Android 应用共享同一个真实 UID。
- Husk 提供 guest 内部需要的用户、组和进程身份视图。
- `su` 只允许从普通桌面用户切换到 guest root；guest root 仍然是 Android 应用 UID，不是系统 root。
- `sudo` 不依赖 setuid 提权；LinuxHub 通过 guest 身份与会话策略提供管理入口。
- 动态程序不使用 `ptrace` 伪造系统调用结果（0.0.65 起仅静态 ELF 子树按需 ptrace 翻译路径），也不把 Android 权限提升为系统权限。

### Wayland 与 HuskWD

本地桌面不使用 X11 转发。GNOME Shell、Mutter 和 Linux 应用使用 Wayland；HuskWD 负责 Wayland 协议、窗口生命周期、缓冲导入、输入、剪贴板和呈现。

```text
Wayland client
      │
    Mutter
      │
  HuskWD protocol
      │
  WD daemon / host
      │
Android BufferQueue
      │
SurfaceFlinger
```

HuskWD 把客户端的画面缓冲交给 Android 合成器，并把 Android 的触摸、鼠标、键盘、剪贴板和窗口可见性送回桌面会话。Xwayland 只用于仍依赖 X11 的兼容应用，不是桌面主链路。

### GPU 路线

| 平台 | 驱动链 | 说明 |
| --- | --- | --- |
| 天玑 Mali | `Mali → Zink → PanVK → kbase` | Vulkan 通过 PanVK，OpenGL 通过 Zink |
| 高通 Adreno | `Adreno → Zink → Turnip → KGSL` | Vulkan 通过 Turnip，OpenGL 通过 Zink |

两条路线共用同一套 Wayland、Mutter、HuskWD 和桌面启动逻辑，只在 GPU 驱动、Vulkan ICD 与设备节点层分流。这样上层应用不需要为不同 SoC 维护两套桌面。

### 输入与剪贴板

- 触摸：单指移动指针，点击、长按、拖拽映射为桌面鼠标操作。
- 触控板：支持指针移动、点击、双指滚动和手势。
- 鼠标：外接鼠标、滚轮、按钮和指针捕获。
- 键盘：硬件键盘、软键盘、组合键和文本输入。
- 剪贴板：Android 与 Wayland 桌面双向同步。
- 窗口：移动、缩放、叠放、工作区切换和返回手势由桌面会话统一处理。

### 硬件桥

| 能力 | Android 来源 | Linux 出口 |
| --- | --- | --- |
| 相机 | Camera2 NDK | V4L2 / 相机会话端点 |
| 麦克风 | AAudio capture | PulseAudio / PipeWire |
| 音频输出 | AAudio output | PulseAudio / PipeWire |
| 传感器 | Android SensorManager | IIO 视图 |
| 定位 | Android LocationManager | gpsd / 定位端点 |
| 视频解码 | MediaCodec | 视频解码端点 |
| 视频编码 | MediaCodec | 视频编码端点 |
| 电池与存储 | Android 系统服务 | 桌面状态与文件视图 |

所有硬件桥运行在 LinuxHub 的应用 UID 下，只使用用户已经授予的权限。它们不绕过 Android 权限模型，也不是恶意代码沙箱。

### 会话服务

会话服务由 Husk 的 `husk-init` 提供会话级监督能力：它是通过 `PR_SET_CHILD_SUBREAPER` 建立的会话子树的唯一回收点，支持服务依赖排序、就绪/健康检查、重启策略与退避、日志轮转、进程组清理、单实例锁和状态快照。它不是 Android PID 1，也不管理 Android 系统服务；LinuxHub 0.0.65 的运行时会安装并校验 `husk-init`、`husk-session-init.sh` 与 `services.conf.example`。

桌面会话的正式服务包括：

- D-Bus session bus 与 system bus 视图。
- PipeWire 与 WirePlumber 媒体会话。
- GNOME Shell、Mutter、GDM 兼容层和桌面设置。
- HuskWD 呈现守护进程与输入事件通道。
- 前台服务、首帧检测、桌面保活和失败日志采集。

会话服务失败时，控制台保留可读日志和重启入口；不会把“进程存在”当成“桌面可用”。

### 网络、存储与安装

- Android 网络接口通过 Husk 网络桥进入 Linux 用户态。
- CA 证书与 HTTPS 信任链随包提供，APT 可直接访问 Ubuntu `noble` 源。
- 支持 `.deb` 安装器、APT 包管理、应用菜单刷新和 MIME 关联。
- 离线资产是一个约 1.62 GB 整包镜像（内部 gzip；初始化需要约 6 GB 可用空间）：系统层、GNOME 桌面、37 个桌面应用与高通 / 天玑两套 GPU 驱动都在里面，首次初始化只解压；Electron 系应用不随镜像内置。
- APK 覆盖升级保留 rootfs、用户目录和配置：`container-assets.manifest` + `container-assets.tar` 按清单哈希只应用新增 / 更新 / 删除项，不重解整包镜像，也不要求重新初始化；同时补齐新增或更新的 vendor 应用。
- 初始化、升级和资产缺失时按内容指纹执行校验与自修复。

### 语言与区域设置

- 应用语言由 `L10n` 保存在默认 SharedPreferences，`Setting` 页可选跟随系统 / English / Русский / 中文；Activity 通过 `L10n.wrap` 应用语言，`values` 为英文默认资源，`values-zh-rCN`、`values-ru` 提供中文与俄文翻译。
- 客人桌面语言由 `GuestLocale` 描述（`en_US.UTF-8`、`ru_RU.UTF-8`、`zh_CN.UTF-8`）：会话脚本导出 `LANG` / `LC_ALL` / `LANGUAGE`，XDG 用户目录保持 ASCII 路径，书签与 `.desktop` 的 `Name[ru_RU]` / `Name[ru]` 使用所选语言；缺少的 locale 档案由 `localedef` 按需生成。
- 桌面内 `linuxhub-language` 启动器将选择写入 `/home/<user>/.config/linuxhub/locale`，`LinuxContainerManager` 在下次启动桌面时读取并覆盖应用侧选择；俄语语言包与拼写词典通过容器增量交付，不要求重解 rootfs 镜像。

### 可选远程桌面

远程桌面与本地桌面解耦：

- USB：ADB 端口转发到本机服务。
- 局域网：手机发布本地地址，同一网络内访问。
- 配对：六位一次性配对码。
- 视频：Android 硬件 H.264 编码，电脑浏览器 WebCodecs 解码。
- 输入：键盘、鼠标、触摸、滚轮和剪贴板。
- 流控：按延迟和队列积压调整码率、请求关键帧、丢弃过期帧。
- 本地桌面不依赖远程服务；关闭远程后原生会话继续运行。

### 安全边界

- Linux 用户态与 Android 共享同一个内核，只应运行可信软件。
- Husk 不是恶意代码隔离方案，也不是系统 root 提权工具。
- 远程桌面只在用户主动开启后运行，并使用配对码。
- 自签名 HTTPS 不能替代可信证书；不要在不可信网络公开远程端口。
- 不要公开配对码、日志中的本地地址、用户名或设备路径。

## English

### Overview

LinuxHub 2.0 no longer runs Linux through PRoot. The Android application process loads the Husk runtime, which connects the Ubuntu 24.04 glibc userland, dynamic loader, filesystem and process views directly to the Android kernel. The desktop session uses GNOME Shell 46 / Mutter 46 with Wayland, and HuskWD presents frames directly to Android SurfaceFlinger.

```mermaid
flowchart TB
    UI[Android control center / Jetpack Compose]
    Session[Initialization / session / lifecycle]
    Husk[Husk native glibc userland]
    Ubuntu[Ubuntu 24.04 ARM64]
    GNOME[GNOME Shell 46 / Mutter 46]
    Apps[Linux desktop applications]
    WD[HuskWD / direct Wayland presentation]
    SF[Android SurfaceFlinger]
    HW[GPU / input / audio / camera / sensors / location]

    UI --> Session
    Session --> Husk
    Husk --> Ubuntu
    Ubuntu --> GNOME
    Ubuntu --> Apps
    GNOME --> WD
    Apps --> WD
    WD --> SF
    SF --> HW
```

### Design constraints

1. **One kernel**: Android remains the only Linux kernel; no virtual machine and no second kernel image.
2. **One userland**: Ubuntu glibc, shared libraries and applications run directly without PRoot-style whole-process `ptrace` path translation; since Husk 0.0.65 only static ELF subtrees (no `PT_INTERP`) are traced on demand via `PTRACE_TRACEME` at `execve`, while dynamic programs never enter ptrace.
3. **Ordinary app permissions**: no root, bootloader unlock, Magisk or system-partition writes.
4. **Native presentation**: the local desktop reaches Android SurfaceFlinger through Wayland / HuskWD, not X11 forwarding or remote encoding.
5. **Permissions are the boundary**: camera, microphone, location and sensors use only permissions granted to the Android application.

### Boot chain

```text
LinuxHub APK
   │
   ├─ check rootfs, permissions, free space and asset fingerprints
   ├─ unpack Ubuntu rootfs and offline assets
   ├─ configure user, locale, timezone and XDG directories
   ├─ start D-Bus / PipeWire / WirePlumber
   └─ start the GNOME session through the Husk loader
          │
          ├─ GNOME Shell / Mutter
          ├─ Wayland clients
          ├─ HuskWD presentation
          └─ Android SurfaceFlinger
```

The Husk loader establishes the root view, starts the guest dynamic loader, maps host paths and launches session processes. The Android session manager owns initialization tasks, asset checks, desktop startup, foreground service and failure recovery.

### Filesystem and loader

- The Ubuntu 24.04 ARM64 rootfs lives in the application's private directory.
- The Husk loader maps the guest root, dynamic-library search paths and host shared directories.
- The guest reads its own `/etc/ld.so.cache` instead of the Android host cache.
- `/storage/emulated/0` and `/sdcard` enter the userland through controlled paths.
- Synthetic views such as `/proc/version` and `/proc/sys/kernel/osrelease` keep `stat()` / `statx()` consistent with file reads.
- Initialization and upgrades verify critical files, shared libraries, desktop entries and GPU assets by content fingerprint.

### Processes and identity

- Linux processes share the Android application's real UID.
- Husk provides the user, group and process identity views required inside the guest.
- `su` only allows a normal desktop user to switch to guest root; guest root is still the Android application UID, not system root.
- `sudo` does not rely on setuid privilege escalation; LinuxHub provides the administrative entry through guest identity and session policy.
- No `ptrace` syscall faking for dynamic programs (since 0.0.65 only static ELF subtrees are traced on demand for path translation) and no promotion of Android permissions into system privileges.

### Wayland and HuskWD

The local desktop does not use X11 forwarding. GNOME Shell, Mutter and Linux applications use Wayland; HuskWD handles protocol, window lifecycle, buffer import, input, clipboard and presentation.

```text
Wayland client
      │
    Mutter
      │
  HuskWD protocol
      │
  WD daemon / host
      │
Android BufferQueue
      │
SurfaceFlinger
```

HuskWD hands client buffers to the Android compositor and sends touch, mouse, keyboard, clipboard and window visibility back to the desktop session. Xwayland exists only for compatibility applications that still need X11; it is not the main desktop path.

### GPU paths

| Platform | Driver path | Notes |
| --- | --- | --- |
| MediaTek Mali | `Mali → Zink → PanVK → kbase` | Vulkan through PanVK, OpenGL through Zink |
| Qualcomm Adreno | `Adreno → Zink → Turnip → KGSL` | Vulkan through Turnip, OpenGL through Zink |

Both paths share Wayland, Mutter, HuskWD and desktop launch logic. Only GPU drivers, Vulkan ICDs and device nodes differ.

### Input and clipboard

- Touch: one finger moves the pointer; tap, long press and drag map to desktop mouse actions.
- Touchpad: pointer movement, clicking, two-finger scrolling and gestures.
- Mouse: external mouse, wheel, buttons and pointer capture.
- Keyboard: hardware keyboard, on-screen keyboard, modifiers and text input.
- Clipboard: bidirectional synchronization between Android and the Wayland desktop.
- Windows: move, resize, stack, switch workspaces and use back gestures.

### Hardware bridges

| Capability | Android source | Linux endpoint |
| --- | --- | --- |
| Camera | Camera2 NDK | V4L2 / camera endpoint |
| Microphone | AAudio capture | PulseAudio / PipeWire |
| Audio output | AAudio output | PulseAudio / PipeWire |
| Sensors | Android SensorManager | IIO views |
| Location | Android LocationManager | gpsd / location endpoint |
| Video decode | MediaCodec | Video decode endpoint |
| Video encode | MediaCodec | Video encode endpoint |
| Battery and storage | Android system services | Desktop status and file views |

All hardware bridges run under LinuxHub's application UID and use only granted permissions. They do not bypass Android's permission model and are not a malware sandbox.

### Session services

Husk `husk-init` provides session-level supervision: it is the sole reaper for the session subtree created through `PR_SET_CHILD_SUBREAPER`, and supports dependency ordering, readiness/health checks, restart policies and backoff, log rotation, process-group cleanup, a singleton lock and status snapshots. It is not Android PID 1 and does not manage Android system services; LinuxHub 0.0.65 runtime assets install and verify `husk-init`, `husk-session-init.sh` and `services.conf.example`.

The desktop session includes:

- D-Bus session and system bus views.
- PipeWire and WirePlumber media session.
- GNOME Shell, Mutter, GDM compatibility and desktop settings.
- HuskWD presentation daemon and input event channels.
- Foreground service, first-frame detection, desktop keepalive and failure logs.

When a session service fails, the control center keeps readable logs and a restart path. A running process is not treated as a working desktop.

### Network, storage and packages

- Android network interfaces enter the Linux userland through the Husk network bridge.
- CA certificates and HTTPS trust ship with the APK; APT can reach the Ubuntu `noble` repository.
- `.deb` installer, APT, application-menu refresh and MIME associations are integrated.
- Offline assets are a single ~1.62 GB image (gzip inside; initialization requires about 6 GB free): system layer, GNOME desktop, 37 desktop applications and both GPU driver stacks. First initialisation only unpacks the image; Electron-family apps are not bundled.
- APK overwrites preserve the rootfs, home directory and configuration: `container-assets.manifest` + `container-assets.tar` apply only added / updated / removed entries by manifest hash, without re-unpacking the whole image or re-initialising; new or updated vendor applications are also repaired.
- Initialization, upgrades and missing-asset recovery use content fingerprints for validation and self-repair.

### Locale

- The app language is stored in the default SharedPreferences by `L10n` and selectable as System default / English / Русский / 中文 in Settings. Activities apply it through `L10n.wrap`; `values` is the English default, with `values-zh-rCN` and `values-ru` for Chinese and Russian.
- `GuestLocale` describes the supported guest locales (`en_US.UTF-8`, `ru_RU.UTF-8`, `zh_CN.UTF-8`): the session script exports `LANG` / `LC_ALL` / `LANGUAGE`; XDG user directories keep ASCII paths while bookmarks and `.desktop` `Name[ru_RU]` / `Name[ru]` labels follow the selected locale. Missing locale archives are generated on demand by `localedef`.
- Inside the desktop the `linuxhub-language` launcher writes the choice to `/home/<user>/.config/linuxhub/locale`, which `LinuxContainerManager` reads on the next desktop start and uses to override the app-side choice. Russian language packs and the spelling dictionary ship in the container delta, so the rootfs image does not need re-unpacking.

### Optional remote desktop

Remote desktop is decoupled from the local desktop:

- USB: ADB port forwarding to the on-device service.
- LAN: the phone publishes a local address for the same network.
- Pairing: six-digit one-time code.
- Video: Android hardware H.264 encoding, browser WebCodecs decoding.
- Input: keyboard, mouse, touch, wheel and clipboard.
- Flow control: adaptive bitrate, keyframe requests and stale-frame dropping.
- The local desktop does not depend on remote service; closing remote leaves the native session running.

### Security boundary

- The Linux userland and Android share one kernel; only trusted software should be run.
- Husk is not a malware sandbox and is not a system-root escalation tool.
- Remote desktop runs only when explicitly enabled and requires a pairing code.
- A self-signed HTTPS certificate is not a trusted certificate; do not expose the remote port on an untrusted network.
- Do not publish pairing codes, local addresses from logs, usernames or device paths.
