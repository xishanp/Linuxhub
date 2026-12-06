<h1 align="center">LinuxHub</h1>

<p align="center">
  <strong>在 Android ARM64 手机上运行完整 Ubuntu GNOME 工作站。</strong>
</p>

<p align="center">
  Ubuntu 24.04.4 · GNOME 46 · Husk · HuskWD · Adreno / Mali · USB / 局域网远程桌面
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
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-zeus"><img alt="Release: Myth-Zeus" src="https://img.shields.io/badge/release-Myth--Zeus-7C3AED?style=flat-square"></a>
  <img alt="versionCode 202" src="https://img.shields.io/badge/versionCode-202-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk + HuskWD" src="https://img.shields.io/badge/Runtime-Husk%20%2B%20HuskWD-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <sub>无需 Root · Husk 原生用户态 · Android 本地运行 · 官方 GNOME 桌面</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 在 Android 手机上运行 Ubuntu 24.04 GNOME 46 桌面" width="100%">
</p>

---

## LinuxHub 2.0 · Myth-Zeus

> **在 Android ARM64 手机上原生运行完整 Ubuntu GNOME 桌面，同时提供双芯片 GPU、Husk 用户态、Wayland 直连呈现、硬件接入、USB / 局域网远程桌面和离线初始化。**

LinuxHub 2.0 是面向 Android ARM64 设备的正式版本。桌面、应用、终端和文件都在手机本地运行，直接跑在 Android 内核之上；远程桌面只是可选能力。

> 用 Agent 翻这个仓库的话：动手前先看 [`AGENTS.md`](AGENTS.md) —— 定位、红线、仓库地图、阅读顺序都在那儿。

| 发布信息 | 当前值 |
| --- | --- |
| 桌面家族 | `Myth` |
| 版本名 | `Myth-Zeus` |
| 显示名 | `LinuxHub` |
| applicationId | `com.linuxhub.myth` |
| versionCode | `202` |
| 系统 | Android 9 / API 28 及以上 |
| 架构 | ARM64 |
| 桌面 | 官方 GNOME Shell 46 / Mutter 46 / Wayland |
| 运行时 | Husk 0.0.40 + Ubuntu 24.04.4 ARM64 + HuskWD |
| GPU | 高通 Adreno Zink / Turnip，天玑 Mali Zink / PanVK |
| 分发 | [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-zeus) |

### 性能对比

**设备：RMX3357（天玑 1200 / Mali-G77）。** 同一台手机、同一份 rootfs、同一个 App 沙箱，三个运行器轮转执行 5 轮，取中位数：

| 工作量 | Husk | PRoot | Husk 相对 PRoot |
|---|---:|---:|---:|
| `stat` × 20,000 | 650 ms | 3,734 ms | **5.7×** |
| `open` + `close` × 20,000 | 1,252 ms | 8,481 ms | **6.8×** |
| `make -j4`，200 目标链接 | 5,194 ms | 24,182 ms | **4.7×** |
| 顺序写 256 MB | 1,294 ms | 1,321 ms | **1.0×** |

路径和 syscall 越密集，差距越明显；顺序大块 I/O 基本持平。

上表是 **11-24 的对照基准**。12-03 又做了一轮 **loader 自身前后**的微基准，这一组**不和 PRoot 混算**（方法不同，拼在一起就是错的）：

| 测试项目 | 旧 loader `8ac037f4`（0.0.39 出厂） | 基准 loader `59773c63`（未出厂） | 提升 |
|---|---:|---:|---:|
| 绝对路径 `stat` | 19.13 µs | **3.77 µs** | **5.1×** |
| 相对路径 `stat` | 21.23 µs | **3.82 µs** | **5.6×** |
| 裸 `getpid()`（对照组） | 0.26 µs | 0.26 µs | 无变化 |

`getpid()` 没变，说明收益来自路径层本身，不是整机被虚标。

**换机型结果不同，这组倍数是设备限定的：**

| 设备 | 无缓存 | 有缓存 | 提升 |
|---|---:|---:|---:|
| RMX3357（Android 13） | 19.13 µs | 3.77 µs | 5.1× |
| PLE110（SM8735 / Android 16） | 22.73 µs | 15.67 µs | **1.45×** |

Android 16 那台的单次 syscall 地板约 15.7 µs，是 RMX3357 的 4 倍，缓存收益被吃掉大半。**所以只能写"某机型上 5.1 倍"，不能写"Husk 快 5 倍"。**这批缓存早期与冷启动首帧 SIGSEGV 是同一件事的两面，**2026-12-06 已确认解除**（连续 3 次冷启动无 139，`stat` 走缓存路径）。目前仍保留「首次启动关缓存、预热完成后全开」作为保守兜底——细节见 [路径层性能记录](docs/performance/path-shim.md)。

## 一、完整 Ubuntu GNOME 桌面

- Ubuntu 24.04.4 ARM64。
- 官方 GNOME Shell 46、Mutter 46、Wayland 合成器。
- 通过 Husk 原生用户态在 Android 本地运行，不使用 PRoot，也不是虚拟机。
- 完整中文环境、Yaru 主题、Ubuntu Dock、桌面图标、窗口管理。
- Nautilus 文件管理器、GNOME 设置、终端、文本编辑器、截图工具。
- 多窗口、工作区、应用网格、桌面图标、拖放、双向剪贴板和返回手势。
- 终端支持多标签，点终端任意位置即可唤出键盘，标签栏跟随当前窗口。
- 文件传输支持 Android / Linux 双栏浏览、长按多选、复制、移动、返回上一级、前进后退、新建文件夹和刷新。
- 系统层随 APK 提供 1.5 GB 整包镜像（Ubuntu 24.04 + GNOME 46 + 37 个桌面应用 + 两套 GPU 驱动；Electron 系如 VSCode / Claude Desktop / Chromium 已不在镜像内，改由 `.lhapp` 分发），首次初始化解压一次即完成，装机阶段不执行任何 `dpkg`。

## 二、Husk 与桥接层

LinuxHub 不是简单启动一个终端或套一层仿桌面。Android 与 glibc Ubuntu 之间缺失的系统能力，由 Husk、HuskWD 和会话桥接层逐层补齐。

### 1. Husk 原生用户态

- 不通过 PRoot 的 `ptrace` 拦截系统调用。
- 不加载第二套内核，Android 是设备上唯一的内核。
- 不要求 root、解锁 Bootloader、Magisk 或系统分区写入。
- Husk loader 建立 guest 根目录视图，加载 Ubuntu glibc 动态链接器。
- 读取 guest 自己的 `/etc/ld.so.cache`，避免误用 Android 宿主的库缓存。
- 合成 `/proc/version`、`/proc/sys/kernel/osrelease` 等视图，并让 `stat()` / `statx()` 与读取内容一致。
- 提供 guest 用户、组和进程身份视图；`su` 只放开桌面用户切换到 guest root，不涉及系统 root。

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

- 渲染器不再由每个应用自己挑：会话启动时把 GPU 环境写进整棵进程树
  （`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`），桌面里的应用直接继承。
- `doro-gpu-run` 仍保留为入口名，但只做直通：`DORO_GPU_RUNTIME=1` 时 `exec "$@"`。
- 驱动按芯片匹配（Qualcomm → Zink / Turnip，MediaTek → Zink / PanVK），失败显式回退，不冒充硬件加速。
- 桌面项与图标由 App 在每次会话启动时刷新（`patchApplicationLaunchers`）。
- 双击 `.deb` 由 LinuxHub 安装器接管，装完立刻刷新一次启动器。

### 5. 输入与显示桥

- 触摸、触控板、鼠标、滚轮、硬件键盘和软键盘统一进入桌面会话。
- 单指移动控制指针，点击、长按和拖拽映射为鼠标按钮。
- 支持指针捕获、手写笔作为鼠标、直接触摸和模拟触摸。
- 支持原生分辨率、缩放、精确分辨率和自定义分辨率。
- 支持最近邻、双线性过滤，以及键盘弹出时压缩显示。
- 剪贴板在 Android 与 Wayland 桌面之间双向同步。
- 桌面会话停止后清理残留进程，不把“进程还在”当成“桌面可用”。

### 6. 硬件桥

- 相机：Camera2 NDK → V4L2 / 相机会话端点。
- 麦克风：AAudio capture → PulseAudio / PipeWire。
- 音频输出：AAudio output → PulseAudio / PipeWire。
- 传感器：Android SensorManager → IIO 视图。
- 定位：Android LocationManager → gpsd / 定位端点。
- 视频：MediaCodec 解码 / 编码端点，供桌面应用和远程桌面使用。
- 电池与存储：Android 系统服务 → 桌面状态与文件视图。
- 所有硬件桥运行在 LinuxHub 的应用 UID 下，只使用用户已授予的权限，不是提权通道。

## 三、下载、联网与安装链路

这次把下载后“能落盘、能找到、能打开、能安装”的整条链路接通了。

| 阶段 | 实现 |
| --- | --- |
| 网络 | Android 网络接口通过 Husk 网络桥进入 Linux 用户态 |
| 用户目录 | 建立标准 XDG“下载、文档、图片、音乐、视频”目录 |
| 中文目录 | GTK 文件管理器显示中文目录名称 |
| Android 共享存储 | `/storage/emulated/0` 直接绑定到用户态 |
| 路径兼容 | `/sdcard` 和 `/sdcard/Download` 可在 Ubuntu 中访问 |
| Android → Linux | Android 下载的文件可以直接在 Linux 文件管理器中打开 |
| Linux → Android | Linux 下载或生成的文件可以通过 `/sdcard` 带回 Android |
| HTTPS | 随包提供 `openssl` 与 `ca-certificates`，自动生成 CA 信任库 |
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

## 四、双芯片 GPU

| 平台 | 应用渲染链 | 本版策略 |
| --- | --- | --- |
| 高通 Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| 天玑 Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| 呈现 | HuskWD | 两条链路直接接 Android SurfaceFlinger |
| 会话 | 共用 | 同一套 GNOME、Wayland、输入和桌面启动逻辑 |

- 两条链路只在 GPU 驱动、Vulkan ICD 与设备节点层分流。
- 上层应用不需要知道自己跑在高通还是天玑设备上。
- GPU 能力失败时显式回退，不把软件渲染冒充为硬件加速。
- Mesa 27 修复高通 AArch64 CPU 能力读取错误、SVE 非法指令导致的 `SIGILL` 和首帧超时。

## 五、USB 与局域网远程桌面

- 电脑通过浏览器直接连接手机桌面，不安装客户端。
- 支持 USB 端口转发和同一局域网访问。
- 支持 HTTPS、自签名证书和六位配对码。
- macOS 和 Windows 提供一键连接命令。
- 桌面画面进入 MediaCodec Surface，由 Android 硬件编码 H.264。
- 浏览器通过 WebCodecs 解码。
- 支持键盘、鼠标、触摸、滚轮和动态画面尺寸。
- 根据延迟和积压自动调整码率。
- 队列拥塞时丢弃旧帧并请求关键帧。
- 支持 `drop-input-frames`，降低远程操作积压延迟。
- 本地桌面不依赖远程服务；关闭远程后原生会话继续运行。

## 六、初始化与覆盖升级

- 图形化配置权限、Linux 用户名和密码。
- 初始化清单 5 项（系统镜像解包 / 桌面环境 / 登录账户 / 管理员权限 / GPU 线路），逐项显示完成、失败、超时及具体原因；解包项实时显示「已解包 N% · 已用 M 秒」。
- 总超时和“长时间无输出”进程看门狗。
- 安装取消或失败后保留可恢复状态。
- APK 覆盖安装保留 rootfs、用户目录和已有配置。
- 系统层只随整包镜像更新：APK 内容版本变了就重新解压一次镜像，不再逐个补包。
- 运行资源按 APK 内容版本刷新，不要求重新初始化。
- 软链接、SUID / SGID 与合并 `/usr` 都预置在镜像里，初始化不再现场修文件权限。
- 修复旧版本残留的过时组件。
- 首次初始化需要约 6 GB 可用空间（1.5 GB 镜像随 APK 落地 + 解压后约 4.3 GB；清空旧容器后会先释放原 rootfs）。

## 七、Android 控制台与界面

- 新的 LinuxHub 首页仪表盘。
- 显示 Ubuntu 版本、用户、设备、架构和 GPU 线路。
- 实时显示内存、存储、网络和桌面状态。
- 显示桌面分辨率、运行时间和远程连接人数。
- 首页直接进入终端、桌面、文件传输、USB 远程、局域网远程和关于页。
- 液态玻璃视觉、局部玻璃工具栏和透明 LinuxHub 标识。
- 桌面服务使用前台通知，可直接强制停止。
- 支持画中画、全屏、横竖屏和挖孔区域。
- 支持保持屏幕常亮。
- 每 120 秒刷新一次 Android 用户活动，避免两三分多钟自动熄屏。

## 八、输入与显示设置

- 原生分辨率、缩放、精确分辨率和自定义分辨率。
- 最近邻、双线性过滤。
- 键盘弹出时压缩显示。
- 触摸板、模拟触摸、直接触摸。
- 指针速度、指针捕获和捕获方向转换。
- 手写笔作为鼠标。
- 硬件键盘兼容、扫描码、DeX Meta 键和字符输入。
- 剪贴板同步。
- 上滑、下滑和返回键动作配置。

## 九、稳定性修复

- 高通厂商 GID 组名缺失时自动补 `/etc/group`。
- 修复 `su` 后 `groups: cannot find name` 长串报错。
- 修复首帧超时和 GNOME 窗口不可见。
- 修复窗口消失、尺寸变化后只提交空帧导致的黑屏。
- 修复光标旧位置未并进 damage 导致的残影。
- 修复桌面停止后残留进程。
- 修复初始化看门狗“最近活动”时间不更新。
- 修复应用启动环境和共享库冲突。
- Rust `linuxhub-sessiond` 负责启动计划、环境检查、helper 编排和会话重启。
- Release 构建强制校验随包 loader 与运行资产，避免误打包旧版本。

## 十、版本与发布

- 显示名：`LinuxHub`
- GNOME 桌面家族：`Myth`
- 版本名：`Myth-Zeus`
- 包名：`com.linuxhub.myth`
- versionCode：`202`
- 仅 ARM64
- APK Signature Scheme v3 签名
- 安装包约 1.8 GB
- 通过 GitHub Releases 直接分发，不上 Google Play

当前发布文件：`LinuxHub-Myth-Zeus.apk`

```text
APK SHA-256: 914be019b60d7f0a77523e09f300b5262b85df296427bf0897365e88e66e594b（GitHub Releases 现有包）
证书 SHA-256: c3e84fdc41925dfedaeea114bb9e3acea7205dae45b02428d06696d1fa90fbe4
Husk loader SHA-256: 553be72ae841854ceefd5dff8058cc7b0cc285d4d791fba445400343703a2f31（0.0.40 出厂，与仓库资产 libld.so 同值）
```

## 技术架构

```mermaid
flowchart TB
    Android[Android 控制台 / 输入 / 音频 / 存储]
    Surface[Android SurfaceFlinger]
    Husk[Husk 原生 glibc 用户态]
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
| Husk 内核参考 | Android 13 / kernel 4.19.191 / 4 KiB 页；16 KiB、64 KiB 页按真机兼容为准 |
| 桌面 | 官方 GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno、Mali，失败自动回退 llvmpipe |
| 远程桌面 | USB 或同一局域网 |
| 浏览器 | Chrome / Edge 109+ 等支持 WebCodecs 的浏览器 |
| 存储 | 应用私有 rootfs + Android 共享存储绑定 |

## 本版口径

- 本地桌面是原生运行，不是远程串流；远程桌面只是可选入口。
- 桌面主链路是 Wayland + HuskWD，Xwayland 只服务兼容应用。
- 不要求 root、不解 BL、不使用虚拟机。
- 双芯片 GPU 共用同一套桌面与呈现接口。
- 硬件能力只使用 Android 已授予 LinuxHub 的权限。

## 更多文档

- [技术架构](ARCHITECTURE.md)
- [路径层性能记录](docs/performance/path-shim.md)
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
  <strong>LinuxHub · Myth-Zeus</strong><br>
  <sub>Android ARM64 上的原生 Ubuntu GNOME 桌面。</sub>
</p>
