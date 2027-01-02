# Offline assets / 离线资源

LinuxHub 2.0 当前主线（Myth-Hebe / versionCode 212）从一份压缩系统镜像加一组辅助离线资源完成初始化，不依赖现场访问 Ubuntu APT 源。系统层镜像只解压一次；证书、sudo、fastfetch、Node 等辅助资源由各自的初始化步骤复制或安装。

> 当前发布口径：整包镜像约 **1.55 GB**。VSCode、Claude Desktop、Chromium 等 Electron 系应用**不在系统镜像内**，而由 [`linuxhub-apps`](https://github.com/xishanp/linuxhub-apps) 的 `.lhapp` 包按需安装。

## 当前随包系统镜像 / Current shipping image

| 项目 | 当前值 |
| --- | --- |
| 文件 / File | `app/src/main/assets/offline/rootfs-gnome-arm64.bin` |
| 大小 / Size | `1,550,844,650` B（约 1.55 GB） |
| SHA-256 | `abb3e22bc334bc3e5eaa665bf5088573deb4750f38f10010f04f0f58a220ddba` |
| 运行时基线 / Runtime baseline | 镜像基线 0.0.45，APK 运行时覆盖为 0.0.65 |
| 格式 / Format | gzip 压缩 tar；初始化解压一次 |
| 内容 / Contents | Ubuntu 24.04.4 ARM64、GNOME Shell 46 / Mutter 46、桌面应用（含 GNOME Software）、系统依赖与 Mesa GPU 运行库（不含 Linux 侧 fcitx5 输入法） |
| 不含 / Not included | VSCode、Claude Desktop、Chromium 等 Electron 系应用 |
| 初始化空间 / Free space | 至少约 6 GB 可用空间（由 `HuskPreflight` 检查） |

发布版 App 通过 [`LinuxContainerManager.kt`](app/src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt) 中的 `SYSTEM_IMAGE_SIZE` 与 `SYSTEM_IMAGE_SHA256` 固定当前镜像；仓库中这份 `rootfs-gnome-arm64.bin` 与上述大小、SHA-256 同源。初始化失败时先检查内置资源校验结果，不要用重签名或改包绕过。

## 辅助离线资源 / Auxiliary offline assets

| 资源 / Asset | 用途 / Purpose |
| --- | --- |
| `mesa-for-android-container_27.0.0-devel-20261025-r3_ubuntu_noble_arm64.tar` | Mesa 27 图形运行库（Zink / Turnip / PanVK / softpipe 等，含 Wayland dma-buf Kopper 修复） |
| `node/node22-linux-arm64.tgz` | Node.js 22 ARM64 离线运行时 |
| `babel/husk-babel-node-offline.tgz` | Babel 离线依赖包 |
| `codebuddy/codebuddy-npm-2.191.3.tgz` | CodeBuddy Code CLI `2.191.3` 官方 npm 包（初始化安装到 `/opt/codebuddy-code`，复用容器 Node.js 22） |
| `firefox/firefox-161.0-linux-aarch64-zh-CN.tar.xz` | Firefox 161 中文 ARM64 包 |
| `certificates/openssl_3.0.13-0ubuntu3.16_arm64.deb` | 离线 OpenSSL |
| `certificates/ca-certificates_20260601~24.04.1_all.deb` | 离线 CA 信任根 |
| `fastfetch/fastfetch-linux-aarch64.deb` | 终端系统信息欢迎卡 |
| `gnome-software/gnome-software-debs.tgz` | 旧容器补齐 GNOME Software 及依赖的离线 .deb 闭包 |
| `container-assets.manifest` + `container-assets.tar` | APK 覆盖安装后的现有容器差异资源包；按 SHA-256 只改新增/变更/删除项（当前增量修订 `2027-01-02-i18n-ru-212-v1`，含俄语语言包、帮助文档与 `hunspell-ru`，以及按所选语言覆盖 doro.sh 默认值的 `etc/profile.d/zz-linuxhub-locale.sh`） |
| `tools/offline/pack_container_assets.py` | 生成上述清单与差异包的通用工具，后续镜像修复不再写专用补丁 |
| `sudo/sudo_1.9.15p5-3ubuntu5.24.04.4_arm64.deb` | guest 内 sudo 兼容包 |
| `librsvg/librsvg2-common_2.58.0+dfsg-1ubuntu0.1_arm64.deb` | SVG 渲染依赖 |
| `common/libatomic1_14.2.0-4ubuntu2~24.04.1_arm64.deb` | 运行库依赖 |
| `common/xz-utils_5.6.1+really5.4.5-1ubuntu0.4_arm64.deb` | xz 工具依赖 |
| `common/libdisplay-info1_0.1.1-2build1_arm64.deb` | Mutter / Anland 显示信息依赖 |
| `gnome-packages.txt` | Ubuntu 24.04 GNOME 构建清单，供镜像构建和审计使用 |
| `vendor-packages.txt`、`vendor-dependencies.txt`、`vendor-app-tasks.tsv` | vendor 打包清单与迁移元数据；不是当前 Electron 应用已内置的证明 |

## 完整 vendor 镜像构建工具（非当前发布镜像）

以下文件描述可选的“重新捕获一份包含 Electron 应用的完整 vendor 镜像”构建流程，不属于当前 1.55 GB 发布镜像：

- `tools/offline/build_vendor_apps.py` —— 把 VSCode、Claude Desktop、Chromium 及其依赖锁定成 vendor 归档。
- `tools/offline/capture-rootfs-image.sh` —— 从已安装 Electron 应用的 guest 捕获完整镜像。
- `tools/offline/rootfs-image.lock.json` —— **当前随包 shipping 镜像的大小、SHA-256、tar 条目与 APT/Husk 必需文件锁定值**；由 `tools/ci/verify-shipping-assets.py` 在 CI 中校验。

当前发布包仍以 `LinuxContainerManager.kt` 的 `SYSTEM_IMAGE_*` 常量和仓库内 `rootfs-gnome-arm64.bin` 为准。Electron 应用改由 `linuxhub-apps` 的 `.lhapp` 分发。

## 完整性与升级 / Integrity and updates

- APK 覆盖安装保留 rootfs、用户目录和配置；运行资产按 loader SHA-256 与资产修订版本刷新。
- 首次初始化解压整包镜像，不在初始化里逐包 `dpkg -i` 安装 729 个系统包。
- APK 覆盖安装不重解整包镜像：`container-assets.manifest` + `container-assets.tar` 按清单哈希只应用新增 / 更新 / 删除项；更新完成后显示新增、更新、移除项数，缓存预热标记按 `ASSET_REVISION` 失效。
- 容器增量修订为 `2027-01-02-i18n-ru-212-v1`（在 `2027-01-02-husk063-b-group-v2` 基础上叠加）：随包携带 `usr/share/locale-langpack/ru/`、`usr/share/help-langpack/ru/` 与 `usr/share/hunspell*/ru_RU*` 等俄语资源，并用 `etc/profile.d/zz-linuxhub-locale.sh` 按 `~/.config/linuxhub/locale` 覆盖 `doro.sh` 的 `zh_CN` 默认值；切换俄语桌面不需要联网或重新初始化。payload 与删除项数量以仓库内 `container-assets.manifest` 为准。
- 发布前必须校验 `rootfs-gnome-arm64.bin` 的大小和 SHA-256 与代码常量一致。
- 不要自行重签名或重打包 APK：内置资源指纹会被改写，初始化会报「内置资源校验失败」。
