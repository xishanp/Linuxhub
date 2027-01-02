# XFCE / 旧桌面清理记录

## 结论与边界

- 当前运行桌面是 GNOME 46 + WD，不再使用 XFCE、Plank、Plank dock 或 guest 侧 X11 远程输入。
- APK 资产、rootfs 镜像和容器运行目录是三层，不是同一件事：
  - APK 资产：`app/src/main/assets/...`，随 APK 安装。
  - rootfs 镜像：`app/src/main/assets/offline/rootfs-gnome-arm64.bin`，是初始化容器用的 Ubuntu GNOME 基础镜像。
  - 容器运行目录：初始化/启动时由 `LinuxContainerManager` 把 APK 资产复制进 rootfs。
- 本文记录的是仓库源码清理；`rootfs-gnome-arm64.bin` 和临时工作 rootfs 的镜像审计结果见文末。

## 保留的 3 个现役文件

这 3 个文件已恢复到原路径 `app/src/main/assets/desktop/profile/`，与 `HEAD` 的字节内容一致。

| 文件 | 来源 / 分发方式 | 用途 | 运行目标 |
| --- | --- | --- | --- |
| `husk-android-window.py` | APK 资产；`AndroidAppsToDesktop.installWindowClient()` 和 `LinuxContainerManager.installClientExecutables()` 复制 | 给 Android 应用在 GNOME 中创建独立 GTK/GStreamer 窗口，画面/输入通过 `AndroidWindowHost` 交换 | `/usr/local/bin/husk-android-window` |
| `linuxhub-deb-installer.desktop` | APK 资产；`ensureDebPackageInstaller()` 复制 | 注册 `.deb` 的桌面打开方式和 MIME 关联 | `/usr/share/applications/linuxhub-deb-installer.desktop` |
| `linuxhub-deb-installer.sh` | APK 资产；`installClientExecutables()` 复制 | 用 `dpkg-deb` 检查并用 `apt-get` 安装 `.deb` | `/usr/local/bin/linuxhub-deb-installer` |

## 已删除内容

清理共删除 **49,664** 个受 Git 跟踪文件。

### 1. `app/src/main/assets/desktop/profile/` 旧桌面 profile（23 个）

来源：旧 APK 的 XFCE/Plank/GTK/Dock profile；用途是初始化旧桌面用户配置和启动旧桌面组件。现役 GNOME 路径不读取这些文件。

| 类别 | 文件 | 旧用途 |
| --- | --- | --- |
| XFCE 配置 | `xfce4-desktop.xml`、`xfce4-panel.xml`、`xfce4-terminal.xml`、`xfwm4.xml`、`xsettings.xml`、`helpers.rc` | 旧 XFCE 桌面、面板、终端、窗口管理器、GTK 设置 |
| Plank Dock | `plank-autostart.desktop`、`plank-dock.theme`、`doro-start-plank.sh` | 旧 Plank 自启、主题、启动脚本 |
| XFCE Genmon applet | `genmon-battery-8.rc`、`genmon-user-7.rc`、`doro-battery-status.sh`、`doro-user-label.sh` | 旧 XFCE 面板电量/用户名插件 |
| 旧桌面 launcher / 壁纸 | `doro-home.desktop`、`doro-terminal.desktop`、`doro-wallpaper-guard.sh` | 旧桌面快捷方式与壁纸守护 |
| 旧 X11 helper | `doro-x11-control.py`、`doro-x11-input.py`、`doro-x11-screenshot.py` | 旧 X11 窗口/焦点/剪贴板控制、X11 截屏流、XTest 输入注入；当前没有调用方，远程输入走 `RemoteWdInput` |
| 旧 GTK 主题覆盖 | `gtk-settings.ini`、`gtk.css`、`gtk-user.css`、`linuxhub-material.css` | 旧 WhiteSur/Tela/石墨材质覆盖；含 XFCE 选择器，现役 GNOME 使用 Yaru，当前无读取方 |

### 2. 旧主题、图标、翻译资产（4 个）

| 文件 | 来源 | 旧用途 | 当前消费者的核查 |
| --- | --- | --- | --- |
| `desktop/whitesur-gtk.tar` | `tools/whitesur-desktop` 的 WhiteSur 输出 | 旧 GNOME/GTK/XFWM/Plank WhiteSur-Dark 主题包 | 当前无引用；GNOME 默认 `Yaru` |
| `desktop/tela-circle.tar` | 第三方 Tela Circle 图标主题 | 旧桌面图标主题 | 当前无引用；GNOME 默认 `Yaru` |
| `desktop/linuxhub-icons.bin` | `tools/icons/build_linuxhub_icons.py` 生成 | 覆盖 Tela-circle 的 LinuxHub 图标 | 当前无引用 |
| `desktop/zh_CN-translations.tar` | `tools/desktop/build_zh_cn_translations.py` 从旧 bootstrap 抽取 | 旧 XFCE 时代补回 35 个 gettext catalog | 当前 GNOME 使用 `language-pack-*` 和 `installChineseTranslationPolicy()` |

注意：这 4 项不全是纯 XFCE 文件名；它们是旧桌面主题/图标/翻译整套方案，随旧桌面消费链一起退出。保留它们会继续诱导旧构建链和旧 profile 回流。

### 3. 旧桌面代码和测试（5 个）

| 文件 | 来源 | 旧用途 |
| --- | --- | --- |
| `app/src/main/java/.../DesktopDefaults.kt` | 旧 APK 桌面 profile 清单 | 声明 XFCE profile、Plank/genmon 脚本、旧主题和旧 X11 helper |
| `app/src/main/java/.../DesktopCompatibility.kt` | 旧 XFCE 兼容层 | 修 XFCE 面板/终端/窗口管理器配置和旧会话脚本 |
| `app/src/test/.../DesktopCompatibilityTest.kt` | 上述兼容层测试 | 测旧 XFCE 修复逻辑 |
| `app/src/test/.../DesktopDefaultsTest.kt` | `DesktopDefaults` 测试 | 测旧 profile 和旧主题资产 |
| `app/src/test/.../XfceWallpaperTest.kt` | 旧 XFCE 壁纸测试 | 测旧 XFCE 壁纸路径 |

### 4. 旧构建源和离线包（49,628 个）

| 路径 | 数量 | 来源 | 旧用途 |
| --- | ---: | --- | --- |
| `tools/whitesur-desktop/` | 49,604 | 引入的 WhiteSur GTK/icon 主题源和输出 | 生成旧主题 tar；当前无调用 |
| `tools/icons/` | 19 | LinuxHub 图标覆盖和构建脚本 | 生成旧 `linuxhub-icons.bin`；当前无调用 |
| `tools/plank-arm64/` | 3 | 离线 Plank `.deb` | 安装旧 Plank Dock；当前无调用 |
| `tools/desktop/` | 2 | 翻译提取脚本、XFWM 材质修补脚本 | 生成旧翻译 tar 和旧主题；当前无调用 |
| `tools/offline/offline-bootstrap.lock.json`、`tools/offline/package-roots.txt` | 2 | 旧 XFCE bootstrap 包锁/根包清单 | 旧 598 包 bootstrap；当前 GNOME 使用 `offline-gnome.lock.json` |
| `app/src/main/assets/offline/bootstrap-packages.txt` | 1 | 旧 bootstrap 包清单（613 行） | 旧 XFCE bootstrap；当前 GNOME 使用 `gnome-packages.txt` |

## 恢复情况

- **源码层已恢复**：3 个现役文件在 `app/src/main/assets/desktop/profile/`，`git diff --exit-code` 对这三个文件返回 0；`AndroidAppsToDesktop.kt` 已指回原路径。
- **镜像层已重打**：已从清理后的临时工作 rootfs 重新生成 `app/src/main/assets/offline/rootfs-gnome-arm64.bin`，没有构建 APK。
- **工作 rootfs 已同步清理**：删除了旧 `linuxhub-deb-installer` / `.desktop` 副本、旧 `doro-x11-*`、`doro-start-plank`、`doro-refresh-launchers`、XFCE 面板/壁纸 helper 和 `usr/share/plank`，并保留当前 `husk-android-window.py` 与 `.deb` 安装器的 APK 资产。

## 镜像审计（重打后）

- `app/src/main/assets/offline/container-assets.tar`：1094 个 payload 条目（2027-01-02-i18n-ru-212-v1；当前 manifest 见 `container-assets.manifest`），未命中这三个 helper，也未命中 `doro-x11`、XFCE、Plank、Thunar 名称。
- `app/src/main/assets/offline/rootfs-gnome-arm64.bin`：
  - 2026-12-29 最终 208 镜像：大小 `1,532,213,680` 字节，115,364 个条目，未压缩大小 `4,417,314,304` 字节。
  - SHA-256 `18363fe071eb43d7fbdebd23f7e7ba01e93b73c592a38438bf797ecc73dcb5f3`。
  - 不含 `doro-x11-*`、`doro-start-plank`、`doro-refresh-launchers`、旧 `linuxhub-deb-installer` 或 `usr/share/plank`。
  - 不含 `husk-android-window`；它和另外两个现役 helper 仍由 APK 在初始化/启动时从 `desktop/profile/` 复制到容器。
  - `dpkg status` 中没有 XFCE/Plank/Thunar/xfwm4/xfdesktop/xfconf/genmon 包，也没有对应桌面可执行文件；镜像中的 `Yaru*/xfwm4` 和 Humanity 的 `xfce-*` 图标是 Ubuntu 主题/图标包的兼容资源，不是 LinuxHub 的 XFCE 代码。
- `LegacyDesktopCleanup` 已与镜像清理对齐，升级旧容器时仍会删除旧 helper；`verify-shipping-assets.py` 新增了旧桌面条目回归门禁。
