# LinuxHub 2.0 · 给智能体的说明

## 0. 先搞清底座（别的模型最容易在这里改错方向）

LinuxHub 2.0 在 Android ARM64 手机上原生运行完整 Ubuntu 24.04 + GNOME 46 桌面。

- **桌面底座是 Husk 原生用户态**：glibc Linux 用户态直接作为 Android 应用进程跑在 Android 内核上。
  **不走 PRoot 的 `ptrace` 路径翻译**，不加载第二套内核，不需要 root / Magisk。
- **呈现是 HuskWD**：GNOME / Mutter / 应用走 Wayland，合成器把画面直接交给 Android SurfaceFlinger。
- **双芯片**：高通 `Adreno → Zink → Turnip → KGSL`，天玑 `Mali → Zink → PanVK → kbase`。
  两条链路共用同一套桌面与呈现接口，改动要两条一起想，别只按手上那台设备调。
- **装机是整包镜像**：`app/src/main/assets/offline/rootfs-gnome-arm64.bin`
  （约 1.4 GB，内部 gzip，解压后约 4.1 GB）。初始化只解压，**不执行任何 `dpkg`**。
  要加包就改镜像构建（`tools/offline/`），不要在初始化流程里现场 `apt install`。
- **仓库边界**：本仓库是 App + 会话编排 + 镜像资产。运行时本体在 `xishanp/Husk`，
  呈现与输入协议在 `xishanp/HuskWD`；那边的问题改那边，不要在本仓库打补丁绕过。

### 不要带回来的历史包袱

PRoot / X11 时期的东西不要再引入：`fake_id0`、路径重写、`ashmem → memfd`、
`LD_PRELOAD` 系统调用拦截、X11 Present / VBlank / Damage 补丁、`virgl` 渲染器探测、
"每个应用自己挑渲染器"的启动包装。GPU 环境由会话一次性写进整棵进程树
（`etc/husk/gpu-env`），应用直接继承。

## 1. 发布

- 版本号不随小改递增：`versionCode 202` / `Myth-Zeus`，新包**直接替换** `myth-zeus` 发版里的资产。
- 构建：`sh gradlew :app:assembleRelease`（zsh 下必须 `sh gradlew`）。
- 签名：`~/.lotusai/signing/lotus-release.jks`，证书 `CN=Lotus AI`。
- 发布前至少跑一次单测，并在真机（天玑 RMX3357，`adb -s UKHMMB8PYTGECMNV`）上验初始化到进桌面。
- 高通一线通常没有设备在手，只能做代码路径核对——**没跑过就写"未验证"，不要写成已验收**。

## 2. X11 兼容路径（仅当任务明确要动它）

X11（Xlorie）现在只给仍依赖 X11 的兼容应用用，不是桌面主路径。只有在改这条路径时：

- 用 `-PrebuildX11Native=true` 重新编 native，不要用 `app/src/main/jniLibs-fallback`
  里那份旧库发布。
- 编完核对 APK 里有 `lib/arm64-v8a/libXlorie.so`，且导出了 `setContinuousFrames`。

## 3. 给别的智能体下指令时

- 第一句就说清：「桌面是 Husk 原生用户态，不是 PRoot」。不写这句，对方会按 PRoot 经验改错方向。
- 让对方先读本文件、`ARCHITECTURE.md` 和相关 `docs/`，别凭印象猜。
- 明确写清不许动的东西：`assets/offline/*.bin`、签名配置、`Husk 0.0.39` 运行时版本，
  除非任务本身就是改它们。
- 真机验证算数，代码推断不算数。
