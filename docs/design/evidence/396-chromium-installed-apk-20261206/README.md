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

## 六、覆盖安装后的 Electron 回归（追加）

本节验证的是本轮新 APK / 新 loader，不使用 `docs/design/evidence/395` 的旧结论代替当前状态。

### 6.1 VSCode 1.149.0

启动命令没有显式传 `--no-sandbox`、`--ozone-platform` 或 `--disable-gpu`。实际
`/proc/<pid>/cmdline` 自动包含：

```text
--no-sandbox --in-process-gpu --password-store=basic
--ozone-platform=wayland --disable-gpu
--enable-features=NetworkServiceInProcess2
```

用临时开发扩展执行真实编辑器与终端路径：

```text
edit_applied=true
edit_saved=true
applied=true saved=true
DEFAULT_EDIT_OK
BEFORE
```

```text
INTEGRATED_TERMINAL_OK
TERMINAL_PID=26469
dash
```

VSCode 主日志：

```text
crash_markers=0
unrecognized_no_sandbox=0
```

截图 `vscode-edit-terminal.png` 可同时看到编辑器中已保存的 `DEFAULT_EDIT_OK`、
下方集成终端，以及真实 Wayland 窗口。

### 6.2 Claude Desktop 18.35363.2

Claude 会主动拒绝带 `--remote-debugging-port` 的启动，这是应用自身的安全策略。
去掉调试开关后按默认方式启动：

```text
ALIVE=1
refusing_start=0
boot_done=9
claude_url=486
```

实际主进程参数：

```text
--no-sandbox --in-process-gpu --password-store=basic
--ozone-platform=wayland --disable-gpu
--enable-features=NetworkServiceInProcess2
```

日志加载 `topFrameUrl: 'https://claude.ai'`，截图 `claude-desktop-login.png` 显示真实
`Claude for Linux` 窗口和 `Get started` 登录入口。

### 6.3 仍属非阻塞的已知项

- `/proc/sys/fs/inotify/max_user_watches` 仍为 EACCES，VSCode 和 Claude 会打非致命 warning。
- Claude 的 `[startup-perf] failed to save ... EPERM` 仍存在，未阻塞窗口、网络和登录页。
- 以上验证证明当前安装态可用；全新初始化和 Chromium 包 vendor 仍按前文边界继续。


## 七、离线 vendor 固化进度（追加）

为让 VSCode、Claude Desktop、Chromium 不再依赖当前手机上的手工安装，已把它们
加入离线 vendor 构建：

```text
application_roots=38
vendor_packages=12
resolved_packages=362
application_tasks=37
dependency_packages=319
asset=app/src/main/assets/offline/vendor-apps-arm64.tar
size=859781671
sha256=dc62eb26c5d232008a8f7a027d04a44dac3616d4a1114003800bec90e0174967
```

构建脚本单测：

```text
Ran 4 tests
OK
```

归档成员已逐个核对，包含：

```text
code_1.149.0-1796167586_arm64.deb
claude-desktop_18.35363.2_arm64.deb
chromium_150.0.7871.100-1~deb12u1_arm64.deb
chromium-common_150.0.7871.100-1~deb12u1_arm64.deb
libdav1d6_1.0.0-2+deb12u1_arm64.deb
libjpeg62-turbo_2.1.5-2_arm64.deb
```

当时仍待完成的是用这批 vendor 输入重建系统镜像并更新
`SYSTEM_IMAGE_SHA256` / `SYSTEM_IMAGE_SIZE`；该镜像重建已在第八节完成，剩余边界是
删除旧容器后的全新初始化真机回归。

## 八、三套应用进入系统镜像（2026-12-06）

已从真机安装态重新捕获整包 rootfs，并用旧镜像中的干净 `/home/husk` 替换测试用户目录。
初始化镜像现在直接包含：

```text
VSCode         1.149.0-1796167586
Claude Desktop 18.35363.2
Chromium       150.0.7871.100-1~deb12u1
```

归档事实：

```text
asset=app/src/main/assets/offline/rootfs-gnome-arm64.bin
size=2400709559
uncompressed_size=6778982400
archive_entries=137997
sha256=0e58f83d1a14b07b34eeb3b3d97d22bfe4e6e6d939bb80fd5af49951b9de04e5
marker=.doro-electron-apps-v1
```

主机验收已通过：tar/gzip 完整、三套应用可执行入口存在、VSCode/Claude/Chromium
桌面入口存在、`dpkg` 状态均为 `install ok installed`、干净 home 基线存在；
测试用 WeChat、QEMU 文件、调试符号、AAVMF、缓存的 `/opt/claude-code` 均未进入镜像。

APK 内置资源已核对为同一 SHA-256；覆盖安装成功。**尚未完成**的是删除旧容器后的
全新初始化真机回归。

## 九、无 Android UI 的后端一键回归（2026-12-06）

新增 `scripts/validate-electron-runtime.sh`，通过 `scripts/guest-exec.sh` 在真实 guest
用户和 Wayland 会话里执行，不依赖 Android 界面坐标点击。最终结果：

```text
ELECTRON_RUNTIME_PASS chromium=5/5 vscode=edit+terminal claude=login-page
```

逐项证据：

```text
Chromium headless        RUN=1..5 RC=0 DOM=1
Chromium Wayland         WINDOW_READY=1 title="LinuxHub Chromium OK 中文"
VSCode 编辑保存          edit_applied=true edit_saved=true DEFAULT_EDIT_OK
VSCode 集成终端          INTEGRATED_TERMINAL_OK TERMINAL_PID=16359 dash
VSCode 崩溃标记          crash_markers=0
VSCode no-sandbox 误报   unrecognized_no_sandbox=0
Claude Desktop           ALIVE=1 refusing_start=0 boot_done=9 claude_url=486
```

本轮 APK 总 SHA-256：

```text
sha256 6715430dd5fe3bf75d803e51418dbf84f6f859e226a43bdbbf2978991b60d806
size   3663139679 bytes
```

排障中确认 `code --version` 在当前 Electron 运行时仍会初始化事件循环；直接
`code --version | head` 会让 shell 等待未退出的生产者。验收脚本已改为
`timeout -s KILL 20s` 包裹并从文件取前三行，避免把应用启动当成测试死锁。

当前安装态后端回归已通过。唯一发布门禁仍是：保留备份后删除旧容器，执行一次
全新初始化，再用同一脚本复验镜像内置的三套应用。
