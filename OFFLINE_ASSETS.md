# Offline assets / 离线资源

LinuxHub 2.0 使用两层离线部署：先展开 Ubuntu 24.04.4 base rootfs、GNOME、Mesa 和系统依赖，再部署 Chrome、LibreOffice、Thunderbird 等 vendor 应用。初始化不依赖现场访问 Ubuntu APT 源。

## Release payload / 发布包内容

| Asset / 资源 | Purpose / 用途 |
| --- | --- |
| `ubuntu-base-24.04.4-base-arm64.tar` | Ubuntu 24.04.4 ARM64 base rootfs |
| `gnome-24.04-arm64.tar` | Official Ubuntu GNOME DEB set / 官方 Ubuntu GNOME DEB 集合 |
| `gnome-packages.txt` | GNOME package manifest / GNOME 软件包清单 |
| `bootstrap-arm64.tar` | Bootstrap packages and base runtime dependencies / 基础包与运行时依赖 |
| `bootstrap-packages.txt` | Bootstrap package manifest / 基础包清单 |
| `rootfs-gnome-arm64.bin` | Complete initialization image with Ubuntu 24.04, GNOME, desktop apps, VSCode, Claude Desktop, Chromium and GPU drivers / 包含 Ubuntu、GNOME、桌面应用、VSCode、Claude Desktop、Chromium 与 GPU 驱动的整包初始化镜像 |
| `vendor-apps-arm64.tar` | LibreOffice, Thunderbird, VSCode, Claude Desktop, Chromium, and their locked runtime dependencies / LibreOffice、Thunderbird、VSCode、Claude Desktop、Chromium 及其锁定运行库 |
| `vendor-packages.txt` | Vendor application package manifest / vendor 应用清单 |
| `vendor-dependencies.txt` | Vendor application dependency manifest / vendor 应用依赖清单 |
| `vendor-app-tasks.tsv` | Content-addressed vendor application migration tasks / 按内容指纹执行的 vendor 应用迁移任务 |
| `offline-vendor.lock.json` | Exact vendor DEB versions, SHA-256, dependency closure, and build inputs / vendor DEB 精确版本、SHA-256、依赖闭包与构建输入 |
| `mesa-for-android-container_27.0.0-devel-20261025-r2_ubuntu_noble_arm64.tar` | Mesa 27, Zink / Turnip / VirGL / llvmpipe runtime / Mesa 27 与图形运行库 |
| `certificates/openssl_3.0.13-0ubuntu3.16_arm64.deb` | Offline OpenSSL / 离线 OpenSSL |
| `certificates/ca-certificates_20260601~24.04.1_all.deb` | Offline CA certificate bundle / 离线 CA 证书 |
| `fastfetch/fastfetch-linux-aarch64.deb` | Terminal system-information card / 终端系统信息卡 |
| `sudo/sudo_1.9.15p5-3ubuntu5.24.04.4_arm64.deb` | sudo compatibility package / sudo 兼容包 |
| `librsvg/librsvg2-common_2.58.0+dfsg-1ubuntu0.1_arm64.deb` | SVG rendering support / SVG 渲染支持 |
| `common/libatomic1_14.2.0-4ubuntu2~24.04.1_arm64.deb` | Runtime library dependency / 运行时库依赖 |
| `claude/claude-code-linux-arm64-2.1.332.tgz` | Claude Code CLI, native aarch64 binary (stable) / Claude Code 命令行，aarch64 原生二进制（stable） |

### Electron / Chromium offline set

`build_vendor_apps.py` 现已把以下精确 DEB 锁进 vendor 依赖闭包（2026-12-06）：

- `code_1.149.0-1796167586_arm64.deb` — VSCode
- `claude-desktop_18.35363.2_arm64.deb` — Claude Desktop
- `chromium_150.0.7871.100-1~deb12u1_arm64.deb` + `chromium-common`
- `libdav1d6_1.0.0-2+deb12u1_arm64.deb`、`libjpeg62-turbo_2.1.5-2_arm64.deb`

这些包不依赖初始化现场 APT。构建命令（无旧 base tar 时）：

```sh
python3 tools/offline/build_vendor_apps.py --without-rootfs-status \
  --mirror https://mirrors.ustc.edu.cn/ubuntu-ports
```

生成归档的摘要必须写回对应构建流程；当前归档为 859,781,671 字节，
SHA-256 `dc62eb26c5d232008a8f7a027d04a44dac3616d4a1114003800bec90e0174967`。

### Initialization image / 初始化镜像

`rootfs-gnome-arm64.bin` 已从真机验证态重新捕获，并由
`tools/offline/rootfs-image.lock.json` 固定：

```text
size=2400709559
uncompressed_size=6778982400
sha256=0e58f83d1a14b07b34eeb3b3d97d22bfe4e6e6d939bb80fd5af49951b9de04e5
apps=VSCode 1.149.0 + Claude Desktop 18.35363.2 + Chromium 150.0.7871.100
```

捕获脚本为 `tools/offline/capture-rootfs-image.sh`。它会排除 `/tmp`、`/run`、
浏览器登录态、测试安装的 WeChat/QEMU 文件、调试符号和 UEFI 固件，并用旧镜像中的
干净 `/home/husk` 基线替换当前用户目录。

## GNOME package set / GNOME 包集合

`tools/offline/offline-gnome.lock.json` records `package_count: 729`. The archive contains official Ubuntu 24.04 ARM64 and `all` packages, including GNOME Shell 46, Mutter 46, GJS, GNOME Settings, Nautilus, GNOME Terminal, Text Editor, Yaru, fonts, Chinese input support, XDG tools, and desktop dependencies.

`tools/offline/offline-gnome.lock.json` 记录 `package_count: 729`。归档包含 Ubuntu 24.04 官方 ARM64 与 `all` 软件包，覆盖 GNOME Shell 46、Mutter 46、GJS、GNOME 设置、Nautilus、GNOME Terminal、文本编辑器、Yaru、字体、中文输入支持和 XDG 工具等桌面依赖。

## Integrity and updates / 完整性与升级

- Release APK contains the runtime payload required for offline initialization.
- APK overwrite upgrades compare content fingerprints and install new or updated vendor applications.
- Runtime resources are refreshed by APK content version rather than forcing a full reinitialization.
- Initialization validates free space, package manifests, architecture, and package installation results.
- At least 5 GB of free storage is recommended.

- Release APK 内含离线初始化所需的运行资源。
- APK 覆盖升级会比对内容指纹，并补装新增或更新的 vendor 应用。
- 运行资源按 APK 内容版本刷新，不强制重新初始化。
- 初始化会检查可用空间、软件包清单、架构和安装结果。
- 建议至少预留 5 GB 可用空间。

## Source repository / 源码仓库

Large runtime archives are distributed through the release APK and are not intended to be duplicated into every source checkout. Do not replace a release APK with a source archive containing placeholder or partial files.

大型运行归档通过 Release APK 分发，不应在每个源码检出中重复提交。不要用包含占位文件或不完整文件的源码归档替换正式 APK。
