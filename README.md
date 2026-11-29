<h1 align="center">Husk</h1>

<p align="center">
  <strong>Android 上的原生 Linux 工作区。</strong><br>
  在 Android 内核上直接运行 glibc Linux 用户态，不使用 PRoot，也不是第二台虚拟机。
</p>

<p align="center">
  <img alt="Runtime: Husk" src="https://img.shields.io/badge/runtime-Husk-111827?style=flat-square">
  <img alt="Userland: glibc" src="https://img.shields.io/badge/userland-glibc-0F766E?style=flat-square">
  <img alt="Ubuntu 24.04" src="https://img.shields.io/badge/Ubuntu-24.04-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="PanVK / Zink" src="https://img.shields.io/badge/GPU-PanVK%20%2F%20Zink-7C3AED?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <a href="ARCHITECTURE.md">技术架构</a> ·
  <a href="CHANGELOG.md">更新记录</a> ·
  <a href="CONTRIBUTING.md">参与贡献</a> ·
  <a href="SECURITY.md">安全策略</a>
</p>

---

## Husk 是什么

Husk 是一套面向 Android ARM64 设备的 Linux 运行环境。它把 Ubuntu 的 glibc 用户态、GNOME 桌面和 Linux 应用直接接到 Android 内核与设备能力上：

- **不是 PRoot**：不靠 `ptrace` 拦截系统调用，也不伪造 root 身份。
- **不是虚拟机**：没有第二套内核，Android 仍然是唯一的设备内核。
- **不是软件模拟整台手机**：相机、麦克风、传感器和定位由 Android 授权后，通过同 UID 硬件端点接入。
- **不是只跑终端**：目标是完整的 GNOME 工作区，同时保留 Android 侧的控制、权限与系统服务。

当前产品桌面使用 GNOME 46 + X11 显示链。Wayland、ScreenCast 和零拷贝呈现属于后续阶段，尚未冒充当前能力。

## 为什么改成 Husk

旧 PRoot 路线依赖系统调用拦截、路径重写、假 UID/GID 以及 Android 共享内存兼容层。它能工作，但启动路径更长、故障面更大，也很难让性能与硬件能力成为稳定契约。

Husk 把边界收窄成三件事：

1. **Linux 用户态**：文件系统、动态链接器、libc、桌面和应用。
2. **图形契约**：设备 GPU 驱动、Vulkan/OpenGL、主机窗口与帧呈现。
3. **硬件契约**：Android 权限模型内的 Camera2、AAudio、传感器、GNSS 与媒体编解码。

状态必须来自真实文件、socket、进程和系统视图；只有“接口写好了”不能算“能力可用”。

## 架构

```mermaid
flowchart TB
    App[LinuxHub / Husk 控制面]
    Kernel[Android 内核]
    X11[宿主 X11 显示与输入]
    Surface[Android Surface]
    Userland[Ubuntu glibc 用户态]
    Desktop[GNOME Shell 46 / Mutter 46 X11]
    LinuxApps[Linux 应用]
    GPU[PanVK / Zink 或其他设备路线]
    Bridges[同 UID 硬件端点]
    Camera[Camera2 → V4L2 façade]
    Audio[AAudio → PulseAudio / PipeWire]
    Sensors[ASensor → IIO views]
    GNSS[Android Location → gpsd]

    App --> Userland
    App --> X11
    Kernel --> Userland
    Userland --> Desktop
    Userland --> LinuxApps
    Desktop --> GPU
    LinuxApps --> GPU
    Desktop --> X11 --> Surface
    App --> Bridges
    Bridges --> Camera
    Bridges --> Audio
    Bridges --> Sensors
    Bridges --> GNSS
    Camera --> Userland
    Audio --> Userland
    Sensors --> Userland
    GNSS --> Userland
```

### 1. Linux 用户态

- Ubuntu 24.04 ARM64 rootfs 与 glibc 用户态。
- Husk loader 负责根目录隔离、动态链接器启动和宿主路径映射。
- Android 共享存储以真实目录和受控路径进入 guest。
- 桌面会话、终端和命令执行使用同一套运行入口。

### 2. 图形链

- Mali 真机路线：`kbase → PanVK → Zink`。
- GNOME Shell、GTK 和 Linux 应用按当前已验证的 renderer 策略启动。
- 图形能力失败时显式回退，不允许静默把 `llvmpipe` 当成 GPU 加速。
- 当前 X11 呈现和窗口读回仍是主要性能瓶颈；这属于已量化的产品边界，不用“看起来更快”代替数据。

### 3. 硬件接口

| 能力 | Android 来源 | Linux 出口 | 当前口径 |
| --- | --- | --- | --- |
| 相机 | Camera2 NDK | `/dev/videoN`、`/run/husk/camera.sock` | Camera2/V4L2 真实取帧已验证；桌面应用经 PipeWire/WirePlumber 枚举仍需最终复验 |
| 麦克风 | AAudio capture | `/run/husk/audio-in.sock` | 真实 PCM 已验证 |
| 音频输出 | AAudio output | `/run/husk/audio-out.sock` | 长时播放已验证；延迟受厂商低延迟策略限制 |
| 传感器 | `ASensorManager` | `/sys/class/iio`、`/sys/bus/iio`、`/sys/subsystem/iio` | 五类默认传感器与 IIO 视图已验证 |
| 定位 | Android `LocationManager` | `/run/husk/gps.sock`、标准 gpsd JSON | 最后位置已验证；连续 GNSS 未验证 |
| 视频解码 | MediaCodec | `/run/husk/video.sock` | 解码桥已有真机证据，产品入口按设备状态启用 |
| 视频编码 | MediaCodec | `/run/husk/encoder.sock` | 编码桥已有真机证据，产品入口按设备状态启用 |
| USB Host | Android USB API | 需要最小 Java 回调桥 | 未完整映射 |
| 蓝牙 | Android Bluetooth API | 需要最小 Java 回调桥 | 未完整映射 |
| NFC / 指纹 | Android API | 不映射 | 当前明确不做 |
| 桌面媒体服务 | PipeWire + WirePlumber | GStreamer / Snapshot 标准链路 | 配置已进入应用资产，最终桌面枚举与实拍必须继续留证 |

硬件桥运行在应用自己的 UID 下，只能使用用户已经授予该应用的权限。它不是提权通道，也不是恶意代码沙箱。

## 桌面与媒体

- GNOME Shell 46、Mutter 46、GDM 兼容层、D-Bus 会话与系统总线。
- PipeWire 与 WirePlumber 作为桌面会话的正式媒体服务入口。
- Snapshot 等 GNOME 应用走标准链路：`GStreamer → PipeWire → WirePlumber → spa.v4l2`。
- 相机应用能否使用，以真实 `Video/Source` 节点和实际画面为准，不以原始 `camera.sock` 探针代替。

## 当前完成边界

已验证的能力和未完成项必须分开看：

- **已验证**：Husk 用户态启动、GNOME X11 桌面、Mali PanVK/Zink、终端与命令执行、Camera2/V4L2 原始取帧、AAudio 输入输出、IIO 传感器、最后位置 gpsd。
- **需要继续复验**：桌面 PipeWire/WirePlumber 对相机的枚举、GNOME Snapshot 实拍、主页硬件状态与真机截图。
- **明确限制**：X11 呈现/读回性能、Wayland/ScreenCast 零拷贝、连续 GNSS、完整 USB Host、蓝牙回调、NFC、指纹。
- **禁止替代**：编译成功不等于运行成功；socket 探针不等于 GUI 应用可用；单台设备通过不等于跨设备兼容。

## 构建

环境要求：

- Android SDK / NDK；按 `local.properties` 和项目 Gradle 配置为准。
- ARM64 Android 设备，Android 9 / API 28 及以上。
- JDK 17。

```sh
sh ./gradlew :app:testDebugUnitTest
sh ./gradlew :app:assembleDebug
```

正式发布 APK 必须按仓库根目录 [AGENTS.md](AGENTS.md) 的强制原生 Xlorie 构建规则执行，不能在打包、安装或分发时绕过。

测试宿主包名带 `.husk` 后缀；正式包为 `com.linuxhub.myth`。两者数据目录与权限状态必须分开看。

## 目录

| 路径 | 内容 |
| --- | --- |
| `app/` | Android 控制面、Compose 界面、桌面与硬件会话 |
| `rust/linuxhub-sessiond/` | GNOME 会话、媒体服务与生命周期控制 |
| `runtime/` | GNOME 源码锁与运行资源研究 |
| `tools/` | 离线资源、图标、设备测试与发布工具 |
| `docs/research/` | 被 git 忽略的研究与进度总账 |

进度总账：`docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md`。该文件不会进入 git，因此跨会话工作必须以磁盘文件和当前证据为准。

## 安全与许可

Husk 不是恶意代码隔离方案。Linux 用户态与 Android 共享同一个内核，必须只运行可信软件。

LinuxHub / Husk 以 [GNU General Public License v3.0](LICENSE) 发布。Ubuntu、GNOME、Mutter、Mesa、PanVK、PipeWire、WirePlumber 及其他组件分别遵循其原始许可证与版权声明。

---

<p align="center">
  <strong>Husk</strong><br>
  <sub>Linux on Android, without pretending Android is a PC emulator.</sub>
</p>
