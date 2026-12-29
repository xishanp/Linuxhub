<h1 align="center">LinuxHub</h1>

<p align="center">
  <img src="assets/linuxhub-icon.png" alt="LinuxHub 圆角应用图标" width="112">
</p>

<p align="center">
  <strong>无 root（without root），也能接近原生性能开销 —— 让一台 ARM64 Android 手机直接运行 GNOME 桌面版 Ubuntu 24.04。</strong>
</p>

<p align="center">
  原生 glibc 用户态（native glibc on Android） · 手机本地原生渲染 · 以 GNOME 窗口视图运行安卓应用（Shizuku）<br>
  相机 / 麦克风 / 传感器 / 定位 / 电池硬件桥 · USB / 局域网远程桌面<br>
  天玑 Mali GPU 深度适配（全网覆盖最广）：universal PanVK 覆盖 Mali arch v6–v14，v9–v14 已获实机/用户反馈确认；v6/v7 Helio 尚未实测；同时支持高通 Adreno Turnip 本地 GPU
</p>

<p align="center">
  <b>简体中文</b> ·
  <a href="README_EN.md">English</a> ·
  <a href="ARCHITECTURE.md">技术架构</a> ·
  <a href="CHANGELOG.md">更新记录</a> ·
  <a href="CONTRIBUTING.md">参与贡献</a> ·
  <a href="SECURITY.md">安全策略</a>
</p>

<p align="center">
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-hebe"><img alt="Release: Myth-Hebe" src="https://img.shields.io/badge/release-Myth-Hebe-7C3AED?style=flat-square"></a>
  <img alt="versionCode 212" src="https://img.shields.io/badge/versionCode-212-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk 0.0.65 + HuskWD 1.0.0" src="https://img.shields.io/badge/Runtime-Husk%200.0.65%20%2B%20HuskWD%201.0.0-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="Run Android apps as GNOME window views via Shizuku" src="https://img.shields.io/badge/Android%20apps-GNOME%20window%20views%20%28Shizuku%29-F97316?style=flat-square">
</p>

<p align="center">
  <sub>不解锁 Bootloader · 无虚拟机 · 无第二套内核 · 桌面动态程序零 ptrace（仅静态 ELF 子树按需 ptrace 翻译路径）</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 在 Android 手机上运行 GNOME 桌面版 Ubuntu 24.04（GNOME 46）" width="100%">
</p>

<p align="center">
  <img src="assets/screenshots/screenshot-2.jpg" alt="同一台手机上同时运行 VS Code 与 Codex 桌面应用，Dock 收纳原生应用图标" width="100%">
</p>

## 两条产品线

同一个运行时（Husk 0.0.65 + HuskWD 1.0.0），两条桌面产品线并行发布。**GNOME 是主线**，新功能先落主线，KDE 版本落后一版。

| 产品线 | 桌面 | 版本 | 状态 |
| --- | --- | --- | --- |
| LinuxHub 2.0 · Myth-Hebe | GNOME 桌面版 Ubuntu 24.04.4（GNOME 46） | versionCode `212` | **本仓库当前发布版** |
| LinuxHub 2.0 · KDE | Ubuntu 26.04 + KDE Plasma（KWin 6.6 的 Anland 后端，直接消费 HuskWD 的 dmabuf，不经 DRM） | 版本名与 versionCode 待定 | 灰度测试 |

两条线共用同一套 HuskWD 协议、同一个中转 daemon、同一份宿主上屏与输入接口，差别只在**客人侧合成器后端**：GNOME 这条是 `mutter 46.2 + Anland 后端`，KDE 这条是 `KWin 6.6 + Anland 输出后端`。因此一台设备只需要、也只运行一个桌面：装 GNOME 就不装 KDE，反之亦然。

## 快速开始

1. 从 [GitHub Releases](https://github.com/xishanp/Linuxhub/releases) 下载 ARM64 APK。
2. 安装并按引导授予文件、通知、相机、定位等所需权限。
3. 完成设备环境检查，再创建 Ubuntu 用户名和密码。
4. 保持 LinuxHub 在前台，等待离线初始化完成。
5. 从首页进入 GNOME 桌面、终端或文件传输；需要时再打开 USB / 局域网远程桌面。

> 初始化流程与升级保留规则见[初始化、升级与系统集成](#初始化升级与系统集成)。

## 核心功能

### GNOME 桌面版 Ubuntu

- 完整 GNOME 桌面版 Ubuntu 24.04.4 ARM64，包含官方 GNOME Shell 46、Mutter 46 和 Wayland 合成器；不是只运行 Ubuntu 用户态或终端。
- 通过 Husk 原生用户态在 Android 本地运行，不使用 PRoot，也不是虚拟机。
- 静态链接的程序（Go、Rust musl、busybox-static 等没有 `PT_INTERP` 的 ELF）现在也能运行：Husk 0.0.65 起 `execve` 命中静态 ELF 时只对这个进程子树按需做 ptrace 路径翻译，动态程序完全不进 ptrace、零额外开销，`NR_STATIC_TRACE=0` 可关。静态 glibc 仍受 Android seccomp 限制不可用。
- 完整中文环境、Yaru 主题、Ubuntu Dock、桌面图标和窗口管理。
- Nautilus 文件管理器、GNOME 设置、终端、文本编辑器、截图工具。
- 多窗口、工作区、应用网格、桌面图标、拖放、双向剪贴板和返回手势。
- 终端支持多标签，点终端任意位置即可唤出键盘，标签栏跟随当前窗口；标签名称在前、关闭叉号紧跟其后，最后一个叉号紧贴加号，终端栏进出使用整体动画。终端欢迎卡 `doro-fetch` 适配手机窄屏，fastfetch 不可用时自动回退纯文本。
- 文件传输支持 Android / Linux 双栏浏览、长按多选、复制、移动、返回上一级、前进后退、新建文件夹和刷新；支持用系统应用打开文件、真图缩略图、双栏操作和 overlay 玻璃弹窗。
- 系统层随 APK 提供约 1.55 GB 整包镜像（Ubuntu 24.04 + GNOME 46 + 桌面应用 + 两套 GPU 驱动）。Electron 系（VSCode / Claude Desktop / ChatGPT 桌面端 / Chromium）**不在镜像内**，改由 `.lhapp` 增量分发，装与不装都不影响桌面启动。

### 应用与桌面语言

- 「设置 → 语言」支持跟随系统、English、Русский 和中文；应用界面随 Activity 重建切换，Ubuntu 桌面在下次启动时使用所选语言。
- Android 字符串、运行时提示和桌面辅助脚本提供简体中文、英文和俄文资源（`values-zh-rCN`、`values-ru`，英文为默认资源），缺失翻译回退英文。
- 桌面会话导出对应的 `LANG` / `LC_ALL` / `LANGUAGE`，同步 `~/.config/user-dirs.locale`、GTK 书签目录名与 `.desktop` 本地化名称（`Name[ru_RU]` / `Name[ru]`）；缺少的 `en_US.UTF-8`、`ru_RU.UTF-8`、`zh_CN.UTF-8` 自动生成，不需要重新初始化。
- 桌面内提供「LinuxHub Language」启动器（`linuxhub-language`）：选择写入 `~/.config/linuxhub/locale`，返回 LinuxHub 重启桌面后生效。
- APK 覆盖安装的容器增量携带俄语语言包、帮助文档与 `hunspell-ru` 拼写词典，俄语桌面可离线使用。

### 以 GNOME 窗口视图运行安卓应用（Shizuku）

- 在「实验室 → 原生 APK 应用」里授权 Shizuku，再进入独立选择页搜索、逐项勾选要放进抽屉的安卓应用；默认不全选，可随时清空。
- 该功能以 GNOME 窗口视图运行选中的安卓应用，不是只放一个 Android 图标，也不是把手机整屏投进来：Shizuku 创建虚拟显示器，MediaCodec 送出 H.264 画面，GNOME / Mutter 提供标题栏、移动、缩放和多窗口。
- 不依赖厂商的 `FEATURE_FREEFORM_WINDOW_MANAGEMENT` 或小窗白名单，只依赖 Shizuku，因此可跨机型使用。
- 默认内容区约 9:20，可自由拉宽 / 缩窄；虚拟屏跟随真实内容区，DPI 随窗口调整，画面保持比例，拉宽时不再自动旋转。
- 鼠标 / 触摸板点击、拖拽、滚轮、硬件键盘和文本输入都注入该应用自己的 display；Dock 使用真实应用图标与 Wayland `app_id`，最多同时打开 4 个窗口。
- “以 GNOME 窗口视图运行安卓应用（Shizuku）”链路已实机验收。

### 硬件桥

- 相机：Camera2 NDK → V4L2 / 相机会话端点。
- 麦克风：AAudio capture → PulseAudio / PipeWire。
- 音频输出：AAudio output → PulseAudio / PipeWire。
- 传感器：Android SensorManager → IIO 视图。
- 定位：Android LocationManager → gpsd / 定位端点。
- 视频：MediaCodec 解码 / 编码端点，供桌面应用和远程桌面使用。
- 电池与存储：Android 系统服务 → 桌面状态与文件视图。
- 所有硬件桥运行在 LinuxHub 的应用 UID 下，只使用用户已授予的权限，不是提权通道。

### 输入与显示

- 触摸、触控板、鼠标、滚轮、硬件键盘和软键盘统一进入桌面会话。
- 单指移动控制指针，点击、长按和拖拽映射为鼠标按钮。
- 支持指针速度、指针捕获、捕获方向转换、手写笔作为鼠标和模拟触摸；直接触摸实现保留在代码中，但不再提供 UI 入口。
- 支持原生分辨率、缩放、精确分辨率和自定义分辨率；最近邻、双线性过滤以及键盘弹出时压缩显示。
- 剪贴板在 Android 与 Wayland 桌面之间双向同步；支持上滑、下滑和返回键动作配置。
- 桌面会话停止后清理残留进程，不把“进程还在”当成“桌面可用”。

### USB 与局域网远程桌面

- 电脑通过浏览器直接连接手机桌面，不安装客户端。
- 支持 USB 端口转发和同一局域网访问；提供 HTTPS、自签名证书和六位配对码。
- macOS 和 Windows 提供一键连接命令。
- 桌面画面进入 MediaCodec Surface，由 Android 硬件编码 H.264，浏览器通过 WebCodecs 解码。
- 支持键盘、鼠标、触摸、滚轮和动态画面尺寸。
- 根据延迟和积压自动调整码率；队列拥塞时丢弃旧帧并请求关键帧。
- 支持 `drop-input-frames`，降低远程操作积压延迟。
- USB / 局域网页都可在「手机扬声器」和「电脑扬声器」之间切换；电脑端通过独立音频 WebSocket + Web Audio 播放，手机本地输出自动暂停。
- 本地桌面不依赖远程服务；关闭远程后原生会话继续运行。

### Android 控制台与界面

- LinuxHub 首页仪表盘：Ubuntu 版本、用户、设备、架构、GPU 线路、内存 / 存储 / 网络 / 桌面状态、分辨率、运行时间、远程连接人数。
- 首页直接进入终端、桌面、文件传输、USB 远程、局域网远程和关于页。
- 液态玻璃视觉、局部玻璃工具栏和透明 LinuxHub 标识。
- 两套界面风格：默认「液态玻璃」，另有一套独立的 Google Material 3（M3）外观，在「设置 → 外观 → 界面风格」里即时切换、不重启也不丢页面状态。两套共用全部页面和功能：M3 下用纯色 tonal surface（不铺壁纸）、手机底栏 / 平板左侧导航栏统一为「首页 / 终端 / 传输 / 设置」四入口，外观页提供 M3 主题设置（明暗模式 + 动态取色 / 种子色），头像设置保持不变。
- 所有玻璃控件统一使用连续曲率 R 角；按下缩放（Snappy）、松手回弹（Smooth），按住拖动时整块玻璃随手指小范围偏移，并向拖动方向拉伸、另一侧收缩、轻微压扁，底部菜单栏整条跟手；嵌套玻璃不再重复位移，避免只有文字或内部内容被单独拉动。
- 顶部区域为无圆角、无描边、无高亮的全宽纯模糊带，纵向从上到下连续渐隐，内容真正进入标题覆盖区域后才出现，空白 / 页面顶部不显示黑层；5% 黑玻璃面保留，遮挡采样的白底、白纱与旧遮罩已移除。
- 主页初始化状态改为标题右侧浮空玻璃状态球；底栏取消选中泡，改为实心 / 空心图标弹性切换与长按跟手光晕；液态玻璃回弹使用屏幕坐标实时采样，背景不会随回弹被一起拉走。
- 关于页新增「支持 & 打赏作者」入口：赞赏码可保存到相册，另有 B 站官网入口；赞赏完全自愿，不影响功能与更新。
- 桌面服务使用前台通知，可直接强制停止。
- 支持画中画、全屏、横竖屏和挖孔区域。
- 支持保持屏幕常亮；每 120 秒刷新一次 Android 用户活动，避免两三分多钟自动熄屏。

### 实验室 Beta 功能

- **独立应用模式（Beta）**：在「实验室 → 独立应用模式」里选择一个 Linux 桌面应用，直接以独立 Android 任务启动最小 Mutter 会话；每个任务只显示该应用窗口，支持独立快捷方式、任务卡片、真实图标、自定义名称 / 图标和会话隔离的音频 / 会话状态，继承完整桌面 GPU 结果，不再运行第二套 GPU 选路。
- **台前调度（Beta）**：GNOME Shell 46 扩展提供窗口分组、舞台切换、侧栏卡片、窗口快照、拖拽合并、空 Stage 切换、最大化 / 全屏 / 工作区状态、锁屏恢复和持久化；入口在桌面控制中心，安卓侧实验室页面只作说明。窗口采用假最小化保持 mapped 以提供实时快照，启动延迟恢复导致的重叠 / 后台卡片误显与空白区命中问题已修复。
- **上岛（Beta）**：桌面启动后通过 Android 公开的 Live Updates / promoted ongoing 通知显示运行状态和真实启动时长；vivo / iQOO 走私有原子岛通道，其他系统不支持时自然退化为普通前台通知，不申请额外权限。点击通知卡片进入桌面，不提供自定义内容。
- 实验室入口统一为「进入」，原生 APK 应用、独立应用模式、台前调度和上岛均标注 Beta，并在页面底部补充 Beta 说明。

## 运行时与呈现

LinuxHub 不是启动一个终端或套一层仿桌面。Android 与 glibc Ubuntu 之间缺失的系统能力，由 Husk、HuskWD 和会话桥接层逐层补齐。

### Husk 原生用户态

- 桌面与日常动态程序不经过 `ptrace`（不同于 PRoot 的全进程拦截）；只有静态链接的 ELF 子树在 `execve` 时按需走 `PTRACE_TRACEME` 做路径翻译（`NR_STATIC_TRACE=0` 可关）。Android 是设备上唯一的内核。
- Husk loader 建立 guest 根目录视图，加载 Ubuntu glibc 动态链接器。
- 读取 guest 自己的 `/etc/ld.so.cache`，避免误用 Android 宿主的库缓存。
- 合成 `/proc/version`、`/proc/sys/kernel/osrelease` 等视图，并让 `stat()` / `statx()` 与读取内容一致。
- 提供 guest 用户、组和进程身份视图；`su` 只放开桌面用户切换到 guest root，不涉及系统 root。
- 子进程通过 `execve` 重新进入同一加载器；参数注入、路径翻译、缓存都在这一层。

### 运行时机制（Husk 0.0.65）

这一版真正动的是**路径层和进程启动层**。界面上看不出区别，但桌面里每个程序启动、每次 `stat` 都从这里过。

#### 1. 三层路径缓存

guest 里每一次 `stat` / `open` 都要把 guest 路径翻成宿主真实路径。0.0.40 把这条链路上最贵的三次重复计算缓存掉了：

| 层 | 缓存什么 | 省掉的开销 |
| --- | --- | --- |
| cwd 缓存 | 当前工作目录的宿主路径 | 每次相对路径都要 `getcwd` + 重新翻译 |
| fd → 宿主路径 | 已打开 fd 对应的真实路径 | `dirfd` 相对路径反复 `readlinkat` |
| stat 父目录 fd | 父目录的目录 fd | 每个组件都重新 `openat(..., O_DIRECTORY)` |

用 `NR_PERF_CACHE` 位掩码控制：`1` = cwd、`2` = fd→路径、`4` = 父目录、`7` = 全开、`0` = 全关（`NR_NOCACHE=1` 优先级最高，强制关）。

**别把它读成“所有 `stat` 都变快了”**：父目录快路只是“最近命中的那个父目录”的单槽快路，命中不上时仍然逐段 `openat`；带 `AT_SYMLINK_NOFOLLOW` 的请求不能吃这条快路。所以加速集中在**同一目录下反复 `stat` / `open`** 的负载（文件管理器列目录、包管理器扫描），跨目录深度遍历收益小得多。

配套的正确性收口：

- fd 号会复用 → `close` / `dup2` / `dup3` / `fcntl(F_DUPFD)` / `close_range` 全部清掉对应项；fd 表从 8 条扩到 64 条。
- 结构变化 → `rename` / `unlink` / `mkdir` / `mount` / `chdir` 直接整表失效。
- 挂载表节流 128 → 32，并且只对本进程可见的挂载变化负责；另一个进程改了挂载表，本进程不会立刻看见。
- 父目录快路不再吞掉 `AT_SYMLINK_NOFOLLOW`（此前 `lstat` 会吃到 `stat` 的快路，语义是错的）。
- 首次启动走「关缓存 → 预热 → 全开」的保守策略；2026-12-06 已确认冷启动首帧 SIGSEGV 问题解除，兜底逻辑仍保留。

#### 2. `execve` 策略注入

以前每个应用靠自己的壳脚本补参数，壳被绕过参数就丢。0.0.40 把这件事收到 exec 层，所有子进程共用一条规则，且**跨 `env -i` 生效**（加载器自己的运行参数会重新补进子进程）：

| 目标 | 注入什么 | 为什么 |
| --- | --- | --- |
| Chromium / Electron 系 | `--no-sandbox`（幂等，只补一次） | 本机内核没有 user namespace，`unshare --user` 直接 `EINVAL`，不给这个参数就 `No usable sandbox!` + SIGTRAP |
| 静态 ELF（无 `PT_INTERP`） | `HOME` / `CODEX_HOME` / `XDG_*` / `TMPDIR` / `PWD` 换成 rootfs 真实路径；0.0.65 起另有 ptrace 路径翻译（见下一节） | 静态程序不经过加载器，路径不翻译，给它 guest 路径只会 `ENOENT` / `EROFS` |
| 静态 ELF | `SSL_CERT_FILE` / `SSL_CERT_DIR` / `CODEX_CA_CERTIFICATE` / `REQUESTS_CA_BUNDLE` / `CURL_CA_BUNDLE` → `$NR_ROOTFS/etc/ssl/certs` | 静态链接的 TLS 栈在 Android 上找不到信任锚（`/etc/ssl/certs` 不存在），每一个 HTTPS 请求都失败。只补证书文件真存在时才注入 |

Chromium 系按三个特征识别（任一命中即算）：同目录有 `chrome-sandbox`、可执行名在名字表里、同目录有 `chrome_100_percent.pak` 或 `resources/app.asar` 且目标是 ELF。第三条是为了 Electron 打包版（ChatGPT 桌面端、VSCode、Claude Desktop 都属于这类）。

#### 3. `/sdcard` 上的 `..` 词法折叠

共享存储里 `..` 之前一律被拒（防爬出宿主根），代价是所有 `mkdir -p` / `realpath` / `cd ..` 在 `/sdcard` 上全坏。现在**在树内做词法折叠后放行，折出界（`/sdcard/../../system`）仍然拒绝**。

#### 4. `env -i` 不再被 seccomp 打死

任何程序把环境清空再起子进程，此前子进程会 `Bad system call`（rc=159）。根因是加载器自己的运行参数（`NR_ROOTFS` / `NR_LD` / `NR_LIBRARY_PATH`）跟着环境一起没了，子进程绕过加载器裸跑。现在这些参数由加载器自己补回去。

#### 5. 静态 ELF 的 ptrace 路径翻译（0.0.65）

静态链接的程序（Go、Rust musl、busybox-static 等，没有 `PT_INTERP`）不经过加载器，路径原样进内核。0.0.65 起 `execve` 命中静态 ELF 时，加载器 `fork` + `PTRACE_TRACEME` **只跟进这一个进程子树**（不 attach、不依赖 Yama、不依赖 seccomp-notify，3.x / 4.19 内核可用），在系统调用入口把 guest 路径改写成 rootfs 真实路径。

- 覆盖 `openat` / `openat2`（改写成 `openat`，避开 Android 13 app 域 seccomp）/ `newfstatat` / `statx` / `faccessat*` / `*at` 系列 / `statfs` / `truncate` / `chdir` / `chroot` / `inotify_add_watch` / `execve*`；`readlinkat` / `getcwd` 的出口结果再折回 guest 路径。
- 寄存器用 `PTRACE_GETREGSET(NT_PRSTATUS)`；arm64 改系统调用号用 `NT_ARM_SYSTEM_CALL`；子进程内存用 `process_vm_readv/writev`，失败退回 `PTRACE_PEEKDATA/POKEDATA`；没有可写缓冲时注入一次 `mmap(64 KiB)` 并把 pc 拨回 `svc` 重放原调用。
- 动态程序（桌面、浏览器、日常应用）**完全不进 ptrace、零开销**；被 trace 进程 `exec` 成动态 ELF 或 `#!/bin/sh` 时会改写成加载器调用后立即 detach。
- 环境变量 `NR_STATIC_TRACE=0`（或 `off`）可关掉这一层，退回旧行为。

### Wayland / HuskWD 呈现

- GNOME Shell、Mutter 和 Linux 应用使用 Wayland；HuskWD 负责 Wayland 协议、窗口生命周期、缓冲导入、输入、剪贴板和呈现。
- 画面直接进入 Android SurfaceFlinger，不经过 X11 转发或远程编码。
- Xwayland 只用于仍依赖 X11 的兼容应用，不是桌面主链路。
- 支持窗口移动、缩放、叠放、工作区切换和桌面返回手势。
- 首帧可见性、Surface 尺寸变化和窗口消失后的空帧问题由呈现链统一处理。

### 会话服务监督（自 0.0.45 起）

Husk 运行时自 0.0.45 起提供会话级服务监督器 `husk-init`，用于统一管理 guest 会话自己启动的服务进程树。它不是 Android PID 1：不申请 root 或 `CAP_SYS_ADMIN`，不创建 PID namespace / cgroup，也不管理 Android 系统服务；它只是当前 guest 会话的 subreaper 和唯一回收点。

- 通过 `PR_SET_CHILD_SUBREAPER` 与 `wait4(-1, WNOHANG)` 回收会话子树中的孤儿进程，避免僵尸和遗留服务进程。
- 支持最多 16 个服务、每个服务最多 32 个参数；支持 `always` / `on-failure` / `once` 重启策略。
- 支持 `after=` 依赖排序、`ready=path:` / `ready_timeout=` 就绪检查、`health=path:` / `health_timeout=` 健康检查、`restart_limit=` / `restart_window=`、`log_max=` 和 `stop_timeout=`。
- 每个服务使用独立进程组；停机按依赖逆序执行 `SIGTERM` → `stop_timeout` → `SIGKILL`。
- `$NR_ROOTFS/run/husk/init.pid` 提供单实例锁，`$NR_ROOTFS/run/husk/init.status` 提供状态快照；`SIGUSR1` 强制刷新状态。
- 官方入口为 `husk-session-init.sh`，配置位于 `/etc/husk/services.conf`；升级时保留已有配置，不覆盖用户自定义服务。

LinuxHub 的 Husk 0.0.65 运行时资产会安装并校验 `husk-init`、`husk-session-init.sh` 与 `services.conf.example`。该监督器是 guest 会话级能力，不替代 Android 系统 init；当前 APK 提供并安装这套运行时资产，是否由宿主入口接管整个会话不属于本版声明。

### GNOME 会话与 D-Bus

- 使用独立的 LinuxHub GNOME session mode。
- 提供私有 session D-Bus 和 system D-Bus；正式包与旧测试包使用不同会话总线，避免同名抽象 socket 冲突。
- 对齐 GNOME 46 的启动流程、会话模式和桌面首帧检测。
- 修复 DING 桌面图标扩展的剪贴板与文件拖放兼容。
- 支持停止、重新启动和失败日志采集。

### 应用启动与桌面项

- 渲染器不再由每个应用自己挑：会话启动时把 GPU 环境写进整棵进程树（`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`），桌面里的应用直接继承。
- `doro-gpu-run` 仍保留为入口名，但只做直通：`DORO_GPU_RUNTIME=1` 时 `exec "$@"`。
- 驱动按芯片匹配（Qualcomm → Zink / Turnip，MediaTek → Zink / PanVK），失败显式回退，不冒充硬件加速。
- Chromium / Electron 系的 `--no-sandbox` 不再由壳脚本补，而是 exec 层统一注入，因此从 Dock、文件管理器、终端或别的应用拉起时行为一致。
- 桌面项与图标由 App 在每次会话启动时刷新（`patchApplicationLaunchers`）；双击 `.deb` 由 LinuxHub 安装器接管，装完立刻刷新一次启动器。

### 技术架构

```mermaid
flowchart TB
    Android[Android 控制台 / 输入 / 音频 / 存储]
    Surface[Android SurfaceFlinger]
    Husk[Husk 原生 glibc 用户态<br/>loader + 路径层 + exec 策略]
    Ubuntu[Ubuntu 24.04.4 ARM64]
    GNOME[GNOME Shell 46 / Mutter 46 Wayland]
    Apps[Linux 应用]
    WD[HuskWD 直连呈现]
    GPU[Adreno Zink/Turnip 或 Mali Zink/PanVK]
    Remote[USB / 局域网 H.264 远程服务]

    Android --> Husk
    Husk --> Ubuntu
    Ubuntu --> GNOME
    Ubuntu --> Apps
    Apps --> GPU
    GNOME --> WD
    Apps --> WD
    WD --> Surface
    Surface --> Remote
    Remote --> Browser[电脑浏览器 + WebCodecs]
```

## 性能

**设备：RMX3357（天玑 / Mali-G77）。** 同一台手机、同一份 rootfs（Ubuntu 24.04）、同一份脚本，**Husk 0.0.58**、PRoot、proot-distro 三个运行器轮转执行 3 轮取中位数（2026-12-31 21:13 轮）：

| 工作量 | Husk 0.0.58 | PRoot | proot-distro | Husk 相对 PRoot |
|---|---:|---:|---:|---:|
| `stat` × 20,000 | 106 ms | 3,190 ms | 3,223 ms | **30.1×** |
| `open` + `close` × 20,000 | 391 ms | 8,499 ms | 8,667 ms | **21.7×** |
| `find /usr` | 209 ms | 5,529 ms | 6,529 ms | **26.5×** |
| `tar` 打包 `/usr/share/doc` | 174 ms | 2,777 ms | 2,958 ms | **16.0×** |
| `grep -r` 头文件树 | 153 ms | 1,818 ms | 1,976 ms | **11.9×** |
| `git clone` + `status` | 409 ms | 4,134 ms | 3,489 ms | **10.1×** |
| `make -j4`，200 目标链接 | 3,829 ms | 14,973 ms | 13,946 ms | **3.9×** |
| fork+exec × 100 | 150 ms | 586 ms | 600 ms | **3.9×** |
| 顺序写 256 MB | 1,140 ms | 1,255 ms | 1,213 ms | **1.1×** |

路径和 syscall 越密集差距越明显；顺序大块 I/O 基本持平。本轮 fork+exec 循环 Husk 也快于 PRoot（3.9×；0.0.57 把每次 exec 的固定开销压了一轮，同机 A/B 4.36→2.98 ms/次，0.0.58 保留）。Husk 0.0.58 的单次调用成本（`stat` 2.51 µs、`open` + `close` 3.69 µs）、冷启动、`apt-get update` 与完整口径见 Husk 仓库 [`docs/BENCHMARKS.md`](https://github.com/xishanp/Husk/blob/main/docs/BENCHMARKS.md)。

> 口径：只与同轮实测对比。0.0.56 / 0.0.57 两轮已作废、不跨轮拼接；本轮为单轮轮转（3 次取中位数），husk58 第 1 轮有离群尖峰（`find` 943 ms、`grep` 1,442 ms、`git clone` 1,796 ms、`apt-get update` 22,985 ms），已取中位数并保留原始日志。0.0.59 只补齐系统监视器所需的 `/proc` 观测面，0.0.60 / 0.0.61 加按芯片 GPU 环境补丁、rtnetlink 接口 flags 修正、Deepin 包名兼容垫片与宿主侧兼容层；0.0.62 让 Husk loader 自解析 ELF 的 DT_RUNPATH，只在进程启动加载库时多一次路径查找，均未改路径层热路径，因此沿用 0.0.58 同机实测基线。

## GPU 兼容性

| 平台 | 应用渲染链 | 策略 |
| --- | --- | --- |
| 天玑 Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| 高通 Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| 呈现 | HuskWD | 两条链路直接接 Android SurfaceFlinger |
| 会话 | 共用 | 同一套 GNOME、Wayland、输入和桌面启动逻辑 |

- 天玑与高通两条本地 GPU 路线都支持；天玑的多代覆盖更广。
- 两条链路只在 GPU 驱动、Vulkan ICD 与设备节点层分流；上层应用不需要知道自己跑在天玑还是高通设备上。
- GPU 能力失败时显式回退，不把软件渲染冒充为硬件加速。
- Mesa 27 修复高通 AArch64 CPU 能力读取错误、SVE 非法指令导致的 `SIGILL` 和首帧超时。
- Chromium 系目前带 `--disable-gpu`（没有 ANGLE 路径，走 SwiftShader 软光栅），**Zink 可用不等于浏览器 GPU 加速可用**。

### 天玑 Mali 选路（Husk 运行时自动分档）

天玑的驱动能力按 **GPU 架构代号（arch）** 分档，不按芯片型号。安装后由探针自动认，用户不需要选：

| GPU 架构 | 代表芯片 | 挂哪份驱动 | 实机状态 |
| --- | --- | --- | --- |
| v6 / v7 | Helio P60/P30、Helio G70/G80/G85 | 现役旧驱动 | 尚无成功实测样本 |
| v9 | G77 MC9（天玑 700 系） | 现役旧驱动 | ✅ 已实机跑通 |
| v10 | G610（天玑 8200） | universal 新驱动 | ✅ 已实机跑通 |
| v10 | G710（天玑 9000S 用户反馈） | universal 新驱动 | ✅ 短视频平台用户反馈已跑通（原始日志未归档） |
| v11 | G615（天玑 8300 系） | universal 新驱动 | ✅ 已实机跑通 |
| v11 | G715（天玑 9200 用户反馈） | universal 新驱动 | ✅ 短视频平台用户反馈已跑通（原始日志未归档） |
| v12 | G720 MC12（天玑 9300 / 9300+ / 9400E） | universal 新驱动 | ✅ 整档实机确认 |
| v13 | G925 MC12（天玑 9400 / 9500S） | universal 新驱动 | ✅ 整档实机确认 |
| v14 | G1-Ultra（天玑 9500 / 9500 Pro 用户反馈） | universal 新驱动 | ✅ 短视频平台用户反馈已跑通（原始日志未归档） |

驱动选路读取内核 kbase 的 `GPU_ID`：

```text
husk-gpu-probe libvulkan_panfrost_newgen.so
→ status=ok arch=12 source=kbase authority=authoritative_arch scope=arch gpu_id=0x00000000c8700010 backend=CSF uapi=1.30 vk=skipped
```

`arch` 按 Mesa 的 `pan_arch()` 规则计算（现代 Mali 取 `(gpu_id >> 28) & 0xf`，并保留 Midgard 特例），不靠 `deviceName` 或 SoC 名单。**universal 新驱动是 Mali 默认路径；只有 kbase 权威 arch 明确 ≤9 时才选旧驱动。** `authority=authoritative_arch` 只对 arch 负责，不代表 Vulkan / EGL / Mutter 已可用。arch ≥ 10 时会再跑一次 `husk-gpu-probe --vk ...` 作为诊断，但不会把新版偷偷换成旧版；内核 `GET_GPUPROPS` 不可用时，`deviceName` 只作 `source=vk_name / authority=fallback_name` 诊断，绝不参与 ICD 选择。

| 探针结果 | 用的驱动 | 说明 |
| --- | --- | --- |
| `arch >= 10` | universal 新驱动（Mesa 26.3.1，覆盖 v6–v14，含 `G925-Immortalis`） | 默认走新版；本地呈现改用宿主线性 AHB 环；`--vk` 结果只记日志，不改变选择 |
| `arch <= 9` 且 `authority=authoritative_arch` | 现役旧驱动（FristOneRR 1.2.0） | 只有明确旧 arch 才选旧版，天玑 700–1200、G77/G78 系；本地呈现保持原直连路径 |
| 探针缺失 / 跑不起来 / 内核不可用 / `arch=-1` / 缺 universal 运行库 / universal ICD 枚举不到设备 | universal 新驱动（默认） | 不按 `deviceName` 猜档，原因写入 `doro-gpu-selection.log` |

- 内置 universal PanVK 为 Mesa 26.3.1（`panvk-kbase-v26.3.1`，glibc aarch64，含 `G925-Immortalis`、xcb/xlib/wayland WSI），一份驱动覆盖 Mali arch v6–v14。
- 旧驱动只覆盖到 v13 的“型号匹配”层：它没有 `G925` 这一行，会把 G925 认成 `G725`；新驱动才有真名。
- 新代 Mali（权威 `arch >= 10`）的本地呈现复用远程呈现已有的宿主 AHB 环：guest 写入宿主分配的线性 AHB，宿主先锁存并同步 cache，再用 GL 上传并通过 `eglSwapBuffers` 产生 Android 显示 fence。GLES3 用 `GL_UNPACK_ROW_LENGTH` 直接消费 gralloc stride，GLES2 保留逐行打包兜底；本地帧率使用设置页 `desktopFps`，桌面尺寸继续使用 `native / scaled / exact / custom` 计算值。该路径只在新代 Mali 命中，高通 Turnip、旧 Mali v9 与远程编码器的 ES2 路径不变。
- 旧档自动补 `PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1` 与 `MESA_VK_IGNORE_CONFORMANCE_WARNING=1`（与上游 panvk CI 同款）。不按 SoC 白名单猜，是因为同一颗芯片的不同机型、不同内核都可能落不同 arch，名单一定会漏。
- 2026-12-14 全新初始化实测（RMX3357 / MT6893 / Mali-G77）：探针读到 `arch=9`，WD 首次 attach 记录 `hostPresentNewgen=false authority=authoritative_arch waitedForProbe=true`，最终选路为 `icd=husk_panvk_guest.json reason=kbase_oldgen`、显示后端 `direct`，GNOME 成功进桌面。
- 2026-12-14 用户实机确认：v12 整档与 v13 整档均可正常使用；9500S 驱动侧 PanProbe 41 项全过。2026-12-28 短视频平台用户反馈：天玑 9000S（Mali-G710 / v10）、天玑 9200（Mali-G715 / v11）与天玑 9500（Mali v14 / v14）已跑通；原始六台阶日志未归档。早先 v12 小窗 139 / 白横线问题不再作为阻塞项。
- 探针原始输出写入 `/tmp/doro-gpu-probe.log`，Vulkan 诊断写入 `/tmp/doro-gpu-vk-probe.log`，最终选路写入 `/tmp/doro-gpu-selection.log`，记录 `reason / vk_rc / vk_reason / dep`。诊断结果包括 `kbase_newgen_vk_enumerated`、`newgen_vk_unavailable_default_newgen`、`not_authoritative_kbase_default_newgen`、`missing_newgen_runtime_libs_default_newgen`；这些状态都不会把新版静默降级为旧版。universal ICD 依赖随资产安装的 `libSPIRV-Tools.so`、Wayland 1.24 和 libxcb 1.17 运行库。

**参考机（已由实机或用户反馈确认可起 GNOME 46 + Wayland）**：RMX3357（天玑 / Mali-G77，kernel 4.19，4 KiB 页）、PLE110（SM8735 / Android 16）、iQOO Neo 11（骁龙 8 至尊 / Oryon 1，Adreno 830v1，kernel 6.6.127-android15，f2fs，3168×1440，4 KiB 页，12 GB / 512 GB）、vivo S20（V2429A / 第三代骁龙 7，Adreno，Android 16，12 GB / 512 GB），以及天玑 8200（G610 / v10）、天玑 8300 系（G615 / v11）、v12 整档（G720 MC12）和 v13 整档（G925 MC12）的用户实机，还有天玑 9000S（G710 / v10）、天玑 9200（G715 / v11）、天玑 9500（Mali v14 / v14）的短视频平台用户反馈。页大小是厂商内核的编译选项（`CONFIG_ARM64_PAGE_SHIFT`），不是 SoC 属性；16 KiB / 64 KiB 仍按真机兼容为准。

## 初始化、升级与系统集成

- 图形化配置权限、Linux 用户名和密码；设备环境检查通过后才开始创建容器。
- 初始化清单 6 项（系统镜像解包 / 桌面环境与桌面应用 / 登录账户 / CodeBuddy Code CLI / 管理员权限 / GPU 线路），逐项显示完成、失败、超时及具体原因；解包项实时显示「已解包 N% · 已用 M 秒」。
- 总超时和“长时间无输出”进程看门狗；安装取消或失败后保留可恢复状态。
- 首次初始化需要约 6 GB 可用空间（约 1.55 GB 镜像随 APK 落地 + 解压后约 4.3 GB；清空旧容器后会先释放原 rootfs）。
- APK 覆盖安装保留 rootfs、用户目录和已有配置；运行资源按 loader 的 SHA-256 与资产版本刷新，不要求重新初始化。
- 新增覆盖安装后的**容器差异资产更新**：按清单哈希只应用新增 / 更新 / 删除项，不重解整包镜像，也不重新初始化 rootfs；完成后在更新页显示新增、更新、移除项数。
- 首次初始化仍解压整包镜像；缓存预热标记按 `ASSET_REVISION` 失效，Husk loader 换代后会重新走一次冷缓存首启提示。
- 软链接、SUID / SGID 与合并 `/usr` 都预置在镜像里，初始化不再现场修文件权限。
- **从 1.2.0 / Myth-Prometheus（201）升级必须先卸载。** 那一代包没有正式签名（release 签名到 `c8624295` 才引入），与当前正式签名链不同，直接覆盖会被系统拒绝（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。卸载会清掉容器数据。
- **不要自行重签。** 用 MT 管理器 / APK Editor 之类的工具重签或重打包后，内置资产可能被改写，初始化会报「内置资源校验失败：<asset>（期望 …，实际 …）」——那不是 bug，是校验在拦改过的包。

### 网络、存储与安装链路

| 阶段 | 实现 |
| --- | --- |
| 网络 | Android 网络接口通过 Husk 网络桥进入 Linux 用户态；guest 与宿主**共享同一个网络命名空间**，`127.0.0.1` 就是同一份回环 |
| 用户目录 | 建立标准 XDG“下载、文档、图片、音乐、视频”目录；GTK 文件管理器显示中文目录名称 |
| Android 共享存储 | `/storage/emulated/0` 直接绑定到用户态；`/sdcard` 与 `/sdcard/Download` 可在 Ubuntu 中访问，`..` 在树内词法折叠，折出界仍拒绝 |
| 文件互通 | Android 下载的文件可直接在 Linux 文件管理器中打开；Linux 下载或生成的文件可通过 `/sdcard` 带回 Android |
| HTTPS / DNS | 随包提供 `openssl` 与 `ca-certificates`，静态程序的信任锚由 exec 层注入；修复 `/etc/hosts`、主机名和 `localhost` 解析 |
| APT / `.deb` | APT 源固定为 Ubuntu 24.04 `noble`；`.deb` 自动关联 LinuxHub 安装器，安装前检查 ARM64、包名、版本和系统 `apt-get` |
| 安装后处理 | 装完 `.deb` 刷新启动器并补 MIME 关联，不再挂 APT `Post-Invoke`；GPU 参数由会话统一注入 |
| APK 升级迁移 | 按内容指纹补装新增或更新的 vendor 应用；资产缺失或版本变化时自动校验补齐，后续启动不重复执行已完成的全量校验 |

`doro-fetch` 不是下载器，而是终端里的系统信息欢迎卡。本版改成适配手机窄屏的两段式显示，并增加 fastfetch 不可用时的纯文本回退。

## 稳定性修复

- 高通厂商 GID 组名缺失时自动补 `/etc/group`；修复 `su` 后 `groups: cannot find name` 长串报错。
- 修复首帧超时和 GNOME 窗口不可见；修复窗口消失、尺寸变化后只提交空帧导致的黑屏。
- 修复光标旧位置未并进 damage 导致的残影；修复桌面停止后残留进程。
- 修复初始化看门狗“最近活动”时间不更新；修复应用启动环境和共享库冲突。
- Rust `linuxhub-sessiond` 负责启动计划、环境检查、helper 编排和会话重启。
- Release 构建强制校验随包 loader 与运行资产，避免误打包旧版本。
- 2026-12-13 的全局 32/16 客户区对齐保持撤回，避免同时改变 Qualcomm 与 MediaTek 在 `exact / custom / scaled` 下的桌面尺寸。

## 平台边界与兼容性

> [!IMPORTANT]
> **Android 无 root 应用沙箱上限（同一个根因）：** 宿主只给普通 App 开放受限的 Android API，不向 Linux 用户态暴露 `MediaCodec / Codec2 / V4L2` 硬件解码节点，不保证 user namespace 可用，并施加 seccomp / SELinux 约束。因此 **4K 硬件解码、浏览器 DRM/GPU 加速、Chromium 自带沙箱、静态 glibc** 等限制不是几个独立 bug，而是同一个平台权限缺口的几种表现。所有同权限级别的 Linux 容器方案都会遇到；当前无 root、无厂商特权路径已经做到可实现的边界，继续往下需要 root、厂商特权或 Android 侧专用硬件桥接。

- **没有 user namespace** → Chromium 系必须 `--no-sandbox`。这不是“暂时关掉”，是本机内核根本不支持。
- **glibc 静态程序在 Android 上不可用**。实测 seccomp 拦 `rseq`(293) / `set_robust_list`(99) / `get_robust_list`(100) / `open_by_handle_at`(265) / `kcmp`(272) / `clone3`(435) / `futex_waitv`(449) / `io_uring_setup`(425)，而 glibc 启动必调前两个 → `rc=159`。动态程序没事，是因为 libc 补丁在库内部绕过了这两个调用；静态程序没有那层。**要用静态程序就走 musl / Rust 路线**（0.0.65 起这类无 `PT_INTERP` 的静态 ELF 已由按需 ptrace 完成路径翻译，见上文「静态 ELF 的 ptrace 路径翻译」）。
- **不是安全沙箱**。路径层保证的是“程序看到的世界自洽”，不是“不可信程序访问不到宿主”。要跑不可信代码，请用真正的虚拟化。
- 另一个进程做的挂载变化，本进程不会立即感知。

| 项目 | 说明 |
| --- | --- |
| Android | API 28 / Android 9 及以上 |
| CPU | ARM64 / aarch64；Husk loader 只支持这一 ABI |
| Root / Bootloader | 不要求 root、不解 BL、不需要 Magisk |
| Husk 目录权限 | 应用私有目录必须可写且可执行；`noexec` 或权限不足会导致无法启动 |
| Husk seccomp / SELinux | 厂商 `untrusted_app` 策略需允许 `execve`、`clone`、`open*` 直达内核 |
| Husk 内核参考 | Android 13 / kernel 4.19 / 4 KiB 页已验证；16 KiB、64 KiB 页按真机兼容为准（未验证） |
| 桌面 | 官方 GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno / Mali 两条驱动链；逐档状态与证据见[GPU 兼容性](#gpu-兼容性)和 [GPU 兼容矩阵](docs/gpu-compat-matrix.md) |
| 以 GNOME 窗口视图运行安卓应用（Shizuku） | 需安装并授权 Shizuku；不依赖系统自由窗口特性 |
| 独立应用模式（Beta） | 选择一个 Linux 应用，以独立 Android 任务启动最小 Mutter 会话 |
| 台前调度（Beta） | GNOME Shell 46 扩展，入口在桌面控制中心；实验室页面只作说明 |
| 上岛（Beta） | Android 原生 Live Updates / promoted ongoing；vivo / iQOO 使用私有原子岛，不支持时回退普通通知 |
| 远程桌面 | USB 或同一局域网；需支持 WebCodecs 的浏览器（Chrome / Edge 109+ 等） |
| 存储 | 应用私有 rootfs + Android 共享存储绑定 |

## 版本与发布

- 显示名 `LinuxHub`，桌面家族 `Myth`，版本名 `Myth-Hebe`
- 包名 `com.linuxhub.myth`，versionCode `212`，仅 ARM64
- APK Signature Scheme v3 签名，安装包大小 1,912,636,817 字节（约 1.78 GiB）
- APK SHA-256：71a3fa2feb804c8bf3744491dedfcb0b9028830fa872e1d9f2419cec32604b46
- 通过 GitHub Releases 直接分发，不上 Google Play

```text
Husk 运行时          0.0.65（资产修订 husk-runtime-0.0.65-20270102-r241）
Husk loader SHA-256  22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695
                     与 APK 内 assets/husk/arm64-v8a/libld.so 同值
Husk libc   SHA-256  cf5c65f0823b33a62d332830f410df62b6574c4f052211a6af4e5b8e33509b4e
                     与 APK 内 assets/husk/arm64-v8a/libc.so.6 同值
```

> 镜像基线说明：镜像基线 0.0.45，APK 运行时覆盖为 0.0.65。随包 rootfs 已重打，兼容壳、Qt 依赖包、APT pin/hold 与 dock 默认「软件」已烘焙进镜像；镜像内建 runtime-identity 仍记录底座基线 0.0.45。旧容器不重解压镜像，由 container-assets 差异包与 APK 启动迁移补齐到同一状态。

运行时资产的对应关系以 [Husk Releases](https://github.com/xishanp/Husk/releases/tag/v0.0.65) 的 `SHA256SUMS` 为准。

## 更多文档

- [技术架构](ARCHITECTURE.md)
- [智能体入口](AGENTS.md)
- [AI 项目索引（English）](AI_INDEX.md)
- [llms.txt（AI 搜索入口）](llms.txt)
- [已确认设备登记与提交指南](docs/device-reports/README.md)
- [路径层性能记录](docs/performance/path-shim.md)
- [Husk 运行时机制清单](https://github.com/xishanp/Husk/blob/main/docs/MECHANISMS.md)
- [离线资源清单](OFFLINE_ASSETS.md)
- [更新记录](CHANGELOG.md)
- [参与贡献](CONTRIBUTING.md)
- [安全策略](SECURITY.md)
- [第三方组件致谢](ACKNOWLEDGEMENTS.md)

## 开源许可

LinuxHub 以 [GNU General Public License v3.0](LICENSE) 发布。

Ubuntu、GNOME、Mutter、Husk、HuskWD、Mesa、PanVK、PipeWire、WirePlumber 及其他组件分别遵循其原始许可证与版权声明。详细说明见 [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md)。

---

<p align="center">
  <strong>LinuxHub · Myth-Hebe</strong><br>
  <sub>Android ARM64 上的原生 GNOME 桌面版 Ubuntu。</sub>
</p>
