<h1 align="center">LinuxHub</h1>

<p align="center">
  <strong>无 root，也能接近原生性能开销 —— 让一台 ARM64 的 Android 手机直接变成 Ubuntu 桌面。</strong>
</p>

<p align="center">
  真 glibc 用户态 · 官方 GNOME 46 · 手机本地原生渲染，不经串流 · Adreno / Mali GPU<br>
  Android 原生应用独立窗口（能力通用） · 音频与剪贴板正常可用<br>
  天玑 Mali GPU 深度适配全网覆盖最广：内置 universal PanVK，驱动覆盖 Mali arch v6–v14；Mali-G77、G610、G615、G720、G925（v9–v13）已实机确认正常进入 GNOME 桌面。
</p>

<p align="center">
  Ubuntu 24.04.4 · GNOME 46 · Husk 0.0.41 · HuskWD · Adreno / Mali · Android 原生应用窗口 · USB / 局域网远程桌面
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
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-hades"><img alt="Release: Myth-Hades" src="https://img.shields.io/badge/release-Myth--Hades-7C3AED?style=flat-square"></a>
  <img alt="versionCode 203" src="https://img.shields.io/badge/versionCode-203-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk 0.0.41" src="https://img.shields.io/badge/Runtime-Husk%200.0.41%20%2B%20HuskWD-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <sub>无 root · 不解锁 Bootloader · 无虚拟机 · 无第二套内核 · 无 ptrace 跟踪</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 在 Android 手机上运行 Ubuntu 24.04 GNOME 46 桌面" width="100%">
</p>

<p align="center">
  <img src="assets/screenshots/screenshot-2.jpg" alt="同一台手机上同时运行 VS Code 与 Codex 桌面应用，Dock 收纳原生应用图标" width="100%">
</p>

## 两条产品线

同一个运行时（Husk 0.0.41 + HuskWD 0.1.9），两条桌面产品线并行发布。**GNOME 是主线**，新功能先落主线，KDE 版本落后一版。

| 产品线 | 桌面 | 版本 | 状态 |
| --- | --- | --- | --- |
| LinuxHub 2.0 · Myth-Hades | Ubuntu 24.04.4 + GNOME 46 | versionCode `203` | **本仓库当前发布版** |
| LinuxHub 2.0 · KDE | Ubuntu 26.04 + KDE Plasma（KWin 6.6 的 Anland 后端，直接消费 HuskWD 的 dmabuf，不经 DRM） | 版本名与 versionCode 待定 | 灰度测试 |

两条线共用同一套 HuskWD 协议、同一个中转 daemon、同一份宿主上屏与输入接口，差别只在**客人侧合成器后端**：GNOME 这条是 `mutter 46.2 + Anland 后端`，KDE 这条是 `KWin 6.6 + Anland 输出后端`。因此一台设备只需要、也只运行一个桌面：装 GNOME 就不装 KDE，反之亦然。

---

## LinuxHub 2.0 · Myth-Hades

> **在普通应用权限下，把 Ubuntu 用户态直接跑在 Android 内核上：没有 root、没有虚拟机、没有第二套内核。桌面、应用、终端和文件都在手机本地，USB / 局域网远程桌面只是可选入口。**

> [!IMPORTANT]
> **Android 无 root 应用沙箱上限（同一个根因）：** 宿主只给普通 App 开放受限的 Android API，不向 Linux 用户态暴露 `MediaCodec / Codec2 / V4L2` 硬件解码节点，不保证 user namespace 可用，并施加 seccomp / SELinux 约束。因此 **4K 硬件解码、浏览器 DRM/GPU 加速、Chromium 自带沙箱、静态 glibc** 等限制不是几个独立 bug，而是同一个平台权限缺口的几种表现。所有同权限级别的 Linux 容器方案都会遇到；当前无 root、无厂商特权路径已经做到可实现的边界，继续往下需要 root、厂商特权或 Android 侧专用硬件桥接。

"接近原生"不是形容词，是可以量的：路径相关的 syscall 从"每次都要重新翻译"降到"多数命中缓存"，同一份 rootfs 上 `stat` 的开销降到 PRoot 的几分之一；但具体倍数和机型绑定，Android 16 的 syscall 地板比 Android 13 高四倍左右，缓存收益会被吃掉大半 —— 数字见[性能](#二性能)，口径写在那一节里。

> 用 Agent 翻这个仓库的话：动手前先看 [`AGENTS.md`](AGENTS.md) —— 定位、红线、仓库地图、阅读顺序都在那儿。

| 发布信息 | 当前值 |
| --- | --- |
| 桌面家族 | `Myth` |
| 版本名 | `Myth-Hades` |
| 显示名 | `LinuxHub` |
| applicationId | `com.linuxhub.myth` |
| versionCode | `203` |
| 系统 | Android 9 / API 28 及以上 |
| 架构 | ARM64 |
| 桌面 | 官方 GNOME Shell 46 / Mutter 46 / Wayland |
| 运行时 | Husk 0.0.41（loader `91711f0b…`）+ Ubuntu 24.04.4 ARM64 + HuskWD |
| GPU | 高通 Adreno Zink / Turnip，天玑 Mali Zink / PanVK；universal 新驱动默认，权威 `arch <= 9` 自动走旧驱动（**逐档进度见 [GPU 兼容矩阵](docs/gpu-compat-matrix.md)**） |
| 分发 | [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-hades) |

---

## 一、运行时机制（Husk 0.0.41）

这一版真正动的是 **路径层和进程启动层**。界面上看不出区别，但桌面里每个程序启动、每次 `stat` 都从这里过。

### 1. 三层路径缓存

guest 里每一次 `stat` / `open` 都要把 guest 路径翻成宿主真实路径。0.0.40 把这条链路上最贵的三次重复计算缓存掉了：

| 层 | 缓存什么 | 省掉的开销 |
| --- | --- | --- |
| cwd 缓存 | 当前工作目录的宿主路径 | 每次相对路径都要 `getcwd` + 重新翻译 |
| fd → 宿主路径 | 已打开 fd 对应的真实路径 | `dirfd` 相对路径反复 `readlinkat` |
| stat 父目录 fd | 父目录的目录 fd | 每个组件都重新 `openat(..., O_DIRECTORY)` |

用 `NR_PERF_CACHE` 位掩码控制：`1` = cwd、`2` = fd→路径、`4` = 父目录、`7` = 全开、`0` = 全关（`NR_NOCACHE=1` 优先级最高，强制关）。

**别把它读成"所有 `stat` 都变快了"**：父目录快路只是"最近命中的那个父目录"的单槽快路，命中不上时仍然逐段 `openat`；带 `AT_SYMLINK_NOFOLLOW` 的请求不能吃这条快路。所以加速集中在**同一目录下反复 `stat` / `open`** 的负载（文件管理器列目录、包管理器扫描），跨目录深度遍历收益小得多。

配套的正确性收口（**缓存能和不能开的边界都写在这里**）：

- fd 号会复用 → `close` / `dup2` / `dup3` / `fcntl(F_DUPFD)` / `close_range` 全部清掉对应项；fd 表从 8 条扩到 64 条。
- 结构变化 → `rename` / `unlink` / `mkdir` / `mount` / `chdir` 直接整表失效。
- 挂载表节流 128 → 32，并且**只对本进程可见的挂载变化负责**：另一个进程改了挂载表，本进程不会立刻看见。这是取舍，不是 bug，但要知道。
- 父目录快路**不再吞掉 `AT_SYMLINK_NOFOLLOW`**（此前 `lstat` 会吃到 `stat` 的快路，语义是错的）。
- 首次启动走「关缓存 → 预热 → 全开」的保守策略：这批缓存早期和冷启动首帧 SIGSEGV 是同一件事的两面，**2026-12-06 已确认解除**（连续多次冷启动无 139，`stat` 已确认走缓存路径），但兜底逻辑先留着。

### 2. `execve` 策略注入

以前每个应用靠自己的壳脚本补参数，壳被绕过参数就丢。0.0.40 把这件事收到 exec 层，所有子进程共用一条规则，且**跨 `env -i` 生效**（加载器自己的运行参数会重新补进子进程）：

| 目标 | 注入什么 | 为什么 |
| --- | --- | --- |
| Chromium / Electron 系 | `--no-sandbox`（幂等，只补一次） | 本机内核没有 user namespace，`unshare --user` 直接 `EINVAL`，不给这个参数就 `No usable sandbox!` + SIGTRAP |
| 静态 ELF（无 `PT_INTERP`） | `HOME` / `CODEX_HOME` / `XDG_*` / `TMPDIR` / `PWD` 换成 rootfs 真实路径 | 静态程序不经过加载器，路径不翻译，给它 guest 路径只会 `ENOENT` / `EROFS` |
| 静态 ELF | `SSL_CERT_FILE` / `SSL_CERT_DIR` / `CODEX_CA_CERTIFICATE` / `REQUESTS_CA_BUNDLE` / `CURL_CA_BUNDLE` → `$NR_ROOTFS/etc/ssl/certs` | 静态链接的 TLS 栈在 Android 上找不到信任锚（`/etc/ssl/certs` 不存在），**每一个** HTTPS 请求都失败。只补证书文件真存在时才注入 |

Chromium 系按三个特征识别（任一命中即算）：同目录有 `chrome-sandbox`、可执行名在名字表里、同目录有 `chrome_100_percent.pak` 或 `resources/app.asar` 且目标是 ELF。第三条是为了 Electron 打包版（ChatGPT 桌面端、VSCode、Claude Desktop 都属于这类）。

### 3. `/sdcard` 上的 `..` 词法折叠

共享存储里 `..` 之前一律被拒（防爬出宿主根），代价是所有 `mkdir -p` / `realpath` / `cd ..` 在 `/sdcard` 上全坏。现在**在树内做词法折叠后放行，折出界（`/sdcard/../../system`）仍然拒绝**。

### 4. `env -i` 不再被 seccomp 打死

任何程序把环境清空再起子进程，此前子进程会 `Bad system call`（rc=159）。根因是加载器自己的运行参数（`NR_ROOTFS` / `NR_LD` / `NR_LIBRARY_PATH`）跟着环境一起没了，子进程绕过加载器裸跑。现在这些参数由加载器自己补回去。

### 5. GPU 驱动按 arch 选路，不按 SoC 名单

Mali 的驱动能力是按 GPU 架构代号（arch）分档的，不是按芯片型号。0.0.41 起在会话启动前先读内核 kbase 的 `GPU_ID`，再决定挂哪一份 ICD：

```text
husk-gpu-probe libvulkan_panfrost_newgen.so
→ status=ok arch=12 source=kbase authority=authoritative_arch scope=arch gpu_id=0x00000000c8700010 backend=CSF uapi=1.30 vk=skipped
```

`arch` 按 Mesa 的 `pan_arch()` 规则计算（现代 Mali 取 `(gpu_id >> 28) & 0xf`，并保留 Midgard 特例），不靠 `deviceName` 或 SoC 名单。**universal 新驱动是 Mali 默认路径；只有 kbase 权威 arch 明确 ≤9 时才选旧驱动。** `authority=authoritative_arch` **只对 arch 负责，不代表 Vulkan/EGL/Mutter 已可用**。arch ≥ 10 时会再跑一次 `husk-gpu-probe --vk ...` 作为诊断：成功记录 `kbase_newgen_vk_enumerated`，失败记录 `newgen_vk_unavailable_default_newgen`，但都不会把新版偷偷换成旧版。内核 `GET_GPUPROPS` 不可用时，Vulkan `deviceName` 只作为 `source=vk_name / authority=fallback_name` 诊断，**绝不参与 ICD 选择**；此时仍保留新版并记录 `not_authoritative_kbase_default_newgen`。探针原始输出写入 `/tmp/doro-gpu-probe.log`，Vulkan 诊断写入 `/tmp/doro-gpu-vk-probe.log`，最终选路写入 `/tmp/doro-gpu-selection.log`，记录 `reason / vk_rc / vk_reason / dep`。universal ICD 依赖随资产安装的 `libSPIRV-Tools.so`、Wayland 1.24 和 libxcb 1.17 运行库；缺依赖也会明确记 `missing_newgen_runtime_libs_default_newgen`，不会静默降级。

| 探针结果 | 用的驱动 | 说明 |
| --- | --- | --- |
| `arch >= 10` | universal 新驱动（Mesa 26.3.1，覆盖 v6–v14，含 `G925-Immortalis`） | 默认走新版；本地呈现改用宿主线性 AHB 环；`--vk` 结果只记日志，不再改变选择 |
| `arch <= 9` 且 `authority=authoritative_arch` | 现役旧驱动（FristOneRR 1.2.0） | 只有明确旧 arch 才选旧版，天玑 700–1200、G77/G78 系；本地呈现保持原直连路径 |
| 探针缺失 / 跑不起来 / 内核不可用 / `arch=-1` / 缺 universal 运行库 / universal ICD 枚举不到设备 | universal 新驱动（默认） | 不按 `deviceName` 猜档，原因写入 `doro-gpu-selection.log` |

2026-12-14 全新初始化实测（RMX3357 / MT6893 / Mali-G77）：探针读到 `arch=9`，WD 首次 attach 记录 `hostPresentNewgen=false authority=authoritative_arch waitedForProbe=true`，最终选路为 `icd=husk_panvk_guest.json reason=kbase_oldgen`、显示后端 `direct`，GNOME 成功进桌面。用户侧同日报回：v10 的天玑 8200（G610）、v11 的天玑 8300 系（G615）、整个 v12 档（G720 MC12，含天玑 9300 / 9300+ / 9400E）和整个 v13 档（G925 MC12，含天玑 9400 / 9500S）均可正常使用。当前没有成功实测样本的是 G710（v10）、G715（天玑 9200 / v11）与 v14；G710 只是尚未完成测试，不判定为跑不通。

新代 Mali（权威 `arch >= 10`）的本地呈现不再把 SurfaceView 的 BufferQueue 直接交给 guest，而是复用远程呈现已有的宿主 AHB 环：guest 写入宿主分配的线性 AHB，宿主先锁存并同步 cache，再用 GL 上传并通过 `eglSwapBuffers` 产生 Android 显示 fence。GLES3 用 `GL_UNPACK_ROW_LENGTH` 直接消费 gralloc stride，GLES2 保留逐行打包兜底；本地帧率使用设置页 `desktopFps`，桌面尺寸继续使用 `native / scaled / exact / custom` 计算值。该路径只在新代 Mali 命中，高通 Turnip、旧 Mali v9 与远程编码器的 ES2 路径不变。

旧档还会自动补 `PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1` 与 `MESA_VK_IGNORE_CONFORMANCE_WARNING=1`（与上游 panvk CI 同款）。不按 SoC 白名单猜，是因为同一颗芯片的不同机型、不同内核都可能落不同 arch，名单一定会漏。

### 6. 已知限制

下面这几条不是"以后会修"，是 Android 内核和厂商策略定死的 —— 改不了，只能绕。

- **没有 user namespace** → Chromium 系必须 `--no-sandbox`。这不是"暂时关掉"，是本机内核根本不支持。
- **glibc 静态程序在 Android 上必死**。实测本机 seccomp 拦 `rseq`(293) / `set_robust_list`(99) / `get_robust_list`(100) / `open_by_handle_at`(265) / `kcmp`(272) / `clone3`(435) / `futex_waitv`(449) / `io_uring_setup`(425)，而 glibc 启动必调前两个 → `rc=159`。动态程序没事，是因为 libc 补丁在库内部绕过了这两个调用；静态程序没有那层，而 seccomp 在内核态，加载器够不着。**要用静态程序就走 musl / Rust 路线。**
- **不是安全沙箱**。路径层保证的是"程序看到的世界自洽"，不是"不可信程序访问不到宿主"。要跑不可信代码，请用真正的虚拟化。
- 另一个进程做的挂载变化，本进程不会立即感知（见上）。

---

## 二、性能

**设备：RMX3357（天玑 / Mali-G77）。** 同一台手机、同一份 rootfs、同一个 App 沙箱，Husk 与 PRoot 轮转执行 5 轮取中位数（**2026-11-24 的对照基准**）：

| 工作量 | Husk | PRoot | Husk 相对 PRoot |
|---|---:|---:|---:|
| `stat` × 20,000 | 650 ms | 3,734 ms | **5.7×** |
| `open` + `close` × 20,000 | 1,252 ms | 8,481 ms | **6.8×** |
| `make -j4`，200 目标链接 | 5,194 ms | 24,182 ms | **4.7×** |
| 顺序写 256 MB | 1,294 ms | 1,321 ms | **1.0×** |

路径和 syscall 越密集差距越明显；顺序大块 I/O 基本持平。

**loader 自身前后**还有一组微基准，方法不同，**不和 PRoot 混算**：

| 测试项目 | 旧 loader（0.0.39 出厂） | 新 loader | 提升 | 备注 |
|---|---:|---:|---:|---|
| 绝对路径 `stat` | 19.13 µs | 3.77 µs | 5.1× | 2026-12-03，**同机未复现** |
| 绝对路径 `stat` | 23.63 µs | 13.39 µs | **1.76×** | 2026-12-06，RMX3357 复测（缓存 0 → 7） |
| 绝对路径 `stat` | 22.73 µs | 15.67 µs | **1.45×** | PLE110（SM8735 / Android 16）复测 |
| 裸 `getpid()`（对照） | 0.26 µs | 0.26 µs | 无变化 | 收益来自路径层，不是整机虚标 |

**口径**：`5.1×` 是某一轮特定构建的历史数字，2026-12-06 在同一台 RMX3357 上复现不出来，现网可复现的是 **1.76×**。不同 SoC 的 syscall 地板差一倍以上（Android 16 那台单次 syscall ≈15.7 µs，是 RMX3357 的 4 倍），缓存收益会被吃掉大半。**所以只能说"某机型上快 N 倍"，不能说"Husk 快 5 倍"。**

---

## 三、Ubuntu GNOME 桌面

- Ubuntu 24.04.4 ARM64。
- 官方 GNOME Shell 46、Mutter 46、Wayland 合成器。
- 通过 Husk 原生用户态在 Android 本地运行，不使用 PRoot，也不是虚拟机。
- 完整中文环境、Yaru 主题、Ubuntu Dock、桌面图标、窗口管理。
- Nautilus 文件管理器、GNOME 设置、终端、文本编辑器、截图工具。
- 多窗口、工作区、应用网格、桌面图标、拖放、双向剪贴板和返回手势。
- 终端支持多标签，点终端任意位置即可唤出键盘，标签栏跟随当前窗口。
- 文件传输支持 Android / Linux 双栏浏览、长按多选、复制、移动、返回上一级、前进后退、新建文件夹和刷新。
- 系统层随 APK 提供约 1.5 GB 整包镜像（Ubuntu 24.04 + GNOME 46 + 桌面应用 + 两套 GPU 驱动）。Electron 系（VSCode / Claude Desktop / ChatGPT 桌面端 / Chromium）**不在镜像内**，改由 `.lhapp` 增量分发，装与不装都不影响桌面启动。

## 四、Husk 与桥接层

LinuxHub 不是简单启动一个终端或套一层仿桌面。Android 与 glibc Ubuntu 之间缺失的系统能力，由 Husk、HuskWD 和会话桥接层逐层补齐。

### 1. Husk 原生用户态

- 不通过 PRoot 的 `ptrace` 拦截系统调用。
- 不加载第二套内核，Android 是设备上唯一的内核。
- 不要求 root、解锁 Bootloader、Magisk 或系统分区写入。
- Husk loader 建立 guest 根目录视图，加载 Ubuntu glibc 动态链接器。
- 读取 guest 自己的 `/etc/ld.so.cache`，避免误用 Android 宿主的库缓存。
- 合成 `/proc/version`、`/proc/sys/kernel/osrelease` 等视图，并让 `stat()` / `statx()` 与读取内容一致。
- 提供 guest 用户、组和进程身份视图；`su` 只放开桌面用户切换到 guest root，不涉及系统 root。
- 子进程通过 `execve` 重新进入同一加载器；参数注入、路径翻译、缓存都在这一层（见[运行时机制](#一运行时机制husk-0041)）。

### 2. Wayland / HuskWD 呈现

- GNOME Shell、Mutter 和 Linux 应用使用 Wayland。
- HuskWD 负责 Wayland 协议、窗口生命周期、缓冲导入、输入、剪贴板和呈现。
- 画面直接进入 Android SurfaceFlinger，不经过 X11 转发或远程编码。
- Xwayland 只用于仍依赖 X11 的兼容应用，不是桌面主链路。
- 支持窗口移动、缩放、叠放、工作区切换和桌面返回手势。
- 首帧可见性、Surface 尺寸变化和窗口消失后的空帧问题由呈现链统一处理。

### 3. GNOME 会话与 D-Bus

- 使用独立的 LinuxHub GNOME session mode。
- 提供私有 session D-Bus 和 system D-Bus。
- 正式包与旧测试包使用不同会话总线，避免同名抽象 socket 冲突。
- 对齐 GNOME 46 的启动流程、会话模式和桌面首帧检测。
- 修复 DING 桌面图标扩展的剪贴板与文件拖放兼容。
- 支持停止、重新启动和失败日志采集。

### 4. 应用启动与桌面项

- 渲染器不再由每个应用自己挑：会话启动时把 GPU 环境写进整棵进程树（`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`），桌面里的应用直接继承。
- `doro-gpu-run` 仍保留为入口名，但只做直通：`DORO_GPU_RUNTIME=1` 时 `exec "$@"`。
- 驱动按芯片匹配（Qualcomm → Zink / Turnip，MediaTek → Zink / PanVK），失败显式回退，不冒充硬件加速。
- Chromium / Electron 系的 `--no-sandbox` 不再由壳脚本补，而是 exec 层统一注入 —— 所以从 Dock、从文件管理器、从终端、从别的应用里拉起来，行为都一样。
- 桌面项与图标由 App 在每次会话启动时刷新（`patchApplicationLaunchers`）。
- 双击 `.deb` 由 LinuxHub 安装器接管，装完立刻刷新一次启动器。

### 5. 输入与显示桥

- 触摸、触控板、鼠标、滚轮、硬件键盘和软键盘统一进入桌面会话。
- 单指移动控制指针，点击、长按和拖拽映射为鼠标按钮。
- 支持指针捕获、手写笔作为鼠标和模拟触摸；直接触摸实现保留在代码中，但不再提供 UI 入口。
- 支持原生分辨率、缩放、精确分辨率和自定义分辨率。
- 支持最近邻、双线性过滤，以及键盘弹出时压缩显示。
- 剪贴板在 Android 与 Wayland 桌面之间双向同步。
- 桌面会话停止后清理残留进程，不把"进程还在"当成"桌面可用"。

### 6. 硬件桥

- 相机：Camera2 NDK → V4L2 / 相机会话端点。
- 麦克风：AAudio capture → PulseAudio / PipeWire。
- 音频输出：AAudio output → PulseAudio / PipeWire。
- 传感器：Android SensorManager → IIO 视图。
- 定位：Android LocationManager → gpsd / 定位端点。
- 视频：MediaCodec 解码 / 编码端点，供桌面应用和远程桌面使用。
- 电池与存储：Android 系统服务 → 桌面状态与文件视图。
- 所有硬件桥运行在 LinuxHub 的应用 UID 下，只使用用户已授予的权限，不是提权通道。

### 7. Android 原生应用窗口（能力通用）

- 在「实验室 → 原生 APK 应用」里授权 Shizuku，再进入独立选择页搜索、逐项勾选要放进抽屉的应用；默认不全选，可随时清空。
- 每个选中的应用在 GNOME 里都是独立窗口：Shizuku 创建虚拟显示器，MediaCodec 送 H.264 流，GNOME / Mutter 负责标题栏、移动、缩放和多窗口，不是把手机整屏投进来。
- 不依赖厂商的 `FEATURE_FREEFORM_WINDOW_MANAGEMENT` 或小窗白名单，只依赖 Shizuku；不 root、不解 BL、不写系统分区，因此跨机型通用。
- 默认内容区约 9:20，可自由拉宽 / 缩窄；虚拟屏跟随真实内容区，DPI 随窗口调整，画面保持比例，拉宽时不再自动旋转。
- 鼠标 / 触摸板点击、拖拽、滚轮、硬件键盘和文本输入都注入该应用自己的 display；Dock 使用真实应用图标与 Wayland `app_id`，最多同时打开 4 个窗口。
- 画面、输入、音频与剪贴板等能力均可正常使用；Android 原生应用独立窗口链路已经实机验收。

## 五、下载、联网与安装链路

| 阶段 | 实现 |
| --- | --- |
| 网络 | Android 网络接口通过 Husk 网络桥进入 Linux 用户态；guest 与宿主**共享同一个网络命名空间**，`127.0.0.1` 就是同一份回环 |
| 用户目录 | 建立标准 XDG"下载、文档、图片、音乐、视频"目录 |
| 中文目录 | GTK 文件管理器显示中文目录名称 |
| Android 共享存储 | `/storage/emulated/0` 直接绑定到用户态 |
| 路径兼容 | `/sdcard` 与 `/sdcard/Download` 可在 Ubuntu 中访问；`..` 在树内做词法折叠，折出界仍拒绝 |
| Android → Linux | Android 下载的文件可以直接在 Linux 文件管理器中打开 |
| Linux → Android | Linux 下载或生成的文件可以通过 `/sdcard` 带回 Android |
| HTTPS | 随包提供 `openssl` 与 `ca-certificates`；静态程序的信任锚由 exec 层注入 |
| 域名解析 | 修复 `/etc/hosts`、主机名和 `localhost` 解析 |
| APT 源 | 固定为 Ubuntu 24.04 `noble`，避免混入其他发行版 |
| `.deb` 安装 | 自动关联 LinuxHub 软件包安装器 |
| 安装校验 | 安装前检查 ARM64、包名、版本和系统 `apt-get` |
| 安装后处理 | 装完 `.deb` 由安装器刷新一次启动器（不再挂 APT `Post-Invoke`） |
| 第三方应用 | 安装后补 MIME 关联；GPU 参数由会话统一注入 |
| APK 升级迁移 | 按内容指纹补装新增或更新的 vendor 应用 |
| 自修复 | 初始化、升级或资产缺失时按内容指纹校验并补齐所需内容 |
| 重复校验控制 | 后续桌面启动不会重复执行已经完成的全量校验 |

`doro-fetch` 不是下载器，而是终端里的系统信息欢迎卡。本版改成适配手机窄屏的两段式显示，并增加 fastfetch 不可用时的纯文本回退。

## 六、双芯片 GPU

| 平台 | 应用渲染链 | 策略 |
| --- | --- | --- |
| 高通 Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| 天玑 Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| 呈现 | HuskWD | 两条链路直接接 Android SurfaceFlinger |
| 会话 | 共用 | 同一套 GNOME、Wayland、输入和桌面启动逻辑 |

- 两条链路只在 GPU 驱动、Vulkan ICD 与设备节点层分流。
- 上层应用不需要知道自己跑在高通还是天玑设备上。
- GPU 能力失败时显式回退，不把软件渲染冒充为硬件加速。
- Mesa 27 修复高通 AArch64 CPU 能力读取错误、SVE 非法指令导致的 `SIGILL` 和首帧超时。
- Chromium 系目前带 `--disable-gpu`（没有 ANGLE 路径，走 SwiftShader 软光栅），**Zink 可用不等于浏览器 GPU 加速可用**。

### 天玑这一档怎么选（0.0.41 新增）

天玑的驱动能力按 **GPU 架构代号（arch）** 分档，不按芯片型号。安装后由探针自动认，用户不需要选：

| GPU 架构 | 代表芯片 | 挂哪份驱动 | 用户侧状态 |
| --- | --- | --- | --- |
| v6 / v7 | Helio P60/P30、Helio G70/G80/G85 | 现役旧驱动 | 待逐机回归 |
| v9 | G77 MC9（天玑 700 系） | 现役旧驱动 | ✅ 已实机跑通 |
| v10 | G610（天玑 8200） | universal 新驱动 | ✅ 已实机跑通 |
| v10 | G710（天玑 9000S 用户报） | universal 新驱动 | 🟡 尚无成功实测样本，不判定为跑不通 |
| v11 | G615（天玑 8300 系） | **universal 新驱动** | ✅ 已实机跑通 |
| v11 | G715（天玑 9200） | **universal 新驱动** | 🟡 尚无成功实测样本 |
| v12 | G720 MC12（天玑 9300 / 9300+ / 9400E） | **universal 新驱动** | ✅ 用户确认整档可用 |
| v13 | G925 MC12（天玑 9400 / 9500S） | **universal 新驱动** | ✅ 用户确认整档可用 |
| v14 | G1-Ultra（天玑 9500 / 9500 Pro） | **universal 新驱动** | 待实机验收 |

- **天玑 Mali GPU 深度适配全网覆盖最广**：内置 universal PanVK（Mesa 26.3.1，`panvk-kbase-v26.3.1`，glibc aarch64，含 `G925-Immortalis`、xcb/xlib/wayland WSI），一份驱动覆盖 Mali arch v6–v14；v9–v13 已有实机确认样本。
- 旧驱动只覆盖到 v13 的"型号匹配"层：它没有 `G925` 这一行，会把 G925 认成 `G725`。新驱动才有真名。
- 新版驱动默认启用；只有 kbase 权威探针明确给出 `arch <= 9` 才选旧驱动。探针拿不到 arch 或 `--vk` 失败时不会偷偷换旧驱动，而是保留新版并写入明确的 `reason`，供回归判断。
- 用户侧 2026-12-14 确认：**v12 整档（G720 MC12，天玑 9300 / 9300+ / 9400E）与 v13 整档（G925 MC12，天玑 9400 / 9500S）均可正常使用**。v12 早先的小窗 139 / 白横线不再作为阻塞项；9500S 驱动侧 PanProbe 41 项全过。该结论是用户端到端反馈，实验室渲染器、帧率与 30 分钟长跑原始日志仍可后续补测。
- 当前没有成功实测样本的只剩 **G710（v10）**、**G715 / 天玑 9200（v11）** 和 **v14**；天玑 8300 系（G615 / v11）已实机跑通。G710 只是尚未完成测试，不判定为跑不通。2026-12-13 的全局 32/16 客户区对齐保持撤回，避免同时改变 Qualcomm 与 MediaTek 在 `exact / custom / scaled` 下的桌面尺寸。

## 七、USB 与局域网远程桌面

- 电脑通过浏览器直接连接手机桌面，不安装客户端。
- 支持 USB 端口转发和同一局域网访问。
- 支持 HTTPS、自签名证书和六位配对码。
- macOS 和 Windows 提供一键连接命令。
- 桌面画面进入 MediaCodec Surface，由 Android 硬件编码 H.264。
- 浏览器通过 WebCodecs 解码。
- 支持键盘、鼠标、触摸、滚轮和动态画面尺寸。
- 根据延迟和积压自动调整码率；队列拥塞时丢弃旧帧并请求关键帧。
- 支持 `drop-input-frames`，降低远程操作积压延迟。
- USB / 局域网页都可在「手机扬声器」和「电脑扬声器」之间切换；电脑端通过独立音频 WebSocket + Web Audio 播放，手机本地输出自动暂停。
- 本地桌面不依赖远程服务；关闭远程后原生会话继续运行。

## 八、初始化与覆盖升级

- 图形化配置权限、Linux 用户名和密码。
- 初始化清单 6 项（系统镜像解包 / 桌面环境与桌面应用 / 登录账户 / Claude Code CLI / 管理员权限 / GPU 线路），逐项显示完成、失败、超时及具体原因；解包项实时显示「已解包 N% · 已用 M 秒」。
- 总超时和"长时间无输出"进程看门狗。
- 安装取消或失败后保留可恢复状态。
- APK 覆盖安装保留 rootfs、用户目录和已有配置。
- 系统层只随整包镜像更新：APK 内容版本变了就重新解压一次镜像，不再逐个补包。
- 运行资源按 loader 的 SHA-256 与资产版本刷新，不要求重新初始化。
- 软链接、SUID / SGID 与合并 `/usr` 都预置在镜像里，初始化不再现场修文件权限。
- 首次初始化需要约 6 GB 可用空间（约 1.5 GB 镜像随 APK 落地 + 解压后约 4.3 GB；清空旧容器后会先释放原 rootfs）。
- **从 1.2.0 / Myth-Prometheus（201）升级必须先卸载。** 那一代包没有正式签名（release 签名到 `c8624295` 才引入），证书与 Zeus 202 / Hades 203 不同，直接覆盖会被系统拒绝（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。卸载会清掉容器数据。
- **不要自行重签。** 用 MT 管理器 / APK Editor 之类的工具重签或重打包后，内置资产可能被改写，初始化会报「内置资源校验失败：<asset>（期望 …，实际 …）」——那不是 bug，是校验在拦改过的包。官方 APK 的 sha256 与证书指纹见本节末尾。

## 九、Android 控制台与界面

- LinuxHub 首页仪表盘：Ubuntu 版本、用户、设备、架构、GPU 线路、内存 / 存储 / 网络 / 桌面状态、分辨率、运行时间、远程连接人数。
- 首页直接进入终端、桌面、文件传输、USB 远程、局域网远程和关于页。
- 液态玻璃视觉、局部玻璃工具栏和透明 LinuxHub 标识。
- 桌面服务使用前台通知，可直接强制停止。
- 支持画中画、全屏、横竖屏和挖孔区域。
- 支持保持屏幕常亮；每 120 秒刷新一次 Android 用户活动，避免两三分多钟自动熄屏。

## 十、输入与显示设置

- 原生分辨率、缩放、精确分辨率和自定义分辨率。
- 最近邻、双线性过滤；键盘弹出时压缩显示。
- 触摸板、模拟触摸；指针速度、指针捕获和捕获方向转换。直接触摸仅保留代码，不再提供 UI 入口。
- 手写笔作为鼠标；硬件键盘兼容、扫描码、DeX Meta 键和字符输入。
- 剪贴板同步；上滑、下滑和返回键动作配置。

## 十一、稳定性修复

- 高通厂商 GID 组名缺失时自动补 `/etc/group`；修复 `su` 后 `groups: cannot find name` 长串报错。
- 修复首帧超时和 GNOME 窗口不可见。
- 修复窗口消失、尺寸变化后只提交空帧导致的黑屏。
- 修复光标旧位置未并进 damage 导致的残影。
- 修复桌面停止后残留进程。
- 修复初始化看门狗"最近活动"时间不更新。
- 修复应用启动环境和共享库冲突。
- 修复 `/sdcard` 上 `mkdir -p` / `realpath` / `cd ..` 全坏（`..` 词法折叠）。
- 修复 `env -i` 子进程 `Bad system call`（rc=159）。
- Rust `linuxhub-sessiond` 负责启动计划、环境检查、helper 编排和会话重启。
- Release 构建强制校验随包 loader 与运行资产，避免误打包旧版本。

## 十二、版本与发布

- 显示名 `LinuxHub`，桌面家族 `Myth`，版本名 `Myth-Hades`
- 包名 `com.linuxhub.myth`，versionCode `203`，仅 ARM64
- APK Signature Scheme v3 签名，安装包 1,957,430,258 B
- APK SHA-256：`e80fc50a9ee224433244bb0226b460ce87451fd37ed6d5c92b1f8376d4dbbc09`
- 通过 GitHub Releases 直接分发，不上 Google Play

```text
Husk 运行时          0.0.41（资产修订 husk-runtime-pathfast-20261214）
Husk loader SHA-256  91711f0b3c1182303a64f65f4afa8c656acfa6e4e277a764fce11101e031ed6f
                     与 APK 内 assets/husk/arm64-v8a/libld.so 同值
Husk libc   SHA-256  49a8d4150510a263f572eb689b7e642253d9baafe38bb03b04c989e307ee8d45
                     与 APK 内 assets/husk/arm64-v8a/libc.so.6 同值
```

运行时资产的对应关系以 [Husk Releases](https://github.com/xishanp/Husk/releases/tag/v0.0.41) 的 `SHA256SUMS` 为准。

## 技术架构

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

## 快速开始

1. 从 [Releases](https://github.com/xishanp/Linuxhub/releases) 下载 ARM64 APK。
2. 安装并按引导授予文件、通知、相机、定位等所需权限。
3. 创建 Ubuntu 用户名和密码。
4. 保持 LinuxHub 在前台，等待离线初始化完成。
5. 从首页进入 GNOME 桌面、终端或文件传输。
6. 需要时再打开 USB / 局域网远程桌面。

> [!NOTE]
> 首次初始化会展开 Ubuntu、GNOME 和桌面应用，具体耗时取决于设备存储与 CPU。请预留至少 6 GB 可用空间。

## 兼容性

| 项目 | 说明 |
| --- | --- |
| Android | API 28 / Android 9 及以上 |
| CPU | ARM64 / aarch64；Husk loader 只支持这一 ABI |
| Root / Bootloader | 不要求 root、不解 BL、不需要 Magisk |
| Husk 目录权限 | 应用私有目录必须可写且可执行；`noexec` 或权限不足会导致无法启动 |
| Husk seccomp / SELinux | 厂商 `untrusted_app` 策略需允许 `execve`、`clone`、`open*` 直达内核 |
| Husk 内核参考 | Android 13 / kernel 4.19 / 4 KiB 页已验证；16 KiB、64 KiB 页按真机兼容为准（未验证） |
| 静态程序 | 非 glibc 静态 ELF 可用（bionic 静态程序已真机实测；musl / Rust 同类路线）；**glibc 静态程序在 Android seccomp 下不可用（rc=159）** |
| 桌面 | 官方 GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno / Mali 两条驱动链；天玑默认 universal 新驱动，仅权威 arch≤9 选旧驱动；已有实机数据的档位全部确认可进入 GNOME 桌面，逐档证据见 [GPU 兼容矩阵](docs/gpu-compat-matrix.md) |
| Android 应用窗口 | 需安装并授权 Shizuku；不 root、不解 BL，不依赖系统自由窗口特性 |
| 远程桌面 | USB 或同一局域网 |
| 浏览器 | Chrome / Edge 109+ 等支持 WebCodecs 的浏览器 |
| 存储 | 应用私有 rootfs + Android 共享存储绑定 |

### GPU 实机状态（2026-12-14）

| 状态 | 档位 |
| --- | --- |
| ✅ 已确认可进入桌面 | Adreno 825、Adreno 830v1；Mali-G77 MC9（v9）；Mali-G610（天玑 8200 / v10）；Mali-G615（天玑 8300 系 / v11）；Mali-G720 MC12（v12 整档：天玑 9300 / 9300+ / 9400E）；Mali-G925 MC12（v13 整档：天玑 9400 / 9500S） |
| 🟡 尚无成功实机数据，保持 UNKNOWN | Mali-G710（v10）、Mali-G715（天玑 9200 / v11）、Mali v14 |

“已确认”指用户实机端到端进入 GNOME 桌面并可正常使用；六台阶原始日志没采齐的格子仍写 UNKNOWN / 🟡，两个方面分开记。**没有任何成功数据不等于已经判定跑不通。**

**参考机（已实测，都能起 GNOME 46 + Wayland）**：RMX3357（天玑 / Mali-G77，kernel 4.19，4 KiB 页）、PLE110（SM8735 / Android 16）、iQOO Neo 11（骁龙 8 至尊 / Oryon 1 2+6 @4.32GHz，Adreno 830v1，kernel 6.6.127-android15，f2fs，3168×1440，4 KiB 页）、vivo S20（V2429A / 第三代骁龙 7，Adreno，Android 16，12 GB / 512 GB），以及天玑 8200（G610 / v10）、天玑 8300 系（G615 / v11）、v12 整档（G720 MC12）和 v13 整档（G925 MC12）的用户实机。

> 页大小是厂商内核的编译选项（`CONFIG_ARM64_PAGE_SHIFT`），不是 SoC 属性 —— 这台骁龙 8 至尊的出厂内核版本串就是 `…-4k`，不是被应用强制成 4 KiB。16 KiB / 64 KiB 的机器仍按上表按真机兼容为准。

## 本版口径

- 本地桌面在手机上原生运行，不经过远程串流；远程桌面只是可选入口。
- 效率口径按机型写：可复现的是"同一台机上 `stat` 相对 PRoot 快数倍"，不写无条件的绝对倍数。
- 桌面主链路是 Wayland + HuskWD，Xwayland 只服务兼容应用。
- 不要求 root、不解 BL、不使用虚拟机。
- 双芯片 GPU 共用同一套桌面与呈现接口。
- Android 应用窗口走 Shizuku + 虚拟显示，不把 ROM 自由窗口白名单当成前提。
- 硬件能力只使用 Android 已授予 LinuxHub 的权限。
- 性能数字必须带机型：可复现的是"某机型上 1.45×～1.76×"，不是"快 5 倍"。
- 这是用户态运行环境，不是安全沙箱。

## 更多文档

- [技术架构](ARCHITECTURE.md)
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
  <strong>LinuxHub · Myth-Hades</strong><br>
  <sub>Android ARM64 上的原生 Ubuntu GNOME 桌面。</sub>
</p>
