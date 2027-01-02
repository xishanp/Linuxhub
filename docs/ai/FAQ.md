# LinuxHub FAQ

> Answers in this file summarize the current Myth-Athena / versionCode 213 mainline. For source-of-truth evidence, follow the links at the end of each answer.

## 中文常见问题

### LinuxHub 是什么？

LinuxHub 2.0 是无需 root 的 Android 本地 Linux 桌面。它在 ARM64 Android 手机的应用进程内通过 **Husk** 运行完整的 GNOME 桌面版 Ubuntu 24.04.4，再由 **HuskWD（WD）** 把 GNOME/Mutter 的 Wayland 桌面直连 Android SurfaceFlinger。不是只跑 Ubuntu 终端，也不是虚拟机、PRoot 或第二套内核。

### 需要 root、解锁 BL 或 Magisk 吗？

不需要（无root / 无 root / rootless）。核心桌面使用普通 Android 应用权限运行；Linux 来宾里的 `root` 只是应用 UID 内的来宾身份，不是 Android 系统 root。可选的“以 GNOME 窗口视图运行安卓应用（Shizuku）”功能需要额外授权 Shizuku，但 Linux 桌面本身不需要 Shizuku。

### 主桌面是 X11 还是 VNC？

都不是。主桌面是 GNOME Shell 46 / Mutter 46 的 **Wayland** 会话，经 HuskWD 直接进入 Android SurfaceFlinger，不经过 X11/Xorg 转发、VNC 或远程编码。Xwayland 只用于兼容仍依赖 X11 的应用；USB / 局域网远程桌面是可选功能，使用 H.264 + WebCodecs，不是本地桌面主链路。

### 天玑 GPU 能硬件加速吗？

可以按 GPU 家族支持。天玑 / MediaTek Dimensity Mali 使用 `Mali → Zink → PanVK → kbase`；内置 universal PanVK 覆盖 Mali arch v6–v14，当前有端到端确认的是 G77（v9）、G610/G710（v10）、G615/G715（v11）、G720 MC12（v12）、G925 MC12（v13）与 Mali v14（v14）；其中天玑 9000S（G710）、9200（G715）与 9500（Mali v14）来自短视频平台用户反馈已跑通，原始六台阶日志未归档。v6/v7 Helio 尚未实测，不能写成“不支持”或“所有 Mali 机型全部通过”。高通 Adreno 另走 Turnip + Zink 路线。

### 怎么以 GNOME 窗口视图运行安卓应用（Shizuku）？

“实验室 → 原生 APK 应用”先由用户授权 Shizuku，再逐项选择安卓应用；该功能通过 VirtualDisplay + MediaCodec，以 GNOME 窗口视图运行选中的安卓应用，不是只加桌面图标，也不是把手机整屏投进来。该功能不要求厂商小窗白名单，也不影响 Linux 桌面本身。

### Android 硬件桥是什么？

LinuxHub 在自身应用 UID 和用户已授予的权限内，把相机（Camera2）、麦克风与音频（AAudio）、传感器（SensorManager）、定位（LocationManager）、MediaCodec 视频端点以及电池和存储状态接到 Linux 桌面。它是普通权限内的桥接层，不是提权通道。

### USB / 局域网远程桌面是什么？

这是本地桌面之外的可选访问方式：电脑浏览器通过 USB 端口转发或同一局域网连接手机，画面由 Android 硬件编码 H.264、浏览器用 WebCodecs 解码，不需要安装客户端。它不等同于本地显示链路；本地桌面仍由 HuskWD 直接呈现，不使用 VNC 或 X11/Xorg 转发。

### LinuxHub 怎么检查更新？

进入主页时会自动检查一次 GitHub Releases（读取 Release 里的 `update.json` 比较 `versionCode`，24 小时内不重复查，断网静默）。有新版本会在主页弹一个液态玻璃小窗，两个按钮：「前往下载」打开 APK 直链，「不再提醒」只屏蔽当前这个 `versionCode`。关于页点「版本」那一行也能手动检查更新。

### 硬键盘和软键盘是怎么处理的？

硬键盘走 **Android 外部输入法**（照 Termux:X11 的「输入法优先、不收回落」）：桌面窗口有焦点时 `WdIme` 的 1×1 锚点常驻焦点（不弹软键盘），Android 输入法会话保持存活；外接 / 蓝牙硬键盘的打字键先在 `WdKeyRouter.shouldIntercept` 让路给系统输入法（Gboard / 搜狗 / 讯飞…）组字上屏，文字经 `WdIme` 的 InputConnection → `WdBridge.textInput` 进 guest（软键盘中文用的同一条文本通道）。输入法不收的键（Esc、方向、功能键…）落回无障碍拦截的 evdev 直通通道，与 Anland 原样一致。Ctrl / Alt / Meta 命令组合、Ctrl/Alt/Meta 键本身、CapsLock 永不让路，直接 evdev（Ctrl+C 不会变成字符；Shift 组合仍交给输入法完成大写/上档）；BACK / HOME / APP_SWITCH / 音量 / 媒体键留给 Android。编辑 / 导航键（回车、退格、Tab、Esc、方向、Home / End、PageUp / Down）在输入法没在组字时不再让路给输入法，直接走 evdev 进 guest（修掉「蓝牙键盘回车不起作用、要切一下安卓再回来」）；只有输入法正在组字时才让路给输入法确认候选。Android 软键盘走输入法通道，保留语音 / 手写回读，只对本次组字做增量同步（所以不会出现输入 `【】(){}` 之后文本重复）。

### 静态链接的程序（Go / Rust musl / busybox-static）能跑吗？

能（非 glibc 的）。这些没有 `PT_INTERP` 的静态 ELF 不经过 Husk 加载器，Husk 0.0.65 起在 `execve` 命中静态 ELF 时只对这个进程子树用 `PTRACE_TRACEME` 按需做系统调用级路径翻译，动态程序（桌面、浏览器、日常应用）完全不进 ptrace、零额外开销；环境变量 `NR_STATIC_TRACE=0` 可关掉这一层。静态 glibc 程序仍受 Android seccomp 限制不可用（`rc=159`）。

### 能换界面风格吗？

能。默认是液态玻璃；「设置 → 外观 → 界面风格」可即时切换成独立的 Google Material 3（M3）外观，不重启、不丢页面状态。两套共用全部页面与功能：M3 下为纯色 tonal surface（不铺壁纸），手机底栏 / 平板左侧导航栏统一为「首页 / 终端 / 传输 / 设置」四入口，外观页在 M3 下提供主题设置（明暗模式 + 动态取色 / 种子色），头像设置保持不变。

### 能开 SSH 服务吗？

能，这是默认关闭的实验室 Beta 功能。在「设置 → 实验室 → SSH 服务」开启后，由前台服务运行补丁版 Dropbear，固定端口 2222，只允许公钥认证并禁用密码与 root 登录；把电脑公钥写入当前容器用户的 `~/.ssh/authorized_keys` 即可连接。终端也可直接运行 `linuxhub-sshd start | stop | status | fingerprint`。关闭「后台常驻」时从最近任务划掉 LinuxHub 会停止服务；开启后也仍受 Android 省电策略约束。

## English FAQ

## What is LinuxHub?

LinuxHub 2.0 is a rootless Android Linux desktop that runs a full GNOME desktop edition of Ubuntu 24.04.4 locally on an ARM64 phone. Native glibc on Android runs inside the Android app process through **Husk**, and the Wayland desktop is presented to Android through **HuskWD**. It is designed for Android 9+ and requires no root, bootloader unlock, Magisk, virtual machine or PRoot.

## Is LinuxHub just Ubuntu or an XFCE session?

No. LinuxHub ships a full GNOME desktop edition of Ubuntu 24.04.4 with GNOME Shell 46, Mutter 46 and Wayland. A plain Ubuntu rootfs/terminal or a lightweight XFCE session is a different scope and does not include LinuxHub's GNOME/Mutter Wayland desktop, HuskWD presentation or the feature that runs Android apps as GNOME window views via Shizuku.

## Is LinuxHub a virtual machine or a cloud desktop?

No. Android is the only kernel; LinuxHub does not boot a second kernel or run a VM. The local desktop is rendered on the phone through HuskWD directly into Android SurfaceFlinger. USB/LAN remote desktop is an optional way to view or control that same local desktop from another device, not the main display path.

See [`ARCHITECTURE.md`](../../ARCHITECTURE.md).

## Does LinuxHub need root or an unlocked bootloader?

No. LinuxHub runs with ordinary Android app permissions. It does not require root, Magisk or an unlocked bootloader. Inside the Linux guest, `root` is a guest identity inside the Android application's UID; it is not Android system root.

## Does LinuxHub use PRoot?

No. PRoot uses `ptrace` to intercept paths and syscalls for every process. Husk instead loads the guest glibc userland inside the app process and supplies the required path and identity views; the desktop and all dynamic programs run without `ptrace` (since Husk 0.0.65, only statically linked ELF subtrees are traced via `PTRACE_TRACEME` at `execve` to translate their paths, and `NR_STATIC_TRACE=0` disables even that). The local desktop does not use X11/Xorg forwarding, VNC or remote encoding as its main presentation path. Xwayland is compatibility-only; USB/LAN remote desktop is optional and uses H.264 + WebCodecs.

## Is LinuxHub compatible with Termux? How is it different?

They are different products with different goals. Termux is a terminal-first Android environment. LinuxHub targets a full GNOME desktop edition of Ubuntu 24.04, local Wayland presentation through HuskWD, desktop applications, and running Android apps as GNOME window views via Shizuku in GNOME.

## How is LinuxHub different from Waydroid?

Waydroid runs Android applications inside a Linux host. LinuxHub runs a Linux desktop inside an Android app: the direction is reversed.

## Which Android versions and CPUs are supported?

- Android 9+ (API 28).
- ARM64 / aarch64 only; the Husk loader does not support another ABI.
- The documented kernel reference is Android 13 / kernel 4.19 / 4 KiB pages. 16 KiB and 64 KiB page sizes are not verified on real devices.
- Vendor seccomp/SELinux policy and executable permissions on the app-private directory must allow the runtime to start.

See [Platform boundaries](../../README_EN.md#platform-boundaries-and-compatibility).

## Does LinuxHub support MediaTek Dimensity and Mali GPUs?

Yes, with family-specific evidence. The bundled universal PanVK driver covers Mali arch **v6–v14**; end-to-end desktop use is confirmed by real-device tests or user feedback for:

- Mali-G77 MC9 (v9)
- Mali-G610 (v10; Dimensity 8200) and Mali-G710 (v10; Dimensity 9000S)
- Mali-G615 (v11; Dimensity 8300 family) and Mali-G715 (v11; Dimensity 9200)
- Mali-G720 MC12 (v12; Dimensity 9300 / 9300+ / 9400E)
- Mali-G925 MC12 (v13; Dimensity 9400 / 9500S)
- Mali v14 (v14; Dimensity 9500)

The G710 (Dimensity 9000S), G715 (Dimensity 9200) and Mali v14 (Dimensity 9500) confirmations come from short-video platform user feedback; raw six-stage logs are not archived. v6/v7 Helio remains untested. Do not generalize from a GPU family to every phone model.

See [`COMPATIBILITY.md`](COMPATIBILITY.md) and the [GPU compatibility matrix](../gpu-compat-matrix.md).

## Does Mali use hardware acceleration? How does routing work?

Mali uses `Mali → Zink → PanVK → kbase`: Vulkan goes through PanVK and OpenGL goes through Zink. The shipping default is the universal new driver. The authoritative probe reads kbase `RAW_GPU_ID` to determine arch; only an authoritative `arch <= 9` result selects the legacy driver. A `deviceName` fallback is diagnostic and does not choose the ICD.

Vulkan device enumeration alone does not prove that EGL, Mutter, presentation and long-running stability all pass. Use the six-stage matrix and real-device reports.

## Does LinuxHub support Qualcomm Snapdragon / Adreno?

Yes. Qualcomm uses `Adreno → Zink → Turnip → KGSL`. The current evidence includes Adreno 825 (PLE110), Adreno 830v1 (iQOO Neo 11), and a confirmed vivo S20 (third-generation Snapdragon 7) entry. Check the device matrix before claiming support for a specific model.

## Can LinuxHub run VS Code, CodeBuddy Code and Chromium?

- **CodeBuddy Code CLI 2.191.3** is included as an offline asset and installed during initialization.
- **VS Code, Claude Desktop and Chromium** are not inside the system image. They are optional `.lhapp` packages from [linuxhub-apps](https://github.com/xishanp/linuxhub-apps).
- Chromium/Electron applications require `--no-sandbox` because the verified no-root path does not provide user namespaces. This is not a security sandbox.
- Browser DRM and 4K hardware decoding are not available through the current no-root Linux userland path.

See [Platform boundaries](../../README_EN.md#platform-boundaries-and-compatibility).

## Can LinuxHub run Android apps as GNOME window views via Shizuku?

No, not automatically. The current feature is **Lab → Native APK apps**: the user authorises Shizuku, chooses apps in the selector, and the feature runs each selected app as a GNOME window view through its own virtual display and MediaCodec stream. It does not require the vendor freeform-window feature, but it is not “install any Android app into Linux”.

## What is the Android hardware bridge?

Within LinuxHub's app UID and user-granted Android permissions, the hardware bridge connects Camera2, AAudio capture/output, SensorManager, LocationManager, MediaCodec video endpoints, battery and storage state to the Linux desktop. It is an ordinary-permission bridge, not a privilege-escalation path.

## What is the USB/LAN remote desktop?

It is an optional way to access the same local desktop from a computer browser over USB port forwarding or the local network. Android hardware-encodes H.264 and the browser decodes it with WebCodecs; no client installation is required. It is separate from the local HuskWD presentation path and is not VNC or X11/Xorg forwarding.

## Does LinuxHub require Shizuku for the Linux desktop?

No. Shizuku is required only for the optional feature that runs Android apps as GNOME window views. The core GNOME desktop edition of Ubuntu uses Husk and HuskWD without Shizuku.

## Is there a standalone Android-desktop mode for DEB applications?

Yes, as a Beta feature. Lab → Standalone app mode (`GuestAppSession`) launches one Linux desktop application in a minimal Mutter session as its own Android task, with an independent shortcut and recents card. It is separate from the Shizuku feature that runs Android apps as GNOME window views.

## Does LinuxHub support external monitors?

External-monitor output is not a documented or verified feature of the current release. The verified display paths are the local Android desktop and optional USB/LAN remote desktop.

## Is LinuxHub a security sandbox?

No. Husk path isolation is not a malware boundary. Run only trusted software inside the Linux userland. Remote desktop uses a self-signed HTTPS certificate and a pairing code; do not expose it on an untrusted network. See [`SECURITY.md`](../../SECURITY.md).

## What are Husk and HuskWD?

- **LinuxHub** is the Android app, initialization, session orchestration, image assets and remote desktop layer.
- **Husk** is the native glibc runtime and loader.
- **HuskWD** is the Wayland direct-presentation protocol and host bridge.

## How does LinuxHub check for updates?

On entering the home page the app checks GitHub Releases once (it reads the release's `update.json` and compares `versionCode`; at most once per 24 hours, silently skipped when offline). A newer version shows a small liquid-glass dialog with two actions: Download opens the APK link, Don't remind mutes that specific `versionCode`. Tapping the version row on the About page also checks for updates manually.

## How are hardware and soft keyboards handled?

The hardware keyboard follows Termux:X11's IME-first model: while the desktop window has focus the 1x1 `WdIme` anchor holds focus (without showing the soft keyboard) so the Android IME session stays alive; ordinary typing keys yield to the system IME (Gboard / Sogou / iFlytek...) for composing and commit their text through `WdIme` -> `WdBridge.textInput`. Keys the IME does not consume (Esc, arrows, function keys, ...) fall back to the accessibility evdev path exactly as in Anland. Ctrl / Alt / Meta chords, the Ctrl / Alt / Meta keys themselves and CapsLock never yield (Ctrl+C stays evdev); BACK / HOME / APP_SWITCH / volume / media keys stay with Android. Editing / navigation keys (Enter, Backspace, Tab, Esc, arrows, Home / End, PageUp / Down) no longer yield to the IME when it is not composing — they go straight to evdev into the guest (fixing the "Bluetooth keyboard Enter does nothing, toggling Android fixes it" bug); they only yield while the IME is actually composing. The soft keyboard uses the same text channel with voice / handwriting round-trip kept, and only the current composing text is synced incrementally (so typing `【】(){}` no longer duplicates earlier text).

## Can LinuxHub run statically linked programs (Go / Rust musl / busybox-static)?

Yes for non-glibc static binaries. Those ELFs have no `PT_INTERP` and never load the Husk loader; since Husk 0.0.65, when `execve` hits a static ELF only that process subtree is traced on demand with `PTRACE_TRACEME` for syscall-level path translation, while dynamic programs (desktop, browsers, everyday apps) never enter ptrace and pay zero overhead. `NR_STATIC_TRACE=0` disables the layer. Static glibc binaries still fail under Android seccomp (`rc=159`).

## Can I switch the UI style?

Yes. The default is Liquid Glass; Settings → Appearance → UI style switches in-place to an independent Google Material 3 (M3) appearance without restarting or losing page state. Both share every page and feature: M3 uses plain tonal surfaces (no wallpaper), a phone bottom bar / tablet navigation rail with the same four destinations (Home / Terminal / Transfer / Settings), and the appearance page offers M3 theme settings (light-dark mode plus dynamic colour / seed colours) while the avatar setting stays unchanged.

## Can LinuxHub run an SSH server?

Yes, as an optional off-by-default Lab Beta feature. Settings → Lab → SSH server runs a patched Dropbear foreground service on port 2222 with public-key-only authentication and password/root login disabled. Add your computer's public key to the current container user's `~/.ssh/authorized_keys`; the terminal also exposes `linuxhub-sshd start | stop | status | fingerprint`. With background-resident mode off, removing the recent task stops the service; even when enabled, Android battery policies may still reclaim it.

## What is the current release and where are the authoritative files?

- Current GNOME line: **LinuxHub 2.0 · Myth-Athena**, `versionCode 213`.
- Package: `com.linuxhub.myth`.
- Release asset: [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-athena).
- Version identity: [`app/build.gradle.kts`](../../app/build.gradle.kts).
- Architecture: [`ARCHITECTURE.md`](../../ARCHITECTURE.md).
- GPU evidence: [`docs/gpu-compat-matrix.md`](../gpu-compat-matrix.md).
