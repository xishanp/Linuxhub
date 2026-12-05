# Changelog

All notable changes to LinuxHub are documented here.

The format follows Keep a Changelog. Public release names use the project mythology scheme; `versionCode` remains the Android upgrade-order integer.

## [2.0.0-myth-zeus] - 2026-12-01

### 安装方式（2026-12-02 改）

- 首次初始化改成**整包镜像**：Ubuntu 24.04 + GNOME 46 + 37 个桌面应用 + Turnip/PanVK 两套 GPU 驱动打成一个整包镜像（2026-12-06 起为 2.4 GB，并含 VSCode / Claude Desktop / Chromium）（`offline/rootfs-gnome-arm64.bin`，内部 gzip），解压一次即完成系统层，装机阶段不再执行任何 dpkg。
- 删除旧路径：729 个 deb 逐包 `dpkg -i --unpack` + 逐轮 configure（任一包失败砍断整轮，真机实测卡在 729/729 二十分钟），连同 `OfflineInstallScript`、bootstrap 安装器、`gnome/vendor/bootstrap` 三个归档一起移除。
- 镜像里两套驱动同时存在，线路仍由 `DeviceGpuProbe` / `HuskRuntime.writeGpuEnv()` 按设备身份与 `/dev/kgsl-3d0`、`/dev/mali0` 在开机时选择：高通走 Turnip，天玑走 PanVK，互不影响。
- `TarGzExtractor` 支持 PAX / GNU 长文件名（整机镜像里必然有超过 ustar 256 字节的路径），并流式拷贝大文件。
- 初始化界面按真实耗时收敛：清单从 16 项（多数是已消失的 dpkg 步骤，一秒过）改成 5 项——系统镜像解包 / 桌面环境与桌面应用 / 登录账户 / 管理员权限 / GPU 线路；解包那一项实时显示「已解包 N% · 已用 M 秒」，进度条 12→78 跟着解包走，不再出现假的「729 个包」进度。
- 真机 RMX3357（天玑 1200 / Mali-G77）两次全新初始化：**132 s** 与 **154 s**，均 `INITIALIZATION COMPLETE` 并进入桌面，HuskWD `present hb` 帧数递增、`stall=0 drop=0`。


### 修复（2026-12-03 晚）

- **Claude Code 装好了但普通用户进不去**：`/opt/claude-code` 被 `mkdirs()` 建成 `0700`（Android 的 umask 是 077），容器里就是 `root:root 0700`，桌面用户连目录都进不了。现在目录归 0755、可执行 0755、随附文档 0644，旧容器每次启动也会自动归位一次（不用重新初始化）。
  说明口径：**不是「程序放错目录」**——Bun 打包的独立 ELF 放 `/opt/claude-code` 是合法的，问题只在部署后的权限位（以及启动时 `/tmp/claude-*` 的 EEXIST→ENOENT，目前未定位）。
- **`/tmp` 补成 1777**：rootfs 镜像的 tar 列表里**没有 `./tmp`**（2026-12-03 核实），它一直是运行时被谁顺手建出来的——
  谁先建、用什么 umask 建，就决定了后来的模式与归属，这是「一会儿能用一会儿不能用」这类现象的来源。
  现在初始化与每次进桌面都会把 `/tmp` 补成 1777（只补目录本身，不动已有内容）。
- **所有会话统一注入 `XDG_RUNTIME_DIR=/tmp/runtime-<user>`**（POSIX 约定：0700、属于当前用户），
  终端入口在 guest 内 `mkdir` + `chown` + `chmod 700` 后 `exec bash -l`。缺了它，程序会退回共享 `/tmp`，
  然后卡在「那个名字到底是谁的」上。
- **`/tmp/claude-<uid>` 的 EEXIST→ENOENT：还没修，不要当成权限问题。** 现场实测该目录是 `qwer:qwer 0700`（就是调用者自己的目录，完全正常），删了重建仍然复现；换 `TMPDIR` 变成 ENOENT；而 `claude --version` 正常 —— 所以 exec / loader / glibc 都是好的，问题在「建目录 → 立刻 stat」这两步的语义上。定位命令见 husk 仓库 `runtime-probe server-parity dir-errno`。

### DNS（2026-12-03 晚）

- **容器 DNS 改成跟随手机当前网络**：以前硬编码 `223.5.5.5 / 119.29.29.29 / 8.8.8.8` 再加 `rotate`——国内 UDP/53 到 8.8.8.8 基本不通，rotate 又让 glibc 轮流从三个里挑开头，于是每三次解析就有一次先去撞墙、白等 timeout 秒，现场表现是「下一会儿停一会儿」。现在优先取系统 DNS（只取 IPv4，guest 没有 IPv6 地址），兜底才用 `223.5.5.5 / 119.29.29.29`，`options timeout:3 attempts:2`，并去掉 `rotate`。
- 用户自己改过 `etc/resolv.conf` 的话不再被覆盖（marker 判断，与 mimeapps 同一套口径）。
### 已知限制（发行说明要带上）

- **进入远程桌面后，不能直接再回本地桌面**：远程会话会接管显示后端，切回本地画面会黑屏，需要结束 App 再打开。
  这是当前设计取舍，不是待修缺陷；产品决定暂不做无缝切换。发布页与首次说明里要写明这一条。

### 相机与音频（2026-12-03）

- **相机预览不再错切**：宿主 `v4l2-shim` 以前按相机真实尺寸表枚举（最高 1080p），而 App 侧预览封顶 1280×720，`STREAMON` 拿回小尺寸后仍按大尺寸交付 → 画面横排三份几乎相同的镜像、下半整片绿。现在上限写进协商（超限尺寸不再枚举），`DQBUF`/`read()` 对几何不一致的帧走 `nv12_letterbox()` 居中 1:1 + 黑边，绝不把短帧塞进宽行。
- **音频**：播放管道 FIFO 容量从默认 64 KiB（371 ms）申请到 512 KiB，guest 的写入突发不再被管道卡住；同时把 underrun 计数与最长读间隔写到容器内 `/tmp/doro-audio-bridge.log`（每 5 秒一行），「每隔几秒声音顿一下」可以直接读数定位。

### AI 工具

- 内置 **Claude Code CLI 2.1.332**（npm `stable` 标签那一版，`@anthropic-ai/claude-code-linux-arm64` 的 aarch64 原生二进制）。初始化时解到 `/opt/claude-code/claude` 并链到 `/usr/local/bin/claude`，幂等、失败只记日志不阻断初始化；不经过 `apt` → `node-babel7` → `update-alternatives` 这条会崩的链，也不需要 Node。
  它只是「装得上、一定能启动」：跑起来仍要网络和凭据（或自备 `base_url`），内置不解网络问题。体积代价：APK +175 MB（压缩包），容器内 +368 MB。
  出处与校验见 `app/src/main/assets/offline/claude/PROVENANCE.md`。

### Runtime and display

- Husk native glibc userland replaces the PRoot desktop path; the Linux userland runs as the Android application process on the Android kernel.
- GNOME 46 / Mutter 46 now runs on Wayland through HuskWD and presents directly to Android SurfaceFlinger.
- Qualcomm Adreno uses `Zink → Turnip → KGSL`; MediaTek Mali uses `Zink → PanVK → kbase`.
- Xwayland remains available for compatibility applications only; the desktop path is native Wayland.
- Wayland input, pointer capture, window move/resize, clipboard and first-frame visibility fixes.
- Husk loader reads the guest `ld.so.cache`, provides `realpath` and `dladdr`/`dladdr1`, and keeps synthetic `/proc/version` metadata consistent with reads.

### Desktop and interaction

- Full GNOME desktop, Dock, application grid, desktop icons, workspaces and window management.
- Touch, touchpad, direct touch, external mouse, hardware keyboard and on-screen keyboard.
- 二级页面的系统返回键统一回主页：文件传输、修复、USB / 局域网远程桌面之前没人接管返回键，按一下会直接结束应用落到安卓桌面；传输浏览页里按「当前这一步」逐级退（对话框 → 选中 → 上一层目录 → 列表）。
- 声音不再拖累画面：音频搬运从 0.25 s 整块改成约 23 ms 一片，工作线程提到音频级优先级，AudioTrack 缓冲 0.5 s → 0.25 s；PulseAudio 的写阻塞不再忽快忽慢，播放器的音频时钟稳定，「一开声音视频就一阵一阵」消失。
- 触摸板成为桌面默认输入语义（`touchMode` 默认 `1`）：相对指针，滑动手感与笔记本一致；想用「点哪指哪」的人在设置里切回模拟触摸，已改过的偏好不受影响。
- Multi-tab terminal, tap-anywhere keyboard activation, and a stable tab strip.
- Dual-pane Android ↔ Linux file transfer with multi-select, copy, move, back, forward, new folder and refresh.
- Bidirectional clipboard and desktop drag-and-drop.
- Native return gestures, animated transitions and corrected safe-area handling.

### Hardware and media

- Camera, microphone, audio output, sensors, location, video decode and video encode bridges under the application UID.
- PipeWire / WirePlumber media session and AAudio input/output paths.
- Camera and location permissions are requested during initialization.
- MediaCodec video endpoints available to desktop applications and remote desktop.

### Network, packages and recovery

- Android network bridge, shared storage, XDG user directories and CA trust store.
- APT, `.deb` installer, application-menu refresh and MIME associations.
- Offline payload is a single 2.4 GB gzip image (~6.8 GB unpacked) holding the system layer, GNOME 46, 37 desktop applications, VSCode, Claude Desktop, Chromium and both GPU driver stacks.
- APK upgrades preserve rootfs, home directory and configuration and reconcile new vendor assets.
- Initialization task visibility, failure reasons, watchdog handling and content-fingerprint self-repair.
- Root access for guest administration through the supported `su` path.


### 桌面功能键条（2026-12-05）

- 双指捏合呼出/收起一块**直角半透明板**，两行功能键常驻，跟随软键盘上移（`imePadding`）。
- 键位：上 `Esc Tab Shift Home ↑ End PgUp ⌨`，下 `Alt Ctrl Del ← ↓ → PgDn ✕`；↑ 与 ↓ 严格同列（每格固定 46×28dp）。
- 四向箭头是**代码画的矢量折线**（同一路径旋转 0/90/180/270），不用字体符号 —— 之前用 `^ v < >` 会出现"一大一小"。
- ⌨ 带常驻淡紫底（`#7C4DFF` 18%）；✕ 是纯紫字符无底；其余键无底只有文字；底色 `#F2EDF6` 42% 半透明。
- 已知限制：**不是真液态玻璃**。库的玻璃画的是 backdrop 采样结果（不透明图），桌面是 `SurfaceView`，录不进 Compose 的 backdrop —— page 槽采到浅底⇒白板，overlay 槽采到黑底⇒黑板，两条都实测否掉。要真折射只能换 TextureView（掉延迟）或系统级 blur-behind（全屏窗口被拒）。

### Android application

- Release package `com.linuxhub.myth`, versionCode `202`, versionName `Myth-Zeus`.
- Production release signing.
- Separate session bus for the production package and the legacy test package.
- New home screen, file transfer, remote desktop, about and settings flows.
- USB / LAN remote desktop remains optional and uses hardware H.264 plus browser WebCodecs.

## [2.0.0-myth-prometheus] - 2026-11-22

### Desktop

- Ubuntu 24.04.4 ARM64 with official GNOME Shell 46 and Mutter 46 X11.
- Lorie X11 and a PRoot container run the desktop locally on Android without a virtual machine.
- Chinese environment, Yaru theme, Ubuntu Dock, desktop icons, and window management.
- Nautilus, GNOME Settings, Terminal, Text Editor, screenshot tools, LibreOffice, Chrome, Thunderbird, Evince, Remmina, Transmission, Rhythmbox, Totem, Shotwell, Disks, System Monitor, and Archive Manager.
- Offline GNOME payload with 729 official Ubuntu DEBs covering desktop components and dependencies.
- Dedicated LinuxHub GNOME session mode, private D-Bus, first-frame diagnostics, stop, restart, and failure-log collection.

### Compatibility hooks and bridges

- PRoot `ptrace` / `seccomp` interception, path rewriting, `fake_id0`, UID / GID mapping, and ashmem-to-memfd conversion.
- Recovery for Android seccomp-denied syscalls and PRoot memfd read / write mode handling.
- Rootfs symlink, hardlink, SUID / SGID, and merged `/usr` repair.
- `LD_PRELOAD` getifaddrs hook with a Rust Android helper, private Unix socket, and length-prefixed `TIF1` protocol.
- IPv6 `sockaddr_in6` truncation, short-read, disconnect, and data-coalescing fixes.
- Automatic libc fallback when the network bridge is unavailable.
- Client refresh from the APK on every terminal and desktop start.
- GNOME `G_RESOURCE_OVERLAYS`, session compatibility resources, and DING clipboard / file drag-and-drop fixes.
- Unified `doro-gpu-run` application launcher with `doro-chrome` Chrome wrapper.
- Xserver Present, VBlank, Damage, buffer submission, GPU-copy completion, buffer recycling, and stale-frame patches.
- Direct X11-to-MediaCodec Surface presentation and one-frame-per-second idle keepalive.
- PulseAudio `module-pipe-sink` to FIFO to Android `AudioTrack` audio bridge.
- Android battery status in the GNOME top bar.

### Downloads, networking, and installation

- Chrome as the default handler for `http`, `https`, and HTML files.
- Normal and incognito Chrome Desktop Actions.
- Standard XDG Downloads, Documents, Pictures, Music, and Videos directories with Chinese GTK names.
- `/storage/emulated/0`, `/sdcard`, and `/sdcard/Download` bindings.
- Bidirectional file exchange between Android and Ubuntu.
- Offline OpenSSL and CA certificates with automatic trust-store generation.
- `/etc/hosts`, hostname, and localhost resolution fixes.
- Ubuntu 24.04 `noble` APT source pinning.
- LinuxHub `.deb` installer association, ARM64 and package validation, and APT installation.
- APT `Post-Invoke` launcher refresh and automatic GPU / MIME metadata for third-party applications.
- Content-addressed vendor application migration during APK overwrite upgrades.
- Two-stage `doro-fetch` terminal card for narrow screens with a plain-text fallback.

### GPU and browser

- Qualcomm Adreno Mesa Zink / Turnip application rendering.
- MediaTek Mali VirGL / virpipe application rendering.
- GNOME Shell / Mutter on llvmpipe for compositor stability.
- Automatic llvmpipe fallback when a vendor GPU path fails.
- Mesa 27 Qualcomm AArch64 CPU feature detection, SVE `SIGILL`, and first-frame timeout fixes.
- `GSK_RENDERER=cairo` on affected Qualcomm GTK4 applications to fix corrupted tabs and damaged regions.
- Chrome GPU acceleration for Canvas, Compositing, Rasterization, Video Decode, WebGL, and WebGPU.
- Hardware video encoding deferred to the next release.

### Remote desktop

- Browser-based USB and LAN remote desktop without a client installation.
- HTTPS, self-signed certificate, and six-digit pairing code.
- macOS and Windows one-command connection helpers.
- X11 directly into a MediaCodec Surface with Android hardware H.264 encoding.
- Browser WebCodecs decoding.
- Keyboard, mouse, touch, wheel, and dynamic frame-size support.
- Latency- and queue-aware bitrate control.
- Stale-frame dropping, keyframe requests, and `drop-input-frames` for congested input queues.

### Initialization and upgrades

- Guided permissions, GPU route, username, and password setup.
- Per-task completion, failure, timeout, and diagnostic messages.
- Total timeout and no-output process watchdog.
- Recoverable state after cancellation or failure.
- APK overwrite upgrades preserve rootfs, user directories, and configuration.
- Automatic GNOME, Mesa, and vendor application reconciliation.
- Runtime resource refresh by APK content version without requiring a new initialization.
- Removal of obsolete components from older releases.
- At least 5 GB free-space recommendation for first initialization.

### Android control center and interface

- LinuxHub dashboard with Ubuntu version, user, device, architecture, and GPU route.
- Live memory, storage, network, and desktop status.
- Desktop resolution, uptime, and remote connection count.
- Direct access to Terminal, Desktop, USB Remote, LAN Remote, and About.
- Liquid-glass cards, local glass toolbars, and a transparent LinuxHub mark.
- Foreground desktop notification with an immediate force-stop action.
- Picture-in-picture, fullscreen, orientation, and display-cutout support.
- Keep-awake control and Android user-activity refresh every 120 seconds.

### X11 input and display settings

- Native, scaled, exact, and custom desktop resolutions.
- Nearest-neighbor and bilinear filtering.
- Compressed display while the keyboard is open.
- Touchpad, simulated-touch, and direct-touch modes.
- Pointer speed, pointer capture, and capture-direction transforms.
- Stylus-as-mouse support.
- Hardware keyboard, scancode, DeX Meta key, and character input.
- Clipboard synchronization.
- Configurable swipe-up, swipe-down, and Back actions.

### Stability fixes

- Qualcomm vendor GID names filled in `/etc/group`.
- `groups: cannot find name` error after `su` fixed.
- Oplus three-second Surface buffer warning fixed with Lorie idle keepalive.
- GNOME first-frame timeout and invisible-window failure fixed.
- X11 process cleanup after desktop stop fixed.
- Initialization watchdog latest-activity timestamp fixed.
- Chrome and LibreOffice launch environment and shared-library conflicts fixed.
- Rust `linuxhub-sessiond` now owns startup planning, environment checks, helper orchestration, and session restart.
- Rust `getifaddrs-bridge` replaces the legacy C bridge.
- Release builds force the current Xlorie native library to avoid packaging an old copy.

### Release

- Display name: `LinuxHub`
- GNOME desktop family: `Myth`
- Version: `Myth-Prometheus`
- applicationId: `com.linuxhub.myth`
- versionCode: `201`
- Architecture: ARM64 only
- Signing: APK Signature Scheme v3
- APK size: approximately 990 MB
- Distribution: GitHub Releases

### Boundaries

- Browser hardware video encoding is deferred to the next release.
- Production Chrome Wayland integration is deferred to the next release.
- AAC / MP4 packaging is deferred to the next release.
- The Canvas 2D left-edge artifact under Wayland / Zink remains unresolved.

### Chromium / Electron compatibility（2026-12-06，进行中）

- 修复 Husk fake-root `access()` 的 fd 编号复用竞态：父目录 X 权限检查不再反查可能被并发复用的最终 fd，而是按规范化 guest 路径逐级检查。Chromium 启动阶段 `VariationsService::EnsureLocaleEquals()` 的 SIGTRAP 已消失。
- 新 loader `553be72a…` 已打进 Release APK（资产 revision `husk-runtime-chromium-access-race-20261206`），覆盖安装后由 `HuskRuntime` 的 SHA-256 校验确认落盘。
- PLE110 真机、默认 exec-policy、不手写 `--no-sandbox`：Chromium 150 headless 连续 5/5 `RC=0` 且 DOM 输出成功；真实 Wayland 窗口的页面 JS、中文标题和正文均通过。
- 新 APK / 新 loader 上重新回归 VSCode 1.149.0：默认 exec-policy 自动注入 Wayland/no-sandbox，编辑器插入并保存成功，集成终端真实启动 `dash` 并写出标记；VSCode 主日志无 SIGSEGV/SIGTRAP/code 11。
- 新 APK / 新 loader 上重新回归 Claude Desktop 18.35363.2：真实 Wayland 窗口进入 `Claude for Linux` / `Get started`，日志加载 `https://claude.ai`；调试端口被应用自身安全策略拒绝，不是兼容层故障。
- 离线 vendor 构建加入 VSCode、Claude Desktop、Chromium 及 Debian 兼容库；依赖解析为 362 个包、37 个应用任务，生成 859,781,671 字节的 `vendor-apps-arm64.tar`（SHA-256 `dc62eb26…`）。
- 已重建整包系统镜像：`rootfs-gnome-arm64.bin` 现在直接包含 VSCode 1.149.0、Claude Desktop 18.35363.2、Chromium 150.0.7871.100，并带 `.doro-electron-apps-v1` 标记。镜像 2,400,709,559 字节，解压 6,778,982,400 字节，SHA-256 `0e58f83d…`；初始化只解压镜像，不现场安装这三套应用。
- 当前仍未完成的是全新初始化真机回归；真实网络网页、登录态、多标签、输入法、剪贴板、文件选择器、GPU 路径也仍需逐项验证。
- 现场证据：`docs/design/evidence/396-chromium-installed-apk-20261206/README.md`。
