# 396 · Chromium 修复 loader 覆盖安装验证（PLE110）· 2026-12-06

真机：OPPO PLE110（高通 Adreno/KGSL），设备序列号 `3B6585005LE00000`。
包名 `com.linuxhub.myth`，`versionCode 202`，覆盖安装同签名 Release APK。

## 一、修复

Husk 仓库 `0813937` 修复 fake-root `access()` 的 fd 编号复用竞态：

- 父目录 X 权限检查不再二次反查可能被并发复用的最终 fd；
- 改为按规范化 guest 路径逐级 `resolve_final()`，每级立即 `fstat`；
- 保留 chroot symlink / `..` 边界语义，无 Chromium 特判。

固定 loader：

```text
sha256 553be72ae841854ceefd5dff8058cc7b0cc285d4d791fba445400343703a2f31
```

LinuxHub `c80b3894` 把该 loader 写入 APK 资产，并同步 `HuskRuntime.LOADER_SHA256`。
解包 APK 内的 `assets/husk/arm64-v8a/libld.so` 复核，hash 与上述值一致。

本次候选 APK：

```text
file   app/build/outputs/apk/release/app-release.apk
sha256 35013fcd39f327a421ba6be6e9870dd55b7ed6365c6633ab61180a67f1ca882f
```

## 二、构建与安装

```text
sh gradlew :app:testDebugUnitTest :app:assembleRelease  PASS
HuskHardwareAssetsTest                                PASS
adb install -r app-release.apk                        Success
```

App 自己写出的运行时冻结清单：

```text
assets=husk-runtime-chromium-access-race-20261206
```

说明覆盖安装后，新会话拿到的不是旧 loader。

## 三、默认 exec-policy 连续验证

Chromium 版本：

```text
Chromium 150.0.7871.100 built on Debian GNU/Linux 12 (bookworm)
```

命令没有手写 `--no-sandbox`，没有关闭 exec-policy。连续 5 次 headless：

```text
RUN=1 RC=0 DOM=1
RUN=2 RC=0 DOM=1
RUN=3 RC=0 DOM=1
RUN=4 RC=0 DOM=1
RUN=5 RC=0 DOM=1
PASS_RUNS=5/5 FAIL_RUNS=0
```

实际 `/proc/<pid>/cmdline` 自动包含：

```text
--no-sandbox
--in-process-gpu
--password-store=basic
--ozone-platform=wayland
--disable-gpu
--enable-features=NetworkServiceInProcess2
```

## 四、真实 Wayland 窗口与页面脚本

本地 HTML 的脚本把标题和正文改成中文，DevTools target 最终读到：

```text
TARGET page file:///tmp/chromium-installed-wayland.html 'Chromium installed OK 中文'
```

截图 `chromium-wayland-window.png` 里可见真实 GNOME 桌面上正在运行的 Chromium 窗口，
页面正文为 `DOM installed OK 中文`。这证明窗口、页面 DOM、JS、中文字体链均已走通。

测试期间发现 Android 系统的“检测到 LinuxHub 获取无障碍权限”确认框会挡住会话启动；
确认“保持开启”后恢复正常。这是 Android 系统模态框，不是应用页面，也不是 Chromium 故障。
其余排障与验收全部通过 `adb`、`scripts/guest-exec.sh`、`/proc`、DevTools 和日志完成，
没有用虚拟 UI 坐标点击作为后端排障手段。

## 五、边界（未完成）

这是 Chromium/Electron 兼容的“安装后启动 + Wayland 窗口 + 本地 JS/中文”验收，
不等于全链路完成。仍未完成：

- Debian Chromium 包尚未 vendor 进 LinuxHub 初始化资产，目前仅测试 rootfs 有；
- 真实网络网页、登录态、多标签和长时间稳定性；
- renderer/network 子进程完整矩阵与资源曲线；
- 输入法、剪贴板、文件选择器集成；
- ANGLE/SwiftShader/GPU 路径；当前默认仍是 `--disable-gpu` 保底；
- Claude Desktop、VSCode 等实际 Electron 应用的用户路径验收；
- 新一轮全新初始化回归。
