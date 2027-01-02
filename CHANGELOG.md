# 更新记录

> 本文件记录 LinuxHub 2.0 的公开版本改动；旧版本条目保留原样，用于追溯。

## 1 月 3 日 · Myth-Athena 正式发布（versionCode 213，运行时 Husk 0.0.69）

本版是 **Myth-Athena 213** 的正式公开版本，汇总自 **Myth-Hebe 212** 以来的全部更新：Husk 0.0.65 → 0.0.69（RUNPATH 索引自愈、GNOME Software DEP-11 / AppStream 图标、WPS `ppoll`、星火商城 CEF 误判）、自动检查更新修复、兼容层与组件重烘进镜像，以及实验室新增的 SSH 服务。最终发布资产：`LinuxHub-Myth-Athena.apk`，1,935,428,204 字节，SHA-256 `07c287469a30d9e3d44cb466a2395539206fcf84f08b37898c4416b8a12d78e9`；整包镜像 `rootfs-gnome-arm64.bin`，1,563,427,523 字节，117,142 个条目，SHA-256 `e5e42215a282df8db2e111d171f52c822e07d98f6168a9b102e6a5362e01b953`。

### SSH 服务（实验室 Beta）

- 新增可选 Dropbear SSH 服务，入口在「设置 → 实验室 → SSH 服务」，默认关闭，端口固定 `2222`；只允许公钥认证，禁用密码与 root 登录，公钥写入当前容器用户的 `~/.ssh/authorized_keys`。终端可直接运行 `linuxhub-sshd start | stop | status | fingerprint`。
- 运行时为 Dropbear 0.2022.83 的 `pty_setowner` 做了 PTY 权限补丁，并附带 `dropbearkey` / `dbclient` / `dropbearconvert` / `sftp-server`；由 `SshServerService` 前台服务托管，可选「后台常驻」（受 Android 省电策略约束，不承诺永久存活）。
- 页面复用共享的 `GlassPane` / `CapsuleSwitch` 与 Material 3 颜色体系，液态玻璃和 M3 两套风格均已适配；SSH 运行时同时随新整包镜像与 `container-assets` 增量包分发，且增量包继续禁止触碰 `home/`。
- 液态玻璃修复：`CapsuleSwitch` 的玻璃轨道本身补上点击处理（此前只有外层设置行可点，独立摆放的开关点不动）；SSH 页「启用 SSH 服务」「后台常驻」两行也整行可点，修复液态玻璃下两个开关无响应，M3 使用原生 `Switch` 不受影响。

### 最终镜像、增量包与图标修复

- 新镜像补齐了 123 个 Yaru 图标别名符号链接（大小写共存条目，在大小写不敏感构建机上不能靠普通解包保留），并包含 SSH 运行时；镜像内保留 35 个 APT 索引（含 15 个 DEP-11）。
- `container-assets` revision 为 `2027-01-03-husk069-ssh-v1`（203 个 payload、480 条删除项；manifest SHA-256 `90f5a878b90ddf0163484e764373e4dd5c5e6c418bee897bc157507e92e96c29`），旧容器覆盖 APK 后按清单补齐 SSH 运行时与兼容层。
- 验证：`./gradlew :app:assembleRelease`、`apksigner verify`、`tools/ci/verify-shipping-assets.py`（全量镜像 117,142 条目 / 增量 203/203）、`tools/ci/check-doc-consistency.sh`、`tools/offline/test_rootfs_image_lock.py` 通过；APK 已覆盖安装到 RMX3357，SSH 端到端连接留待真机实测。

## 1 月 2 日 · Myth-Athena 热修（versionCode 213，运行时 Husk 0.0.69）

运行时升级到 **Husk 0.0.69**（loader `37dff008115b…`，SHA-256 `37dff008115bfd9bd84fa68b1ee49d7ee8c34c6875355ab4d813638647d0434e`，1,529,344 字节；资产修订 `husk-runtime-0.0.69-20270102-r245`；呈现层 **HuskWD 1.0.0**）。本版修 Husk 0.0.67 引入的 CEF / Electron 误判：星火商城打开一片空白。

### 根因

- Husk 0.0.67 的 `cef_like()` 把 `icudtl.dat`、`snapshot_blob.bin`、`v8_context_snapshot.bin` 当作 CEF 运行时特征，但这些文件 Chromium / Electron / CEF 共用。
- 星火商城、写作（`/opt/xiezuo`）这类进程名不是 `chrome` / `electron` 的 Electron 应用因此被 `cef_helper()` 提前截走，只拿到 `--no-sandbox --disable-gpu-sandbox --disable-dev-shm-usage`，漏掉 `chromium()` 的 `--disable-gpu`、`--in-process-gpu`、`--ozone-platform=wayland` 和 `--password-store=basic`。
- 真机日志（RMX3357）：`inject|cef|...|/opt/spark-store/bin/spark-store`，随后 GPU 进程反复 `exit_code=11`、EGL `Requested version is not supported`，星火商城窗口一片空白。

### 修复（Husk 0.0.69）

- `cef_like()` 只按名字认 `promecefpluginhost`（WPS）和 `QtWebEngineProcess`；结构特征只认 CEF 独有的 `libcef.so`。
- 显式排除 Chromium 名字、同目录 `chrome-sandbox` 和 `resources/app.asar`，保证 Electron 永远走完整的 `chromium()` 参数集。
- WPS、QtWebEngine 与 `addons/cef` 下的 CEF 运行时仍走原 CEF 分支；不编写任何单应用特判。
- 对应 Husk Release：[v0.0.69](https://github.com/xishanp/Husk/releases/tag/v0.0.69)。

## 1 月 2 日 · Myth-Athena 补丁（versionCode 213，运行时 Husk 0.0.68）

运行时升级到 **Husk 0.0.68**（loader `114e743f642c…`，SHA-256 `114e743f642c8ef4d735b15fd49a0c7468bcca5a888586abad90f85c985ce530`，1,529,344 字节；资产修订 `husk-runtime-0.0.68-20270102-r244`；呈现层 **HuskWD 1.0.0**）。本版修两个 bug：GNOME「软件」只剩已装的 ChatGPT、没有分类（缺 DEP-11 且 libappstream 只读 `/var/lib/swcatalog/yaml`），以及容器内 WPS 新建/云文档一直「加载中」（Husk 的 `ppoll` 互置把 sigsetsize 传成 0，CEF zygote 拿到 EINVAL 直接 FATAL）。

### 一、GNOME「软件」没有分类（DEP-11 + swcatalog 目录）

- **根因（两层）**：① `/var/lib/apt/lists` 里没有 `*_dep11_Components-arm64.yml.gz`，`UbuntuAptSources.expectedListFiles()` 也只列 20 个 Packages/InRelease，缺 DEP-11 永远不会触发 apt 刷新；② 就算文件在盘上，libappstream 1.0 的池子只读 `/var/lib/swcatalog/yaml`（以及 `/usr/share/swcatalog`），把 apt lists 软链进 `yaml/` 是 root 的 `appstreamcli refresh --source=os-catalog` 干的活，容器里没人跑，非 root 又跑不了（`as_pool_scan_apt` 只在 `geteuid()==0` 时执行）。实测补上 DEP-11 后 `appstreamcli status` 仍只有 69 个组件，补了软链立刻变 2603 个。
- **修复**：`UbuntuAptSources` 新增 `dep11Targets`（noble / updates / security / backports 的 main/universe/multiverse/restricted，共 15 个），`expectedListFiles()` 20 → 35 项；`LinuxContainerManager.ensureAppStreamCatalog()` 每次容器启动以 root 运行原生 `appstreamcli refresh --source=os`（apt 按 `50appstream` + `60icons` 自己下载 DEP-11 Components 与 `icons-48x48` / `icons-64x64` tarball 到 `/var/lib/apt/lists`；列表里还没有图标 tarball 时先跑一次 `apt-get update`），由 AppStream 自己生成 `/var/lib/swcatalog/yaml` 软链与 `/var/lib/swcatalog/icons/<origin>/<size>/`。
- **镜像重打**：新 `rootfs-gnome-arm64.bin` 大小 `1,558,374,731` 字节，SHA-256 `630b254be360d4a591b0bf98654715e4685137aa263875747c091a253528c30f`，117,129 个条目，原生带 35 个 APT 索引（含 15 个 DEP-11）。
- **增量包**：`container-assets` revision 升 `2027-01-02-husk067-dep11-v1`（192 个 payload、480 条删除项，manifest SHA-256 `579698c980a3e80d4e1b83aec421b1ea5291d49e3fe91baa6712024b81574ae9`），旧容器覆盖安装即补齐同样 15 个 DEP-11 文件。
- **「软件」图标全空**：DEP-11 只带图标文件名，图片本体在 apt 的 `dep11/icons-48x48.tar.gz` / `icons-64x64.tar.gz` 里，由 root 的 `appstreamcli refresh --source=os` 解到 `/var/lib/swcatalog/icons/<origin>/<size>/`。容器启动时以 root 跑这条原生命令，并安装 Ubuntu 原生的 `apt-config-icons-hidpi`（64x64@2）与 `apt-config-icons-large`（128x128）——GNOME Software 46 的概览/推荐卡片和详情页按 128px 要图标，光有 48/64 两种尺寸会不显示。缺对应图标 tarball 时先 `apt-get update` 让 apt 自己下载，再 `appstreamcli refresh --source=os`；不往镜像/增量包硬塞图标。

### 二、WPS 新建/云文档卡「加载中」（Husk 0.0.68）

- **根因**：aarch64 的 `ppoll` 系统调用第 5 个参数是 sigsetsize，`sigmask` 非空时内核要求它等于 `sizeof(kernel sigset_t)`（arm64 `_NSIG=64` → 8）；path-shim 的 `ppoll` 互置一直传 0 → 带 sigmask 调 `ppoll` 的进程一律 `EINVAL`。Chromium/CEF 的 zygote（`content/zygote/zygote_linux.cc` 的 `ppoll(&pfd, 1, timeout, &ppoll_sigmask)`）因此 `FATAL:zygote_linux.cc(153)] Check failed: . : 无效的参数 (22)` 退出，GPU 进程跟着 "GPU process isn't usable. Goodbye."，页面永远转圈。
- **修复（Husk 侧统一，不给 WPS 写特判）**：`path-shim/src/lib.rs` 的 `ppoll` 互置在 `sigmask` 非空时把第 5 个参数传 8。0.0.67 的 CEF/QtWebEngine 沙箱参数（`--no-sandbox`、`--disable-gpu-sandbox`、`--disable-dev-shm-usage`，`execpolicy` 的 `CEF_HELPERS`/`CEF_MARKERS`）保留，两者缺一不可。
- 对应 Husk Release：[v0.0.68](https://github.com/xishanp/Husk/releases/tag/v0.0.68)。

## 1 月 2 日 · Myth-Athena（versionCode 213）

运行时升级到 **Husk 0.0.66**（loader `bce71d721158…`，SHA-256 `bce71d7211580694d718aab8fb174a4ec089c2428883080ae1c20127aa11f870`，1,529,344 字节；资产修订 `husk-runtime-0.0.66-20270102-r242`；呈现层 **HuskWD 1.0.0**）。本版修四件事：0.0.62 的 RUNPATH 自解析在真实容器里被重复目录撑满缓冲区而失效、镜像自带的过期 `/etc/ld.so.husk-path` 索引、APK 装包后从不刷新该索引，以及进主界面不自动弹更新窗（点进「关于 → 版本检查」才弹）。

### 一、loader 库搜索路径：先 RUNPATH、索引去重（Husk 0.0.66）

- **根因**：`NR_LIBRARY_PATH` 本身已有约 2.3 KiB（与 `/etc/ld.so.husk-path` 的 20 行是同一批目录）。`exec_library_path()` 先把索引原样合并进 4 KiB 缓冲（实测 4060/4096 B），再跑 `append_runpath_dirs()` 想追加 `/usr/lib/aarch64-linux-gnu/gnome-software`（需要 119 B）时空间不足直接退出——0.0.62 的 RUNPATH 解析等于没生效，`gnome-software` 仍报 `libgnomesoftware.so.20: cannot open shared object file`。
- **修复**：先 `append_runpath_dirs()` 再合并索引；`exec_declared_dirs()` 用 `runpath::out_has_dir` 跳过已在 `--library-path` 里的目录，不再把同一批目录写两遍；`dlopen` 的动态模块仍由索引兜底。
- **验证（PLE110 / Android 16 / kernel 6.6.118）**：保留旧 20 行索引的同一个容器，0.0.65 loader 下 `gnome-software --version` 报 `libgnomesoftware.so.20: cannot open shared object file`；换 0.0.66 loader 后输出 `gnome-software 46.0`、rc=0；删掉索引时同样通过（RUNPATH 单独生效）。
- 对应 Husk Release：[v0.0.66](https://github.com/xishanp/Husk/releases/tag/v0.0.66)。

### 二、过期 RUNPATH 索引自愈（镜像 + APK）

- **过期索引**：`rootfs-gnome-arm64.bin` 的 `/etc/ld.so.husk-path` 仍是旧 20 行，没有 gnome-software 的私有库目录。不重烘 1.5 GB 镜像：`ensureHuskLibraryPath()` 增加代数标记 `var/lib/doro/husk-library-path.version`（`linuxhub-husk-library-path-20270102-r2`），标记缺失或不符就重扫一次——新镜像、老容器首次启动都会走到；`force = true` 可强制重扫。
- **APK 装包后刷新索引**：`ldconfig` 包装脚本执行完 `husk-ldconfig "$@"` 后顺手 `husk-ldconfig --library-path-file /etc/ld.so.husk-path`（保留原退出码），任何 dpkg / apt 安装都不再靠谁记得手动重扫；`ensureGnomeSoftwarePackage()` 装完离线包后立即 `ensureHuskLibraryPath(force = true)`。日志出现 `HUSK_LIBRARY_PATH rebuilt` 即重扫成功。

### 三、主界面自动检查更新不弹

- **切页不再取消请求**：主页的 `LaunchedEffect` 用组合级作用域，切到「关于」等页面时进行中的检查被取消，既没结果也不写节流时间。新增 `UpdateCenter.requestAutoCheck(context)`：进程级 `SupervisorJob + Dispatchers.IO` 作用域、`AtomicBoolean` 防重入，结果写进全局 `UpdateCenter.available`，主页由该状态驱动弹窗。
- **换版本立即重查**：节流原来只记上次检查时间，新装一个 versionCode 后 24 小时内不再自动查。新增 `KEY_LAST_CHECK_CODE` 与 `autoCheckDue(lastCheckMs, lastCheckCode, currentCode, nowMs)`：versionCode 变了就不受 24 小时限制；手动「版本检查」仍然不看节流。
- **失败不吞**：`CancellationException` 重抛，其它异常照旧按失败处理、不写节流。
- 单测：`UpdateCenterTest` 新增 `autoCheckDueRespectsIntervalForSameVersion`、`autoCheckDueAfterInstallingAnotherVersionCode`。

## 1 月 2 日 · Myth-Hebe（versionCode 212）

运行时升级到 **Husk 0.0.65**（loader `22f0645da7c6…`，SHA-256 `22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695`，1,529,344 字节；资产修订 `husk-runtime-0.0.65-20270102-r241`；呈现层 **HuskWD 1.0.0**）。本版同时把 211 阶段（Myth-Iris，未单独发版）已改未发的全部内容一起发布：Husk 0.0.63 的 RUNPATH 自解析与镜像重打、0.0.64 的 VA-API 能力枚举、A1–A3 安装链兼容层、B 组网络与兼容修复、蓝牙键盘回车、增量包不再碰家目录，并新增 D12 静态 ELF 的 ptrace 路径翻译。

### 一、D12 静态 ELF 的 ptrace 路径翻译（Husk 0.0.65）

- **只对静态 ELF 子树 ptrace**：`path-shim` 新增 `trace.rs`。静态链接的程序不经过 loader、路径原样进内核；现在 `execve` 命中静态 ELF 时改为 `fork` + `PTRACE_TRACEME` 只跟进这一个子树（不 attach、不依赖 Yama、不依赖 seccomp-notify，3.x / 4.19 内核可用），在系统调用入口把 guest 路径改写成 rootfs 真实路径。动态程序（桌面、浏览器、日常应用）完全不进 ptrace、零额外开销。
- **实现要点**：寄存器走 `PTRACE_GETREGSET(NT_PRSTATUS)`；arm64 改系统调用号走 `NT_ARM_SYSTEM_CALL`（改 x8 无效）；子进程内存走 `process_vm_readv/writev`，失败退回 `PTRACE_PEEKDATA/POKEDATA`；没有可写缓冲时注入一次 `mmap(64 KiB)` 并把 pc 拨回 `svc` 让原系统调用用改好的寄存器重放；`openat2` 改写成 `openat`，避开 Android 13 app 域 seccomp 击杀；进程内不读 shim 的 fd→路径缓存，改用 `readlinkat /proc/self/fd/N`。
- **覆盖的系统调用**：`openat`、`openat2`、`newfstatat`、`statx`、`faccessat`/`faccessat2`、`mkdirat`/`mknodat`/`unlinkat`、`symlinkat`、`linkat`、`renameat`/`renameat2`、`fchmodat`/`fchmodat2`、`fchownat`、`utimensat`、`statfs`、`truncate`、`chdir`、`chroot`、`inotify_add_watch`、`readlinkat`/`getcwd`（出口把带 root 前缀的结果折回 guest 路径）、`execve`/`execveat`。
- **exec 分流**：静态 ELF 只换真实路径、继续被 trace；动态 ELF 改写成 `<loader> --library-path <…> --argv0 <argv0> <真实路径>` 后 detach；`#!` 脚本先解析 shebang 再分流；fork/vfork/clone 子进程继承 trace，exec 成功后重置 scratch。
- **开关**：环境变量 `NR_STATIC_TRACE=0`（或 `off`）可关掉这一层，退回旧行为。
- **真机验证（RMX3357 / Android 13 / 4.19.191）**：静态 Rust musl 测试程序逐项通过（stat / 读 / readdir / readlink 折回 / getcwd / 写读改名 mkdir rmdir unlink / chdir 后相对路径 / 动态子进程 `/bin/echo` / `#!/bin/sh` 脚本子进程 / 静态子进程 fork+exec 自身 rc=0）；`NR_STATIC_TRACE=0` 旧行为不变；动态程序（sh / ls / head）不受影响。`check-loader-repro.sh` 两次构建字节一致。
- **随包资产**：只有 `libld.so` 更新为 `22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695`；`libc.so.6`、`husk-bridges`、`husk_drv_video.so`、`libva_node_shim.so` 与上一版相同。对应 Husk Release：[v0.0.65](https://github.com/xishanp/Husk/releases/tag/v0.0.65)。

### 二、随 212 一并发布的 211 阶段改动

- Husk 0.0.63（loader 自解析 DT_RUNPATH/DT_RPATH、假 netlink 默认路由与 IPv4/IPv6 推送）+ 镜像重打（兼容层、Qt/Deepin 依赖、GNOME Software 与 dock 默认「软件」烘焙进镜像）。
- Husk 0.0.64：VA-API 解码能力按设备 `MediaCodecList` 枚举，设备不支持时明确回退软解。
- A1–A3：`pkexec` → `husk-su`、`systemctl`/`loginctl` 等兼容壳、polkit 授权链与 `/run/user/<uid>` 标准运行时路径桥。
- B 组：网络诊断、切网/回前台 DNS 刷新、Chromium GPU 开关、`QTWEBENGINE_DISABLE_SANDBOX=1`、`APPIMAGE_EXTRACT_AND_RUN=1` + AppImage MIME 注册、PackageKit/gnome-software「无连接」定位与修复。
- 蓝牙键盘回车失灵修复（编辑/导航键仅在组字时让路 IME）、container-assets 不再触碰 `home/` 家目录。

### 三、双界面风格：液态玻璃 + Material 3（M3）

- **两套完整外观，局内切换**：新增 `AppUiStyle { LiquidGlass, Material3 }`、`LocalUiStyle` 与 SharedPreferences 持久化（`AppUiStyle.kt`）。「设置 → 外观」最顶部新增「界面风格」分段选择（M3 下是原生 `SingleChoiceSegmentedButtonRow` / `SegmentedButton`，液态玻璃下是玻璃分段条），切换即时生效，不重启 Activity、不丢页面状态；两套共用同一套页面、状态与业务回调，不是只换配色。
- **M3 外壳**（新增 `Material3Ui.kt`、`Material3Appearance.kt`，`Theme.kt` 扩展）：纯色 tonal surface 背景，不铺壁纸 / 水印，不跑玻璃模糊与回弹动效；手机底栏改为原生 `NavigationBar`，平板（宽度 ≥ 720dp）改为左侧 `NavigationRail`，四个入口统一为「首页 / 终端 / 传输 / 设置」。
- **M3 页面适配**：M3 首页隐藏「文件传输」入口（已并入底栏「传输」）；「传输」页在 M3 下直接进入双栏工作页（不再经过「传输中 / 未传输 / 已传输」状态页），作为主页不显示返回箭头、不包 `SwipeBack`；液态玻璃的列表 → 双栏流程保持原样。
- **M3 终端**：M3 下终端与液态玻璃一样整屏铺满，`NavigationBar` 只叠在底部、不压缩终端高度；终端顶栏不再单独重写一套 `ScrollableTabRow`，改用与液态玻璃同一套标签滚动 / 关闭 / 加号逻辑，只按风格换配色 —— 同时修掉 M3 下点「+」新建终端触发 `ScrollableTabRow` 越界崩溃（`IndexOutOfBoundsException: Index: 1, Size: 1`），加号继续跟随最后一个标签滚动。
- **M3 主题设置**：外观页在 M3 下把「壁纸与头像」区域换成 M3 主题设置：主题预览、明暗模式（跟随系统 / 浅色 / 深色，`AppThemeMode`）、主题色（动态取色 + 紫 / 蓝 / 绿 / 青 / 橙 / 粉种子色；Android 12+ 用系统动态色，旧系统回退紫色基线）；头像设置保持不变。

## 1 月 2 日 · 原 Myth-Iris（211，未单独发版，并入 212）

运行时升级到 **Husk 0.0.63**（loader `9cff32bd33d6…`，SHA-256 `9cff32bd33d690155753b9324e9f67e4c90bc108993ece5a5538c4dd48c74142`；资产修订 `husk-runtime-0.0.63-20270102-r239`，呈现层 **HuskWD 1.0.0**），并**重打 rootfs 镜像**：兼容层与依赖包直接烘焙进镜像，不再只靠 APK 临时注入。本轮补齐无 root 下第三方 `.deb` 的通用安装链兼容层，不按单个应用写特判。

### 六、Husk 0.0.64（并入 212）

- **VA-API 硬解能力按设备枚举**：`va-driver` 不再写死 H.264 Constrained Baseline，改从 `/run/husk/media-codecs.txt` 读取宿主 `MediaCodecList` 上报的解码器 profile，只报设备声明且本驱动能解的 profile；设备没有 `video/avc` 解码器时报空列表，`vaCreateConfig` 返回 `VA_STATUS_ERROR_UNSUPPORTED_PROFILE` 让应用回退软解。`video_client` / `video-bridge` 的 `codec=c2.mtk.avc.decoder` 改为 `codec=auto`。随包资产：`husk_drv_video.so`（sha256 `5f4b0b67…`）、`libva_node_shim.so`（`35694193…`）、`husk-bridges`（`e7cf5c84…`）。
- **设置页精简**：移除「键盘 → 外接键盘使用系统输入法」与「诊断 → 网络诊断」两节。硬键盘先给系统输入法已是固定默认行为（没启用输入法时自动回落 evdev），不再需要开关；网络诊断导出只是排查期的一次性工具，不再占设置页。
- **增量包不再碰家目录**：container-assets 移除 `home/@HOME@` 下的 3 个文件与 4 条删除项（180→177 payload，484→480 delete），`ContainerAssetUpdater` 解析清单时直接拒绝任何 `home/` 目标（写/删都不行），CI 断言清单不含 `home/`。
- **蓝牙键盘回车失灵**：`WdKeyPolicy` 新增编辑/导航键判定，`shouldYieldToIme` 带 `composing`——组字时才让路给输入法，平时 ENTER/DEL/TAB/ESC/方向等直通 evdev；`WdIme.isComposingNow()` 以锚点真实组字 span 为准。

### 零、Husk 0.0.63 与镜像重打

- **loader 自解析 DT_RUNPATH / DT_RPATH**：不再依赖会过期的 `/etc/ld.so.husk-path` 索引，带私有库目录的程序（如 gnome-software 的 `libgnomesoftware.so.20`）在删掉索引后仍可启动；动态 `dlopen` 模块仍保留索引兜底。
- **镜像重打**：新镜像大小 `1,550,844,650` 字节，SHA-256 `abb3e22bc334bc3e5eaa665bf5088573deb4750f38f10010f04f0f58a220ddba`，117,114 个条目；原生包含 `pkexec` / `systemctl` 等兼容壳、`aria2c` / `notify-send`、18 个 Qt/Deepin 兼容依赖包（`linuxhub-compat-deepin 2.0.0` + 真实依赖）、GNOME Software 及 42 个离线依赖包（`gnome-software 46.0`）、`linuxhub-no-snap.pref`、`90-linuxhub-compat-pins`，以及被接管的 `pkexec` / `systemd` / `coreutils` hold 状态。
- **dock 默认加入「软件」并修好本体**：`favorite-apps` 在文件管理（Nautilus）之后新增 `org.gnome.Software.desktop`；`gnome-software 46.0` 与全部依赖真正烘焙进新镜像，镜像内的 `gschemas.compiled` 用完整 schema 集重编（含 `org.gnome.software`），不再用缺 schema 的缓存覆盖旧容器。
- **旧容器升级路径**：container-assets 只更新 dock schema 源文件，明确不再覆盖 `gschemas.compiled`；旧容器启动时按容器现有 schema 自动重编，缺 `gnome-software` 时用 APK 自带离线 `.deb` 闭包补齐；运行时继续用 APK 自带兼容壳/工具与 `linuxhub-compat-deepin` 迁移，并幂等写入 `90-linuxhub-compat-pins` 与 `apt-mark hold pkexec systemd coreutils`，旧容器不丢数据。

### 一、系统集成兼容层（所有 `.deb` / 安装链共用）

- **`pkexec` → `husk-su`**：容器没有 polkitd / logind，`spark-store`、`gdebi`、`spark-update-tool` 等通过 `pkexec` 调起的安装命令直接转交 `husk-su`，保留 `PKEXEC_UID`、`--user`、`--keep-cwd` 等调用方依赖的语义。
- **systemd 操作兼容壳**：`systemctl`（`daemon-reload` / `enable` / `start` / `stop` 等维护脚本动词成功，查询诚实返回未运行）、`loginctl`（返回桌面账号会话）、`systemd-detect-virt`（按普通主机处理）、`policy-rc.d`（返回 101，阻止无 init 环境下启服务失败），让 `.deb` 的 postinst/prerm 不再因没有 systemd 中止。
- **polkit 授权链**：guest 内以 fake root 启动 `polkitd`，并用 D-Bus `NameHasOwner` 确认 `org.freedesktop.PolicyKit1` 真正有 owner，避免残留进程让旧 `pgrep` 守卫误判。
- **标准 per-user runtime 桥**：会话总线同时监听 `/run/user/<uid>/bus`，并把 `wayland-0`、`pulse` 软链到真实 `$XDG_RUNTIME_DIR`，让 `pkexec` / `sudo -u` / 安装脚本在清空环境后仍能找到会话总线、Wayland 和 PulseAudio；独立应用会话只在没有活跃桌面占用时接管标准路径。
- **安装链工具补齐**：随 APK 补上 `aria2c` / `libaria2.so.0` / `libssh2.so.1` / `notify-send`（镜像或 apt 已有发行版版本时不覆盖）。
- **APT 层禁止容器内安装 snapd**：`snapd` 的 postinst 在无 `CAP_SETFCAP` 的容器里必然失败；它被 `gnome-software` 的 Recommends 拉入后会长期停在半配置状态，导致之后所有 `apt` 安装以非零退出、商店前端把已经装好的包报成“安装失败”。新增 `/etc/apt/preferences.d/linuxhub-no-snap.pref`，将 `snapd` 与 `gnome-software-plugin-snap` 固定为 `Pin-Priority: -1`（容器里 snap 本来就不可用）。

### 二、包名兼容垫片（dpkg 虚拟包，通用映射）

- 新增随包安装的 `linuxhub-compat-deepin 2.0.0`：星火商店里一批按 Deepin 或旧 Ubuntu 打包的 `.deb` 声明了 Ubuntu 24.04 已改名或不存在的依赖名，apt 会将其判为不可满足并拒绝安装。垫片只做 ABI 兼容的通用映射：
  - `libqt5qml-graphicaleffects` → `qml-module-qtgraphicaleffects`
  - `qtbase-abi-5-15-8` → `libqt5core5t64`（提供 `qtbase-abi-5-15-13`）
  - `libsane` → `libsane1`
  - `libturbojpeg0` → `libturbojpeg`
- 真正的缺失共享库 / Deepin 守护进程不做假映射；不改星火仓库、不改第三方 `.deb`。安装失败时不拦桌面启动，下次启动重试；即使 apt 因容器内原有半配置包返回非零，也会以 `dpkg` 最终安装状态为准判断成功。

### 三、B 组：网络 / 浏览器 / 包格式（收尾）

- **B1 网络诊断**：设置页「诊断 → 网络诊断」一键采集并导出 `/sdcard/Download/LinuxHub-网络诊断-<时间>.txt`，含 Android LinkProperties / NetworkCapabilities / DNS / MTU / 代理 / Data Saver / 电池白名单 / 进程状态，以及 guest 的 `resolv.conf`、`hosts`、`ip addr/route`（v4+v6）、`/proc/net/if_inet6`、`/proc/net/ipv6_route`、代理环境（脱敏）、MIME 与默认浏览器查询，和 DNS→TCP→TLS→HTTP 分层探测。
- **B2 切后台断网 / Agent 跑不了**：`DesktopSessionService` 前台服务 `START_STICKY`，启动时关闭 Android 幻影进程监控（`settings_enable_monitor_phantom_procs=0`，失败只记日志）；回前台发现桌面仍活着但 FGS 丢了会立刻补启。
- **B3 切网后应用仍“无连接”**：网络回调显式绑主线程 Looper，回前台主动刷新网络快照；Husk 假 netlink 增加 network.conf 快照与 `poll/ppoll` 切片拦截，快照变化时向 netlink 客户端推送默认路由变化（`RTM_NEWROUTE` / `RTM_DELROUTE`），GLib `GNetworkMonitorNetlink` 因此重新 dump 路由并刷新 `network_available`，不再需要重启应用。顺带补全 IPv6 地址、路由、`/proc/net/if_inet6`、`/proc/net/ipv6_route` 与合成的 IPv4/IPv6 默认路由。
- **B4 代理**：从 Android 全局代理生成 `http_proxy` / `https_proxy` / `no_proxy`（`localhost`/`127.0.0.1`/`::1` 不代理）并注入登录与会话进程。
- **B5 ChatGPT `token exchange failed`**：判定为 OpenAI 对出口 IP 的地区限制（直连 `auth.openai.com/oauth/token` 返回 403 `unsupported_country_region_territory`），以及登录时浏览器在前台、CLI 在后台被 B2 断网两件事叠加；非本地栈缺陷，B2 已修，地区限制需支持地区的代理节点（VPN 模式全容器透明生效，HTTP 代理模式走 B4 注入）。
- **B6 Chromium/Electron GPU 开关**：Husk `execpolicy` 支持 `LINUXHUB_CHROMIUM_GPU=1` 时不再注入 `--disable-gpu`；「实验室 → Chromium 硬件加速（实验）」二级页提供开关，默认关闭。容器内无 Chromium，未做真机 A/B。
- **B7 Qt WebEngine 沙箱**：guest 全局注入 `QTWEBENGINE_DISABLE_SANDBOX=1`（已确认可见）；容器内无 Qt WebEngine 应用，效果未实测。
- **B8 浏览器衔接**：`xdg-open https://…` 实测正常拉起 Firefox 并打开页面（真机截图确认），默认浏览器为 `firefox.desktop`。
- **B9 AppImage**：guest 全局注入 `APPIMAGE_EXTRACT_AND_RUN=1`，新增 `linuxhub-appimage` 包装器与 `.desktop`，注册 `application/vnd.appimage` / `application/x-iso9660-appimage` MIME 并写入 `/etc/xdg/mimeapps.list`（不覆盖用户已有选择）；`xdg-mime query default application/vnd.appimage` 返回 `linuxhub-appimage.desktop`。
- **镜像（整包 + 增量）**：上述 `linuxhub-appimage`、`linuxhub-appimage.desktop`、`linuxhub-packagekitd`、PackageKit service、修正后的 `linuxhub-system-bus.conf` 与 `/etc/xdg/mimeapps.list` 的 AppImage 关联一共 6 个文件，既烘焙进重打的 rootfs 镜像，也打进了 `container-assets` 增量包（revision `2027-01-02-husk063-b-group-v2`，177 个 payload、480 条删除项，家目录文件已移出，见第四节）；旧容器覆盖安装即由增量包拿到同一份文件，APK 启动时的幂等写入只作兜底。

### 四、硬件键盘回车 + 增量包不再碰家目录（并入 212）

- **蓝牙键盘回车失灵**：外接硬键盘的编辑/导航键（ENTER、NUMPAD_ENTER、DEL、FORWARD_DEL、TAB、ESC、INSERT、方向键、Home/End、PageUp/Down）在输入法**没在组字**时不再「让路」给 Android 输入法，直接走 evdev 进 guest。原来回车让路后会被输入法吞掉，即使输入法放行，单行 1×1 锚点 EditText 的 `shouldAdvanceFocusOnEnter()` 也会把它当「换焦点」直接消费，guest 收不到换行（「完全杀掉进程再进桌面，`python -V` 后回车不起作用，切一下安卓再回来才好」）。组字中（有 preedit）这些键仍让路给输入法确认候选 / 改 preedit；字母、数字、空格、Shift 组合照旧走输入法（中文组字不受影响）；Ctrl/Alt/Meta 组合、修饰键、CapsLock 永远直通。`WdIme.composing` 改为以锚点 Editable 里真实组字 span 为准，避免标志卡在 true；`WdKeyRouter` 对编辑键打 `editingKey code=… composing=… yield=…` 日志。
- **增量包不再覆盖家目录**：`container-assets` 移出 `home/@HOME@/.bashrc`、`home/@HOME@/.config/dconf/user`、`home/@HOME@/.config/fastfetch/config.jsonc` 三个文件（180 → 177 payload）以及 4 条 `home/` 删除项（484 → 480 delete），revision 升 `2027-01-02-husk063-b-group-v2`（manifest SHA-256 `ac65c617a0d51cb3670ac7ead2d40648904abd7f449868143608e3398a7839de`）。`ContainerAssetUpdater.parseManifest()` 硬性拒绝任何 `home/` 目标（写和删都不行），`verify-shipping-assets.py` 同步断言；新用户的 `~/.bashrc` / dconf 仍由镜像的 `/etc/skel` 首次登录种入，此后归用户所有，APK 更新不再动它。

### 五、已知限制

- **APM（Amber Package Manager）安装方式不可用**：APM 依赖 `bwrap` + `fuse-overlayfs` 的用户命名空间，Android app 域 seccomp 直接拒绝 `unshare(CLONE_NEWUSER)`（真机 `unshare -U` 返回 EINVAL，`bwrap` 报 `Can't read /proc/sys/kernel/overflowuid: Permission denied`）。无 root 下没有可行的用户态绕过；星火商店走 ssinstall/apt 的“商店 / 原本”路径不受影响。

## 1 月 1 日 · Myth-Horae（versionCode 210）

运行时底座继续使用 **Husk 0.0.59**（loader `8c01dc1e5b13…`）与 **HuskWD 1.0.0**，本轮只修桌面硬件中转与权限流程，不更换镜像、不改内核/root 语义。

### 硬件中转改为「全应用通吃」

- **声音输出**：桌面会话改由 PulseAudio 作为唯一混音器，PipeWire 通过 `libpipewire-module-pulse-tunnel` 把 PulseAudio 的默认输出发布成标准 PipeWire `Audio/Sink`（桌面里显示为「Husk 扬声器」）。PulseAudio 客户端（QQ/Electron/OBS 等）、ALSA（`/etc/asound.conf` 把 `default` 指向 pulse 插件）和 PipeWire/GStreamer 应用从此看到同一个扬声器；宿主仍由现有 `ContainerAudioBridge`（FIFO → AudioTrack）出声，播放链路已真机实测。
- **麦克风**：`pulseaudio.pa` 增加 `module-pipe-source`（`doro_mic`，48 kHz 单声道 S16），PipeWire 通过同一条 tunnel 以 `Audio/Source`（「Husk 麦克风」）暴露给全部应用；宿主新增 `ContainerAudioInputBridge`，用 `AudioRecord` 采集 PCM 写入 `/run/doro-audio/pulse-input.pcm`，并只在确有应用录音时启动采集（连续探测 FIFO 确被消费才启动 AudioRecord，停录后释放），待机不常亮麦克风指示；同时停用旧 WD 通道里常驻打开的 AAudio 输入线程（之前桌面活着就一直显示麦克风绿点）。
- **会话启动顺序**：`husk-media-session` 先启动 PulseAudio 并等待其 socket，再启动 PipeWire/WirePlumber（`pulse-tunnel` 只在模块加载时连接一次，不重试）；独立应用会话把输出、输入两条 FIFO 一并改写到各自的 `$XDG_RUNTIME_DIR`。
- **权限**：正式包主清单补上 `RECORD_AUDIO`（此前只在 debug 清单里），权限页新增「麦克风」卡片并纳入初始化硬件授权；相机沿用 `/dev/video*` + PipeWire 视频节点，授予 `CAMERA` 后所有桌面应用可见。
- 以上均不按应用写特判：所有桌面应用走同一套系统级设备节点与权限。

### GPU 按芯片补丁

- **骁龙 8 Gen 2（Adreno 740）+ Android 15 及以上**：新增按芯片补丁，`HuskRuntime` 写 `etc/husk/gpu-env` 时注入 `FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1`，让 Turnip 的 `TPL1_DBG_ECO_CNTL1.TP_UBWC_FLAG_HINT` 与 Android 15+ 新固件系统驱动一致，修复系统小窗、状态栏等由系统合成器参与 GPU 合成的场景闪屏。只在归一化型号命中 `adreno740`（`Adreno740` / `Adreno (TM) 740`）且 `Build.VERSION.SDK_INT >= 35` 时生效；Android SDK 同时落盘到 `etc/husk/android-sdk`，与 Husk `runtime/crates/gpu-env` 的 `CHIP_PATCHES` 保持一致。其他 GPU、旧 Android 不命中，不按应用写特判。

### 外接鼠标：统一照 Anland 上游

- `WdTouchInput` 的真实鼠标普通指针路径按 Anland v5 `MainActivity` 改写：`isMouseEvent` 只认 `SOURCE_MOUSE`（含 Android 14+ 物理触控板合成的 `toolType=FINGER` 事件，排除触控笔/触摸屏）；`ACTION_BUTTON_PRESS/RELEASE` 用 `actionButton` 修正部分驱动过期的 `buttonState`；五键映射补上侧键 `BTN_SIDE`/`BTN_EXTRA`；`ACTION_CANCEL` / 失焦 / `onPause` 只把 `savedBS` 中确实按着的鼠标键补抬；删掉自写的 `trackMouseTap()` 合成点击（它会把部分驱动的右键再补成一次左键，鼠标事件没被识别时还会落进触摸路径触发 `onTextInputTap` 弹软键盘）。
- 复查补齐的细节：物理触控板双指滑动的 Y 轴在自然滚动开/关时符号写反，已按上游 `Y = scrollY、X = -scrollX` 基准修正；鼠标事件不再触发 `releaseStuckModifiers`（部分鼠标/触控板 MotionEvent 的 `metaState` 为 0，会误抬还按着的 Shift/Ctrl）；`releaseAllMouseButtons` 只释放 `savedBS` 中确实按着的键，并在 `onPause` 也补一次释放。
- **右键不再退出桌面/应用**：很多 ROM 会把鼠标右键或侧键合成成 `KEYCODE_BACK`；照上游 Anland `isMouseKeyEvent`，`MainActivity.handleWdKey` / `GuestAppActivity.dispatchKeyEvent` 现在直接吞掉鼠标来源的 `KEYCODE_BACK`（鼠标键本身走 MotionEvent → `BTN_RIGHT`/`BTN_SIDE`），不再落进返回逻辑（双击返回退出桌面 / 桌面未显示时 finish 整个应用）。
- 设置页「自然滚动」此前只作用于屏幕双指滚动，现在真正映射到外接鼠标滚轮：开 = 双轴取反（内容跟手），关 = 上游 Anland 的传统滚轮方向；物理触控板双指滑动同样跟随该开关。
- **实体触控板多指手势**：按上游 `MainActivity.onTouchEvent` 分流，`MULTI_FINGER_SWIPE` / `PINCH` 转入独立的触摸转发账本送给 guest；`TWO_FINGER_SWIPE` 仍走滚轮，`HOVER_MOVE` 仍按普通鼠标处理。这条通道和手机屏幕触摸的 `rawTouch`、捏合呼出键条、软键盘逻辑完全分开，不互相影响。
- 尚未搬的上游能力：指针捕获 / 相对鼠标（`SOURCE_MOUSE_RELATIVE`、`CONSUMER_VAR_CAPTURE_MOUSE`，游戏和 3D 应用的鼠标锁定需要）以及捕获态下的原始 `SOURCE_TOUCHPAD` 触控板手势。普通桌面鼠标和 Android 14+ 实体触控板不走这条捕获路径，本轮未改。

### 硬件键盘：按键配对严格对齐上游 Anland v5

- `WdKeyInput.send` 收回到上游 `forwardKeyToLinux` 的规则：不再吞 `FLAG_CANCELED` 的事件（窗口失焦时系统补发的 `ACTION_UP` 会带该标志，吞掉会让 guest 永远收不到抬起，Shift/Ctrl 卡在按下态，表现为之后只能输大写字母、Shift+数字打不出上档）；按键路径不再调用从 Termux:X11 带过来的 `releaseStuckModifiers(e.metaState)`（部分蓝牙键盘 KeyEvent 的 metaState 不可靠，会把还按着的修饰键误抬掉）；没有配对 `DOWN` 的 `UP` 也不再发送（上游只发配对过的 release，避免撞上 guest XKB 对重复抬键的处理）。
- 失焦 / 隐藏时 `releaseAllForwardedKeys()` 逆序抬键、长按 `repeatCount > 0` 吞掉、`scanCode` 优先的 evdev 解析保持不变；这一处只改硬键盘，手机触摸板、软键盘、捏合键条的代码路径未动。

### 硬件键盘走 Android 外部输入法（照 Termux:X11，默认开）

- **硬键「输入法优先、不收回落」**：桌面窗口有焦点时 `WdIme` 的 1×1 锚点常驻焦点（不弹软键盘），Android 输入法会话保持存活（等价 Termux:X11 `LorieView` 一直 `requestFocus` + 提供 InputConnection）；`WdKeyRouter.shouldIntercept` 对普通打字键返回 false 让路 → 系统 `ImeInputStage` 先交给输入法（Gboard / 搜狗 / 讯飞…）组字、候选、上屏，文字经现有 `WdIme` 的 `commitText` / `setComposingText` → `WdBridge.textInput` 进 guest（软键盘中文用的同一条文本通道）；输入法不收的键从窗口回调落回 `WdKeyInput.send` → evdev，与 Anland 原样一致。
- **Ctrl / Alt / Meta 命令组合、Ctrl/Alt/Meta 键本身、CapsLock 永不让路**（`WdKeyPolicy.shouldYieldToIme`，同 Termux:X11 `no_modifiers` 语义）：Ctrl+C 之类直接 evdev；Shift 组合仍交给输入法完成大写/上档；BACK / HOME / APP_SWITCH / 音量 / 媒体键仍留给 Android 系统。本节的硬键盘路线取代 209 的「硬键盘纯 evdev 直通」，软键盘路径不变。
- 照 Termux:X11 补三处硬键规则：① 让路给输入法的键 UP 被输入法吃掉时 50ms 补抬（`WdKeyInput.onKeyYieldedToIme`，对应 `imeBuggyKeys`）；② `shouldBlockKeyEvent` 过滤键盘+触控板合体设备的杂散键；③ 长按 repeat 只在账本里按着时才吞。`releaseStuckModifiers(e.metaState)` 仍**不调用**（上轮实测会让部分蓝牙键盘误抬修饰键）。
- 设置页新增「外接键盘使用系统输入法」（`hardwareKbdUseIme`，默认开；关掉 = 纯 evdev 直通，Anland 原样）。没启用任何 Android 输入法、会话不在时自动退回纯 evdev。软键盘（语音/手写回读）、触摸板、鼠标、捏合键条未动。

## 12 月 31 日 · Myth-NewYearsDay（versionCode 209）

本轮升级底座：运行时从 **Husk 0.0.56** 换到 **Husk 0.0.59**（0.0.57 的 exec 热路径与加载器启动优化：每次 exec 只解析 / 打开目标 ELF 一次、`nr_boot` 符号查找改开放定址哈希、GOT `mprotect` 按页缓存、`getcwd(2)` 取代 `/proc/self/cwd`；0.0.58 撤回 0.0.57 的 `openat2(RESOLVE_IN_ROOT)` 快路并修 `SIGSYS` handler——Android 13 app 域 seccomp 把 `openat2` 拦成 `SIGSYS`：屏蔽信号的线程被内核直接杀（退出码 159），handler 无条件 `pc+4` 还会跳过一条指令把 ROOTFD 关掉）；0.0.59 补齐系统监视器所需的 `/proc` 观测面（CPU、内存、进程、磁盘、网络、文件系统）；此前 0.0.55→0.0.56 已完成路径层缓存第二轮 + `open` 快路。loader 为 `8c01dc1e5b13…`（SHA-256 `8c01dc1e5b13ec2a69549a25cfa5f351d34b6986d3eefa2059bad79f3cb8c225`），资产修订 `husk-runtime-0.0.59-20261231-r231`；呈现层保持 **HuskWD 1.0.0**。包名仍为 `com.linuxhub.myth`，可直接覆盖安装并保留容器数据。版本名由 Myth-Persephone 改为 **Myth-NewYearsDay**（元旦版）。

### 一、输入层重构：硬键盘与软键盘彻底分开

硬键盘（照上游 Anland v5 的 Forwarding 模型，不再经输入法）：

- `WdKeyInput` 重写：按住/抬起按 `deviceId + scanCode` 记账配对（`forwardedKeys`），长按 repeat 直接吞，`scanCode` 优先映射 evdev；删掉「输入法弹出时把可打印键交给 IME」和组字分支。
- 无障碍 `KeyInterceptor` 照上游改为「窗口有焦点就全拦」，不再按组字/修饰键挑着拦；关过滤或离开桌面时 `releaseForwardedKeys()` 把还按着的键补抬，修掉切窗口后卡键；键身份改为 `deviceId + keyCode + scanCode`。
- `WdKeyRouter`：桌面可见即拦，只放行 BACK / HOME / APP_SWITCH / 音量键；`WdKeyPolicy` 收敛为修饰键与 `hasGuestCommandModifier` 判定。
- 独立应用（`GuestAppActivity`）补上 `windowFocused`，修复独立应用里无障碍键路由不生效。
- 失焦/隐藏时统一 `releaseForwardedKeys()`，避免 ALT/TAB 之类修饰键卡在按下态。

软键盘（保留 208 的语音 / 手写回读，内核换成上游 SystemIME 的思路）：

- `WdIme` 删掉 `TextWatcher` 全量 diff —— 就是「输入 `【】(){}` 之后后续文本重复复制前面内容」的根因；改为只跟踪本次组字 `composingTrack` 与已发到远端的尾巴。
- `setComposingText` / `commitText` / `deleteSurroundingText` / `replaceText` / `setComposingRegion` 改增量：退格差异发 `\b`×N，新增文本走 `WdBridge.textInput`；`setComposingRegion` 用锚点区间重新 seed，修 `shado` + `shad` → `shadoshad` 重复。
- 回车 / 退格 / Delete / Tab / Esc / 方向 / 数字 → 直接 evdev（`WdKeyInput.sendEnter()` 固定 evdev 28）；Ctrl / Alt / Meta → 原始按键事件；可打印字符写锚点走文本通道。
- 新增 `canSendImeInput()` 闸门（连接活着 + 输入框焦点 + 窗口焦点）；`WdIme.onHardwareKey()` 在硬键进来时作废软键盘组字跟踪 —— 两条输入路线唯一交汇点。
- 新增 `WdImeDelta`（纯函数 diff）与 `WdImeDeltaTest`（6 项），`WdKeyPolicyTest` 重写。

### 二、界面：液态玻璃底部导航、顶部模糊、预测性返回

- 底部导航栏（主页 / 终端 / 设置）整段换成 Kyant0/AndroidLiquidGlass 官方 catalog 的 `LiquidBottomTabs` / `LiquidBottomTab`（新增 `LiquidBottomTabs.kt`）：64dp 外胶囊 + 56dp 内层、`vibrancy + blur(8dp) + lens(24dp)`、选中项玻璃胶囊跟随、按压折射与可交互高光；按「不要文字」只留三个图标。
- 顶部滚动模糊改用 miuix-blur 的 `progressiveTextureBlur`（依赖 `miuix.blur`，Android 13+ 走 RuntimeShader，低版本回退原 Kyant 实现）；新增 `rememberLinuxHubLazyListState()` 修快速 fling 时探针被回收导致模糊不触发 / 时有时无；滚动时标题从原位平滑移到居中，并加触感反馈。
- 返回手势改为 Android 14+ `PredictiveBackHandler`：左右边缘跟手位移 + 轻微缩放 + 淡出，松手提交才导航、取消回弹，转场方向跟随返回侧边；Android 13 及以下 / 三键导航保留应用内边缘拖动并补右缘；删除各页手写 `BackHandler`，由 `SwipeBack` 与 `MainActivity` 统一处理。
- 设置页新增「自然滚动」开关（设置 → 指针，独立应用同步）：默认开 = 内容跟手；关掉 = 传统滚轮方向（双轴取反）。
- 移除设置页「应用 GPU 加速（默认开启；关闭后强制软件渲染）」开关：桌面固定走硬件加速，Husk 自身的 GPU 探测与不支持时的回退照旧。

### 三、自动检查更新（新）

- 进入主页即检查一次 GitHub Releases 最新版：请求在 IO 线程，5 秒超时，24 小时最多一次，断网 / 报错全部静默。
- 有新版时在主页弹液态玻璃小窗（与文件传输页弹层同一材质 `GlassStyle.elevatedBlurRadius`）：左「不再提醒」右「前往下载」；说明最多 4 行、超出省略，不会被发布页长文撑爆；「不再提醒」只屏蔽当前 `versionCode`，更晚的版本照常提示。
- 关于页点「版本」这一行即可手动检查更新（不再单独加行）：检查中… → 有新版本弹窗 / 已是最新 / 检查失败。
- 修复检查更新误报：最新 Release 未挂 `update.json` 时返回「已是最新」，不再误报「检查失败，请检查网络」；只有请求 / 解析真的失败才返回 Failed，且失败不占用 24 小时自动检查节流。
- 版本比较只看 `versionCode`。发布端需在 Release 额外附 `update.json`：`{"versionCode":210,"versionName":"Myth-XXXX","apk":"LinuxHub-Myth-XXXX.apk","notes":"一两句更新说明"}`。

### 四、Husk 运行时与镜像

- 承接 208 V2 的 `/etc/group` 镜像修复与容器增量更新。
- **Husk 0.0.58**（撤回 `openat2` 快路 + 修 `SIGSYS` handler；0.0.57 的 exec 热路径保留）：真机 App 内装机后 GNOME 稳定、`gvfs-udisks2-volume-monitor` rc=0，点回收站 / 任务管理器正常（0.0.57 会以 `SIGSYS` 退出码 159 杀掉会话）；同机轮转基准（vs PRoot / proot-distro，同 rootfs 同脚本 3 轮中位数，2026-12-31 21:13 轮）`stat` × 20,000 30.1×、`open`+`close` × 20,000 21.7×、`find /usr` 26.5×、`tar` 16.0×、`grep -r` 11.9×、`git clone`+`status` 10.1×、`make -j4` 3.9×、fork+exec × 100 3.9×、顺序写 256 MB 1.1×；loader 级单次成本 `stat` 2.51 µs、`open`+`close` 3.69 µs；0.0.57 的同机 exec A/B `/usr/bin/true` × 50 4.36→2.98 ms/次（−31%）仍成立。
- Husk 0.0.56 路径层缓存第二轮：`stat` / `lstat` / `open+close` 与 `find` / `tar` / `git` / `make` 等路径密集负载的性能对比已重测并写入 Husk 仓库 `docs/BENCHMARKS.md`。
- 本轮不重打 rootfs 镜像：基线仍为 0.0.45，由 APK 运行时层覆盖到 0.0.59。
- 修复 GNOME 设置里的「网络」「蓝牙」面板被 `apt upgrade` 放回来：这两个面板一直靠 `/usr/share/applications/gnome-*-panel.desktop` 的分类字段隐藏（gnome-control-center 46 的 cc-panel-loader 不认 `Categories=Settings;` 就把面板整块跳过），12-30 19:00 用户自己跑 `apt-get upgrade` 把 `gnome-control-center-data` 从 46.7-0ubuntu0.24.04.6 升到 .7 时，dpkg 把 Ubuntu 原版 desktop 文件（带 `X-GNOME-ConnectivitySettings`）写了回来，面板就重新出现；现在把隐藏版 desktop 作为 APK 资产，每次起桌面由 `ensureGnomeSessionAssets()` 重铺，apt 以后再升级也不会再放出来。

## 12 月 30 日 · Myth-Cronus 208 V2（同版本修订）

本轮版本号保持 **versionCode 208 / Myth-Cronus**，不改变更新机制：仍由 `container-assets.manifest` / `container-assets.tar` 增量更新已有容器，基线镜像仍为 `rootfs-gnome-arm64.bin`。

### 一、键盘与输入法

- 新增 `WdKeyPolicy`，统一处理 `Ctrl` / `CapsLock` / `Alt` 组合键与输入法组字状态：`Ctrl+CapsLock` 后不再残留 Ctrl 锁存导致终端无法输入字符。
- `WdKeyRouter` / `WdKeyInput` / `WdIme` 调整组字与回车路径：软键盘与硬件回车在组字状态下仍固定走独立 Linux `KEY_ENTER`（evdev 28）通道，修复组字残留时字符丢失、回车不生效的问题。
- `MainActivity` / `GuestAppActivity` 同步输入焦点处理；新增 `WdKeyPolicyTest` 单测。

### 二、容器镜像与系统修复

- 重打 `rootfs-gnome-arm64.bin`：仅修复 `/etc/group` 一个文件块（`sudo` / `audio` / `dip` 三行粘连 → 独立行，并补 `nogroup`），整包逐字节比对确认其余内容零改动。
- `container-assets` 增量加入 `etc/group`：revision `2026-12-30-group-fix-v1`，175 个 payload；覆盖安装后已有容器自动更新，不需要重新初始化。
- `ensureSudoInstalled()` 的 `passwd` 就绪判定改为与 `su` / `sudo` 一致，接受 `installShadowTools()` 生成的 `husk-usermgr` 包装脚本，消除启动时与重写并发导致的 `passwd 提权位修复失败` 偶发报错。

## 12 月 28–29 日 · Myth-Cronus（versionCode 208）

本轮为 **Myth-Cronus 正式版本**，包名仍为 `com.linuxhub.myth`，可直接覆盖安装并保留容器数据。运行时升级到 **Husk 0.0.55**，呈现层保持 **HuskWD 1.0.0**，loader 为 `a81da350b18c…`（SHA-256 `a81da350b18ccfdd0b5112d1528a0f22a428f11b55417750320e073d8e1e969e`），资产修订 `husk-runtime-0.0.55-20261228-r225`。

### 一、GPU 渲染链路补完整（零拷贝 dma-buf 上屏）

- 修复标准 Wayland + EGL/GLES 客户端（`glmark2-es2-wayland`、WebKitGTK 等）能跑出分数但窗口黑屏 / 花屏 / 闪旧帧的问题，把 GPU 渲染 → 合成器上屏这段补完整：
  - Mesa 27 r2 的 `libEGL_mesa` 没有 KopperFallback；无 DRM render node 时 EGL 退回 swrast → `wl_shm`，Zink / PanVK 的 dma-buf WSI 根本没有被调用。源码重编为 `mesa-for-android-container_27.0.0-devel-20261025-r3`（10,154,634 B，SHA-256 `d73e7c5c3d44f1c884fd84e29518fb512d44609b1d3d8bf11dd147b7d941c0ec`），移除 r2；Wayland GL 客户端改走 Zink → PanVK / Turnip 零拷贝 dma-buf（`zwp_linux_buffer_params_v1`），不再落 `wl_shm`。
  - PanVK 在 kbase 上原先选 CPU / 软件 WSI；重编 `libvulkan_panfrost_husk.so`（16,128,472 B，SHA-256 `1e4bce8849f6a78528273645bada7e6ca69364fc170e6bf5ac4896ba6fcca4b8`）：默认启用 dma-buf WSI（`PANVK_KBASE_DRI3=0` 可关），接入宿主 `@linuxhub-gbm` 的 AHardwareBuffer dma-buf 分配（`PANVK_KBASE_GRALLOC`，带 ION / dma-heap 回退与 import flags 阶梯），JM 固定 2 秒 warmup 改为 `PANVK_KBASE_WARMUP_MS` 可选（默认 0）。
  - 宿主 `gbm_alloc.c` 的 `@linuxhub-gbm` 分配器由单连接串行改为每连接独立线程，`AHardwareBuffer_lockPlanes` / `unlock` 的 dlsym 改为 `pthread_once`，修复 panvk 多连接在 `recvmsg` 永久阻塞。
  - 重编 PanVK 时保留 H57 单全屏三角形 + scissor 的 `vk_meta_draw_volume` 修复（`vk_meta_draw_rects.c`），避免 Mali v9 / G77 JM 的缩放 `vkCmdBlitImage` 与 GNOME 概览缩略图黑三角回归。
- 实测（RMX3357 / Mali-G77）：`glmark2-es2-wayland --validate` 27 Success / 0 Failed；Wayland 走 `zwp_linux_buffer_params_v1` dma-buf、无 `wl_shm_pool`；截图正常，FPS 60 / Score 59；GNOME 概览缩略图无黑三角（H57 未回归）。高通未在新包复测；Chromium / Electron 仍按 Husk `execpolicy` 软件渲染，不在本项范围。

### 二、运行时（Husk 0.0.49 → 0.0.55）与系统集成

- **Husk 0.0.50**：`dlclose()` 后递增 `REPATCH_GENERATION` / `nr_repatch_invalidate()` 清空 `REPATCH_SEEN` 并重扫 link_map，修复 glibc 复用 load bias 导致新映射对象漏打 GOT 补丁；恢复 `libvulkan.so.1` / EGL 重载后的 ICD 路径翻译，`dlmopen()` 非 base namespace 同步覆盖。
- **Husk 0.0.51**：`/proc/self/exe`、`/proc/thread-self/exe`、数字 pid 与 `task/<tid>` 在 `readlink`、`stat` / `statx`、`open`（非 `O_NOFOLLOW`）、`access`、`realpath`、`execve` 上统一返回 guest 程序路径，修复 WPS 读取 `/proc/<pid>/exe` 落到宿主 `libld.so` 后退出 255。
- **Husk 0.0.52**：新增 `procview.rs` 统一 `/proc` 视图；`{exe,cwd,root}` magic link 按 guest 语义解析；补齐 `/proc/<pid>/{status,mounts,mountinfo}`、`/proc/<pid>/net/*`、`/proc/sysvipc/*`、`/proc/sys/fs/inotify/*`；`access()`、`xattr`、`statfs` / `statvfs`、`pathconf` 统一接入，非 guest 进程继续保持拒绝。
- **Husk 0.0.53**：QQ 仅在 `/opt/QQ/qq` 路径注入 `--ozone-platform=x11`，修复 QQ NT 3.2.x 带 `login.enc` 快捷登录时第二次启动没有窗口；不重置账号数据，其他 Chromium / Electron 应用继续 Wayland。
- **Husk 0.0.54**：WPS 在 XWayland 下注入 `GDK_BACKEND=x11`；仅对 WPS CEF 子进程移除继承的 `VK_ICD_FILENAMES` / `VK_DRIVER_FILES`、阻止 `gpu-env` 填回设备级 PanVK ICD，并改用 WPS 自带 `addons/cef/vk_swiftshader_icd.json`；WPS 主进程、GNOME / Mutter 与其他应用继续使用设备级 PanVK。修复登录页白屏、超时 `-1002` 与 CEF GPU `FATAL`。
- **Husk 0.0.55**：通过 ELF 头 512 KiB 内 `BUN_1.` 符号版本串识别 Bun（含 `bun build --compile` 单文件）；命中进程 `getcwd` / `readlink(at)` / `realpath` 返回 rootfs 真实路径，exec 层改写 `HOME` / `XDG_*` / `TMPDIR` 与 argv 中 guest 存在的绝对路径（含 `--outfile /tmp/...` 目标）；`/sdcard`、`/storage/emulated/0`、`/proc`、`/dev`、`/sys` 不动。修复 `bun` / `opencode` 的 `could not read the current directory` 与 `/tmp` ENOENT。
- 宿主新增系统控制桥（`SystemControlBridge` + GNOME 控制中心扩展）：桌面内音量与亮度滑条直接控制真实 Android 媒体音量与屏幕亮度，并回写状态保持同步。

### 三、容器、GPU 与包管理

- GPU 兼容矩阵更新：Mali v9–v14 已获实机或用户反馈确认可进桌面，v6/v7 Helio 尚未实测；G710 / G715 / v14 来自平台用户反馈，原始六台阶日志与 30 分钟曲线未归档。
- 图形运行库升级为 `mesa-for-android-container_27.0.0-devel-20261025-r3`（详见第一节），移除 r2。
- 重打 `rootfs-gnome-arm64.bin`（1,532,213,680 字节，115,364 个条目，SHA-256 `18363fe071eb43d7fbdebd23f7e7ba01e93b73c592a38438bf797ecc73dcb5f3`）；容器 delta 修订 `2026-12-30-group-fix-v1`（175 个 payload，484 条删除项）：
  - 从镜像中剔除 fcitx5，并加 apt pin 阻止其被重新安装；
  - 用 apt preference 与 dpkg 配置锁定随包 glibc / libc-bin，避免 `apt-get upgrade` 覆盖 Husk 补丁版 libc 与 ldconfig；
  - 移除 WPS 自带旧 `addons/cef/libm.so.6`；
  - 在镜像内 `10_gnome-shell.gschema.override` 固定 dock 默认收藏（火狐 / 终端 / 文件 / 文本编辑器 / LibreOffice / 设置）并重编 `gschemas.compiled`，删除旧 `apply-ubuntu-defaults.sh` 与运行时修复逻辑。
  - 修复镜像内被写坏的 `/etc/group`（`sudo` / `audio` / `dip` 三行粘连），拆回独立行并补 `nogroup`；同一份修好的 `etc/group` 已加入 `container-assets` 增量，已有容器覆盖安装后由原更新机制自动应用。

### 四、界面与体验

- 桌面启动加载页改为横屏开机动画：视频播完后图标上移并衔接加载转圈与 Ubuntu 官方商标，持续到桌面首帧；支持自定义圆形头像（默认 LinuxHub 头像）。
- 设置新增二级「外观」页：壁纸与头像统一管理，选择壁纸后进入裁剪，深浅色下文字自动适配，修复换壁纸后文字与背景糊在一起的问题。
- 文件传输页修复添加 / 删除不生效、桌面看不到新文件的问题；补齐「显示应用」抽屉缺失的时钟图标（Yaru 大小写别名图标）。
- 统一 `WdIme` 输入通道，修复浏览器等应用点击输入框不弹软键盘、Ctrl+Space 后终端无法输入的问题；音频桥（`ContainerAudioBridge`）改为固定小容量 FIFO 并锚定 pipe，降低延迟、改善音画同步。
- 软键盘回车从输入法组字与文本通道中剥离，固定发送 Linux `KEY_ENTER`（evdev 28）：覆盖 `performEditorAction`、`sendKeyEvent`、`commitText` / `setComposingText` / `replaceText` 中的换行与混合文本；回车前先结束组字并同步文字，修复 TUI 菜单和网页表单回车不稳定。
- 独立应用（`GuestAppActivity`）补接 `WdTouchInput.onTextInputTap` 与 `showKeyboard()`，轻点输入框即可拉起系统输入法（软键盘 / 语音输入）；`WdIme.imeVisible()` 改为查询所有存活画布，修复独立应用与完整桌面并存时问错窗口、误判键盘未显示的问题。
- 桌面 SurfaceView 改为全屏承载 + 原生视口渲染：新增 `WdDesktopLayout`，不再用 Compose 旧约束缩放居中，修复进入桌面时 View 被摆到 660,-660 的错位；`WdTouchInput` 复用与渲染同一个 `WdGeometry.viewportRect`，先减偏移再缩放，黑边不吃点，触摸板模式整屏可用。

### 五、验证

- 已构建 `versionCode 208`（1,886,917,335 字节，SHA-256 `a2d7a092b355953ea8e35e1aa967e5f716f72a40225d0660c79842d21cd76e9b`）并用真机 RMX3357（MT6893 / Mali-G77，Android 13，2400×1080）覆盖安装验证；最终包已由维护者实机验收通过。
- GPU 实测（RMX3357）：`glmark2-es2-wayland --validate` 27 Success / 0 Failed；Wayland 走 `zwp_linux_buffer_params_v1` dma-buf、无 `wl_shm_pool`；截图正常，FPS 60 / Score 59；GNOME 概览缩略图无黑三角（H57 未回归）。高通未在新包复测。
- 桌面实测：横屏 native `0,0-2400,1080`；custom 1280×800 居中 `336,0-2064,1080`；竖屏 `0,862-1080,1537`；点黑边不会产生触摸事件，点 dock 可正常启动 Firefox；触摸模式 1/2/3 均跑过，mode 3 点击实测成功。本机走 direct 路径，host-AHB 路径未在该机触发，仅完成代码路径核对。
- Dock 实测：`favorite-apps` 为 6 项，顺序为火狐 / 终端 / 文件 / 文本编辑器 / LibreOffice / 设置（+回收站），旧脚本不存在。
- 本版本已推送 GitHub Release（`myth-cronus` tag），主 APK 与两款配套权限应用均已上传。
- 输入法与软键盘回车回归：`:app:testDebugUnitTest` + `:app:assembleRelease` 通过，最终包覆盖安装到真机并由维护者验收通过。

## 12 月 26 日 · Myth-Apollo（versionCode 207）

本轮为 **Myth-Apollo 正式版本**，包名仍为 `com.linuxhub.myth`，可直接覆盖安装并保留容器数据。运行时升级到 **Husk 0.0.49**，呈现层升级到 **HuskWD 1.0.0**，loader 为 `20c8601684db…`（SHA-256 `20c8601684db01f9423ee118204f34304fe1aceb5395c6e81ad438eb4cd885c2`），资产修订 `husk-runtime-0.0.49-20261226-r217`。

### 一、直接触摸（原生 Linux 触摸）

- `WdTouchInput` 直接触摸路径重写为与 Termux:X11（Lorie）一致的原生触摸语义：不再把触摸翻译成鼠标事件或猜测手势，单指点击 / 拖动 / 滚动 / 选择以及双指捏合之外的窗口移动、边缘拉伸、拖放全部交给 Mutter 与桌面应用原生处理。
- 事件顺序与 `InputEventSender.sendTouchEvent()` 对齐：DOWN / POINTER_DOWN 发 Begin；UP / POINTER_UP / CANCEL 先补最终坐标 Update 再 End；一个 MotionEvent 的点放进同一批，批尾只发一次 TOUCH_FRAME；补齐 CANCEL、抬手清理、触点槽位与捏合判定（0.86 / 1.16）。
- 修正 DING 桌面点击、双击、长按、拖动与 `.desktop` 启动路径混用的问题，解决应用偶发点不开、长按有效但启动失败、抬手后窗口回弹；同步更新 DING 桌面 JS 与 `mutter-46.2-huskwd.patch`。
- Mutter / Anland 移除 pointer 模拟，改为原生 Clutter touch：补 touch slot、最后坐标、光标显隐同步、坐标映射与异常触摸帧保护。

### 二、HuskWD 1.0.0

- `husk-wd` 收口到 `1.0.0`，更新 `VERSION`、`CHANGELOG.md`、`README.md` 与 Mutter 补丁。
- GNOME / Mutter 与 KDE / KWin 的 Anland 输入后端同步到原生触摸语义，显示 / 渲染与双平台资产一并更新。

### 三、输入法、设置与网络

- `WdIme` 改为挂进窗口根布局的 1×1 输入锚点，处理 attach / detach 生命周期；独立应用与桌面统一通过 `WdIme.showForHost()` 拉起输入法，并补齐 IME resize / inset 处理（独立应用模式补 `SOFT_INPUT_ADJUST_RESIZE`）。
- 设置页恢复「直接触摸」模式并整理设置分组：显示后端 / 合成器说明、分辨率模式、显示缩放、精确与自定义分辨率、桌面帧率、强制方向、保持屏幕常亮等统一到同一套玻璃分组，补充自定义图标与恢复默认逻辑，移除 WD 下不生效的旧选项。
- 新增 `HuskNetworkConfig`：DNS / `resolv.conf` / `network.conf` / `gai.conf` 与 wget / curl / apt 网络配置独立成类，并在默认网络或 DNS 变化时自动刷新。
- 页面转场重叠状态按页隔离，修复新页首帧被上一页污染；顶部模糊改为 150 ms 时间插值淡入淡出。

### 四、通知与上岛

- 前台通知不再设置 `largeIcon`，小图标改用带安全边的 `ic_island_capsule` 并写入 `android.app.preferSmallIcon=true`，修复 ColorOS 展开态出现两个图标、胶囊态左侧图标缺失 / 缺角。
- vivo / iQOO 岛与小米 HyperOS 3 岛图标改为 `ic_launcher_linuxhub_foreground`；vivo 通知 `smallIcon` 改用全透明 `ic_stat_linuxhub_blank`，各密度 `ic_stat_linuxhub.png` 同步更新。

### 五、运行时、容器资产与构建

- Husk 运行时升级到 **0.0.49**：loader、libc、`husk-usermgr`、`husk-ldconfig`、`husk-su`、`husk-init`、PipeWire / V4L2 桥接、Mutter WD 库、VA 与 PanVK 资产按 `r217` 校验；补齐 Mutter 默认插件链接，并在统一 `gpu-env` 中注入 `MOZ_SHM_NO_SEALS=1`。
- 重建 `rootfs-gnome-arm64.bin`，重新打包 `container-assets.tar` / `container-assets.manifest`（修订 `2026-12-26-ding-touch-rootcoords-v2`，45 → 48 个 payload）与 `tools/offline/rootfs-image.lock.json`。
- 缓存预热标记改为只按 `ASSET_REVISION` 判定，Husk loader 换代时重新走一次冷缓存首启。
- 更新 `HuskHardwareAssetsTest`、`GnomeDesktopCompatibilityTest`、`verify-shipping-assets.py` 与发布文档；最终 APK 已重新构建并覆盖安装验证。

## 12 月 21 日 · Myth-Poseidon（versionCode 205）

本轮为 **Myth-Poseidon 正式版本**，包名仍为 `com.linuxhub.myth`，可直接覆盖安装并保留容器数据。运行时升级到 **Husk 0.0.46**，loader 为 `0686acc43985…`（SHA-256 `0686acc43985b6881b1494537a463086e596ec2d327eb1ba88f880215c1c9f71`），资产修订 `husk-runtime-0.0.46-20261221`。

### 修复与审计

- 随包 Ubuntu 24.04 ARM64 镜像及覆盖安装增量已携带有效的 USTC arm64 APT `Packages` / `InRelease` 索引（`noble`、`noble-updates`、`noble-security`、`noble-backports`），恢复 `apt-cache policy` 查询和软件安装能力。
- APK 覆盖安装的容器增量资产同步携带 APT 源、索引与 Husk 0.0.46 运行资产；旧容器缺少索引时启动维护流程会自动补刷。
- Husk 运行时同步更新 loader、libc 配套资产、`husk-usermgr`、`husk-ldconfig`、`husk-su`、`husk-init`、会话初始化脚本、PipeWire 与 V4L2 桥接库，并同时刷新 `/usr/bin` 与 `/usr/sbin`。
- 完成 GNOME 桌面迁移收口：移除失效的 XFCE / Plank / WhiteSur / genmon 旧实现，只保留 Husk Android 窗口桥和 `.deb` 安装器，并新增旧容器兼容清理。
- 台前调度补齐拖拽恢复落点、空白区域命中和快速操作竞态修复；上岛补齐小米 HyperOS 3 焦点通知 / 超级岛通道，同时保留公开 Android Live Updates 与 vivo 私有通道。
- 桌面返回键改为 2 秒内连续两次才执行动作，可选“呼出键盘”或“返回主页”；单次返回只拦截，避免误触。
- 清理现役文档中残留的旧版本、旧运行时、旧 loader 哈希与不存在的 Claude Code 离线包声明，统一为 Myth-Poseidon / 205 / Husk 0.0.46 / CodeBuddy Code CLI 2.191.3。
- 重新锁定系统镜像大小、SHA-256、解包条目与必需文件，并增加 APT 索引、运行时资产、容器增量清单和发布文档一致性门禁。

## 12 月 21 日 · Myth-Hera（versionCode 204）

本轮是 **Myth-Hera 正式版本**（不是补丁），包名仍为 `com.linuxhub.myth`，可直接覆盖 Zeus 202 / Hades 203，不需要重新初始化。运行时随包升级到 **Husk 0.0.43**，loader 为 `784dcdd81cfb…`（SHA-256 `784dcdd81cfb7d04cc25a78f570dcc344d1945b3888f371485e5ea7a51b1a83d`），资产修订 `husk-runtime-0.0.43-20261221`。

### 一、台前调度（Beta）与独立应用（Beta）

- **台前调度（Beta）**：新增 GNOME Shell 46 扩展，提供窗口分组、舞台切换、侧栏卡片、窗口快照、拖拽合并、空 Stage 切换、最大化 / 全屏 / 工作区状态、锁屏恢复和持久化；入口固定在桌面控制中心，安卓侧实验室页面只作说明。
- 窗口最小化改为**假最小化**：窗口保持 mapped 并留在合成器里，只从桌面移开，卡片继续使用实时窗口快照；恢复、最小化、快速连续点击和最小化动画补齐状态保护与过渡。
- 修复启动时持久化窗口模板延迟恢复导致的窗口重叠与后台卡片误显；空白区域点击改为按真实桌面命中判断，避免误触顶栏 / Dock。
- **独立应用模式（Beta）**：实验室可选择单个 Linux 桌面应用，以独立 Android 任务启动最小 Mutter 会话；支持独立快捷方式、任务卡片、真实图标、自定义名称 / 图标、每个会话隔离的音频 / 会话状态和 GPU 继承，不再运行第二套 GPU 选路。
- **Android 原生应用窗口（Shizuku）**：继续保留逐应用 VirtualDisplay + MediaCodec + GNOME / Mutter 窗口链路，支持最多 4 个窗口、真实应用图标与 Wayland `app_id`、鼠标 / 触摸板 / 滚轮 / 硬件键盘 / 文本输入注入；不依赖厂商自由窗口特性。

### 二、上岛（Beta）与实验室

- 实验室新增 **上岛（Beta）**：桌面启动后通过 Android 公开的 Live Updates / promoted ongoing 通知显示运行状态和运行时长；点击通知卡片进入桌面。
- vivo / iQOO 使用私有原子岛通道；其他系统按公开通知通道工作，不支持 promoted ongoing 时自然退化为普通前台通知，不申请额外权限。
- 上岛只映射桌面真实启动时间，不提供自定义内容输入。
- 实验室入口统一改为「进入」，原生 APK 应用、独立应用模式、台前调度和上岛均标注 Beta，并在页面底部补充 Beta 说明。

### 三、液态玻璃、连续曲率与按压动效

- 所有玻璃控件接入苹果连续曲率 R 角；统一 `GlassPane` 按压状态：按下 Snappy 缩放、松手 Smooth 回弹。
- 按住后玻璃随手指方向实时位移，并向拖动方向拉伸、另一侧收缩，同时轻微压扁；位移只保留小段，松手回弹。
- 底部菜单栏整条接入跟手偏移与回弹；嵌套玻璃不再重复位移，避免只有文字或内部内容被单独拉动。
- 主页初始化状态改为标题右侧浮空玻璃状态球：已初始化（绿）、待初始化 / 未完成初始化（橙，点击进入修复页）、需重开桌面（橙，点击清除提示并打开桌面）。
- 液态玻璃回弹改为屏幕坐标实时采样：`ScreenSpaceBackdrop` 用完整逆矩阵保持背景与屏幕坐标对齐，回弹不再把背景一起拉走；底栏改为实心 / 空心图标弹性切换与长按跟手光晕。
- 顶部覆盖层改为无圆角、无描边、无高亮的全宽纯模糊带，纵向从上到下连续渐隐，内容真正进入标题覆盖区域后才出现，空白 / 页面顶部不显示黑层。
- 移除页面里遮挡采样的纯白底、白纱和旧玻璃遮罩，恢复壁纸 / 水印透出；5% 黑玻璃面保留；已初始化状态球、设置页返回按钮等小玻璃控件与其它玻璃统一采样背景。
- 文件传输二级 / 三级弹层保留真实模糊与玻璃操作层；文件打开、重命名、属性等弹窗统一走 overlay 玻璃。

### 四、终端、文件、关于与远程桌面

- 终端标签栏改为名称在前、关闭叉号紧跟其后，最后一个叉号紧贴加号；终端栏进出使用整体动画；终端欢迎卡改为适配手机窄屏的 LinuxHub 紧凑信息卡，带 fastfetch 不可用时的纯文本回退。
- 文件传输支持 Android / Linux 双栏浏览、长按多选、复制、移动、返回上一级、前进后退、新建文件夹和刷新；支持系统应用打开文件、真图缩略图与双栏操作。
- 关于页新增「支持 & 打赏作者」入口、赞赏码保存到相册和 B 站官网入口；赞赏完全自愿，不影响功能与更新。
- USB / 局域网远程桌面支持在手机扬声器和电脑扬声器之间切换；电脑端通过独立音频 WebSocket + Web Audio 播放，手机本地输出自动暂停。
- 桌面空白点击、长按菜单、窗口最小化 / 恢复和输入路径继续收口，减少快速操作时的状态叠加；移除本地桌面、远程桌面等不需要标题页面上的额外标题，USB 连接与局域网连接等 APK 设置页标题和返回键保留。

### 五、运行时、容器资产、构建与文档

- 随包更新 Husk 0.0.43 loader 与 CodeBuddy npm 2.191.3 离线包；CodeBuddy 改走容器 Node.js 22，避免原生二进制在 4.19 内核上的 `gettid` 循环。
- 新增 APK 覆盖安装后的容器差异资产更新：按 `ASSET_REVISION + versionCode + lastUpdateTime` 与清单哈希应用新增 / 更新 / 删除项，只改真实变化，不重新初始化 rootfs。
- 缓存预热标记改为按 `ASSET_REVISION + versionCode + lastUpdateTime` 失效，覆盖安装后会重新走一次冷缓存首启提示。
- 统一终端 LinuxHub 品牌、`doro-fetch` 欢迎卡与离线容器资产；补充容器资产更新单测。
- 修复 `docs/ai`、README、AI 索引、发布命名和离线资产说明中的 Hades / 203 / Husk 0.0.41 旧口径；当前版本统一为 **Myth-Hera / 204 / Husk 0.0.43**。
- 主仓库 README 第一张截图已替换为 12 月 20 日最新 GNOME 桌面实拍图；README 补充实验室 Beta 功能、连续曲率与按压动效、顶部纯模糊带说明。
- 发布资产继续附带 **Shizuku** 与 **黑域 / 黑阈（Brevent）** 官方 APK，并在 Release 顶部说明两者用途。

## 12 月 17 日 · 十七号补丁（Myth-Hades · versionCode 203）

> 覆盖安装，不需要重新初始化；运行时与系统镜像未变（Husk 0.0.41 / Ubuntu 24.04.4 LTS / GNOME 46 / Mutter 46 / Wayland）。本轮补完主页初始化状态、液态玻璃回弹、底栏交互与文件弹层模糊，并已实机验收通过。

### 一、主页初始化状态移到标题右侧浮空玻璃球

- 移除「当前环境」卡里的 `已初始化 / 待初始化` 文字，以及「首次初始化已完成」「未完成初始化」两张整宽玻璃卡。
- 在 `LinuxHub` 标题右侧新增独立浮空玻璃状态球，玻璃参数与其他 `GlassPane` 完全一致：
  - `已初始化`（绿，仅展示）；
  - `待初始化` / `未完成初始化`（橙，点击进入初始化修复页）；
  - `需重开桌面`（橙，点击清除提示并打开桌面）。

### 二、液态玻璃回弹改为屏幕坐标实时采样

- 根因：Android 12+ 默认 overscroll 在页面录制完成后调用 `RenderNode.stretch()` 整页拉伸，玻璃里已经采样的背景也会一起被拉走，回弹时像把旧壁纸焊在玻璃上。
- 新增 `AppleGlassScene`：用 Compose 官方 `OverscrollFactory / LocalOverscrollFactory` 扩展点在 Compose 层实现回弹（`scaleY` + 弹簧），不再走系统整页 `RenderNode.stretch()`。
- `ScreenSpaceBackdrop` 用 `LayoutCoordinates.transformFrom` 计算完整逆矩阵，替代库里只做平移的 `localPositionOf`；玻璃外形可以跟着回弹变形，内部背景始终按当前屏幕坐标对齐。
- 不使用机型分支，不关闭回弹，不关闭液态玻璃；回弹观感为 `scaleY + spring` 近似系统拉伸。

### 三、底栏重做：取消液态选中泡，改实心图标 + 光晕

- 保留底栏整条液态玻璃底，去掉选中项下方的液态玻璃泡。
- 主页 / 终端 / 设置三个页签选中时由空心图标弹性切换为实心图标（Material Symbols，新增对应 filled 矢量）；未选中保持空心。
- 长按页签出现跟随手指位置的白色光晕，按下保留原有回弹与触感反馈。
- 右侧「打开桌面」玻璃圆钮保持原样。

### 四、文件传输二级 / 三级弹层玻璃真正模糊

- 上一版把 `strength` 设为 `0.48f` 只改变 `lens()` 折射；仓库内 `liquidglass-release.aar` 的 `LiquidGlassSurface` 没有调用 `blur()`，所以当时没有出现真正的背景模糊。
- `GlassPane` / `GlassDialog` 新增独立 `blurRadius`；`blurRadius > 0` 时走包含 `vibrancy() + blur() + lens()` 的 `glassPanel` 路径，模糊不再绑在 `strength` 上。
- 文件操作二级菜单与「复制 / 移动」确认三级页主体 8dp 模糊，内部操作 / 确认玻璃块 6dp；覆盖 `FileActionSheet`、`FileInfoDialog`、`RenameDialog`。
- `AppleGlassScene` 同步提供 `LocalGlassBackdrop`（page 用 `screenBackdrop`，overlay 用 `combinedBackdrop`）。

## 12 月 15 日 · 十五号补丁（Myth-Hades · versionCode 203）

> 桌面家族第一个新版本名。运行时标号推进到 **Husk 0.0.41**（GPU 分档随这一版一起发）。12 月 14 日首包后，12 月 15 日追加 Android 原生应用独立窗口并补发补丁包；App 侧不碰系统镜像，覆盖安装即可，不需要重新初始化。

### 一、初始化体验重做

- **首屏重写**：大图标（居中偏上）+ `LinuxHub` + 一行副文 + 一行「约 1–2 分钟 · 需要 6 GB 可用空间」，底部一颗液态玻璃圆钮进入下一步。原来那三段落技术介绍删除。
- **新增「环境检查」页**（运行准备之后、创建用户之前）：只回答一件事 —— **这台机器能不能把 husk 跑起来**。
  - 把 APK 里的 `libld.so` 解到 cache、给执行位、**真 exec 一次**；`SIGILL` / `SIGSEGV` / `126` / `127` 判失败并挡住下一步。
  - 可用空间 < 6 GB 判失败；内存 < 4 GB 只警告。
  - **不判断 GPU**：软件渲染一样能进桌面，不能拿 GPU 把人挡在门外。
- **初始化流程转场**：五个步骤原来是同层交叉淡入（白底同构图，看起来像瞬间换屏），改成按步骤序号左右滑（320ms）。

### 二、天玑新驱动（arch 分档）

- 新增 universal 驱动（Mesa 26.3.1，覆盖 v6–v14，含 `G925-Immortalis`），随包内置 33.9 MB。
- 会话启动前用 `husk-gpu-probe` 直接读取 kbase `RAW_GPU_ID`，按 Mesa 的 `pan_arch()` 规则计算 arch：**universal 新驱动是默认，只有权威 arch ≤9 才选旧驱动**；内核结果标记为 `authority=authoritative_arch scope=arch`，只对 arch 负责。内核 UAPI 不可用时，`deviceName` 只作为 `fallback_name` 诊断，不参与 ICD 选择，仍保留新版并记录 `not_authoritative_kbase_default_newgen`。探针与最终选路分别写入 `/tmp/doro-gpu-probe.log`、`/tmp/doro-gpu-selection.log`；arch ≥10 时用 `--vk` 实测候选 ICD，失败记录 `newgen_vk_unavailable_default_newgen`，不会再偷偷降级到旧驱动。
- 旧档自动补 `PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1` / `MESA_VK_IGNORE_CONFORMANCE_WARNING=1`（上游 panvk CI 同款）。
- 说明：旧驱动没有 `G925` 这一行，会把 G925 认成 `G725`；新驱动才有真名。用户侧 2026-12-14 已确认：天玑 8200（G610 / v10）、天玑 8300 系（G615 / v11）、**v12 整档（G720 MC12，含天玑 9300 / 9300+ / 9400E）**与 **v13 整档（G925 MC12，含天玑 9400 / 9500S）**均可正常使用；9500S PanProbe 为 41 项全过。v12 早期白横线不再作为阻塞项。
- 撤回全局 32/16 客户区对齐：该规避会同时改变 Qualcomm 与 MediaTek 在 `exact / custom / scaled` 下的桌面尺寸。9400E 小窗或大窗 139 与 AFBC/WSI pitch 的关系尚未证实，但 V12 整档已由用户确认可用；历史 9500S 小窗 139 也不再作为 V13 的发布阻塞项。
- **Mali 首次上屏严格按权威探针选路**：WD 在第一次 attach 前等待完整 kbase 结果，不再先把新驱动画面挂上去再重判。`probe_rc=0 / source=kbase / authority=authoritative_arch / arch>=0` 才算权威；旧档 `arch<=9 + 旧 ICD` 首次直接走 `direct`，新档 `arch>=10` 走宿主线性 AHB 的 `host-ahb`。探针缺失最多等 5 秒，之后按新驱动安全默认上屏，并把原因写入日志。高通不进入这套 Mali 策略。
- **新代 Mali 本地宿主呈现**：权威 `arch >= 10` 时复用远程呈现的宿主线性 AHB 环。guest 只渲染进宿主分配的线性 buffer；宿主 `AHardwareBuffer_lock` 后上传到 GL，由 `eglSwapBuffers` 产生 Android 显示 fence。GLES3 用 `GL_UNPACK_ROW_LENGTH` 直接消费 gralloc stride，GLES2 保留逐行打包兜底；本地帧率继续使用设置页 `desktopFps`，分辨率继续使用 `native / scaled / exact / custom`。高通、旧 Mali v9 和远程编码器的 ES2 路径不变。RMX3357 全新初始化已抓到 `hostPresentNewgen=false / arch=9 / waitedForProbe=true`，最终 `后端=direct`；v12/v13 两整档已由用户实机确认可用。

### 二·补、加载器随包更换（12 月 13 日夜）

- `assets/husk/arm64-v8a/libld.so`：`5818d8c1…` → **`91711f0b3c11…`**（1,398,272 B，Husk 0.0.41 发行包同源，同机连编两次同哈希）。
- 补上 **`openat2` 入口**与 **`syscall(437)` 分发**：Android app 域 seccomp 直接拦 437，GNU tar 的目录 fd 缓存拿不到 → 嵌套解包必 139；glibc 2.39 又不导出 `openat2` 符号，想用它的程序只能自己发裸号。
- 覆盖安装即生效：`ensureInstalled` 按 `LOADER_SHA256` 自愈，不需要重新初始化。`libc` 一行未动（仍是 `49a8d415…`）。

### 三、其它

- **远程声音可切到电脑扬声器**：USB / 局域网远程桌面新增「手机扬声器 / 电脑扬声器」二选一。默认仍走手机 `AudioTrack`；切到电脑后暂停手机本地播放，把同一份 44.1 kHz 双声道 PCM 经独立 `/audio` WebSocket 送到浏览器，用 Web Audio 连续排程播放；断开或切回手机时自动恢复本地输出。两处远程页共用同一状态，不改变视频编码链路。
- **文件传输二级 / 三级菜单玻璃**：操作菜单与「复制 / 移动」确认页共用同一张 `GlassDialog`，当时把 `strength` 设为 `0.48f`；此项只改变折射、并未调用 `blur()`，真正的背景模糊在 12 月 17 日补丁修复，见上方条目。
- **报错面板统一**：所有失败态换成 systemd 风格（`[ FAILED ]` 标题 + 原因 + 建议动作），不再是一个冷冰冰的退出码。
- **主页背景**：默认 Husk 标志水印，设置里可换任意壁纸；被换掉之后水印不再回来。
- **远程桌面滚轮**：USB / 局域网连接下滚轮默认可用，不必先拖右侧滚动条。
- **设置精简**：摘掉「自动方向」与「直接触摸」两个入口（后者代码保留，仅关闭 UI 通道），存量值一次性迁移。
- **兼容性台账与实机贡献流程**：已有成功实机数据的 GPU 档位全部确认可进入桌面；G710、G715（天玑 9200）和 Mali v14 没有成功样本，继续标为 UNKNOWN，不判定跑不通。新增[已确认设备登记](docs/device-reports/confirmed-devices.md)：普通用户只需追加设备型号一行并提交 PR，不要求写代码或跑完整日志；合并后计入 GitHub Contributors。

### 四、能力通用：Android 原生应用进入 GNOME

- **用户自己选应用**：「实验室 → 原生 APK 应用」里先授权 Shizuku，再进入独立选择页搜索、逐项勾选；默认不全选，可清空抽屉，不再一次性把整台手机的应用全塞进去。
- **真正独立窗口**：Shizuku 为每个 App 创建 public virtual display，helper 用 MediaCodec 编码 H.264，guest 用 GTK + GStreamer 在 GNOME / Mutter 中显示标题栏、移动、缩放和关闭；最多同时 4 个窗口。
- **不挑系统自由窗口**：不依赖 `FEATURE_FREEFORM_WINDOW_MANAGEMENT` 或厂商小窗白名单，只依赖 Shizuku；不 root、不解 BL、不改系统分区，国内 ROM 也能走同一条链路。
- **Dock 与多窗口修正**：`.desktop`、图标和 Wayland `app_id` 对齐到真实应用，Dock 不再显示通用齿轮；逐帧顺序推送 SPS/PPS/IDR，修复第二 / 第三个窗口黑屏和花屏。
- **比例与旋转修正**：首次握手等 GTK 给出真实内容区 allocation，默认约 9:20；虚拟屏随窗口尺寸和 DPI 同步缩放，保留画面比例；移除 `ROTATES_WITH_CONTENT`，拉宽窗口不再自动旋转；鼠标 / 滚轮坐标按实际视频矩形归一化。
- **输入链路**：点击、拖拽、滚轮、硬件键盘和文本注入都发往对应 display。
- **完整可用**：Android 原生应用独立窗口链路已经实机验收；相机、麦克风、传感器、定位与电池由独立硬件桥接入。

### 五、明确做不到（内核与平台决定）

- glibc 静态程序 `rc=159`：seccomp 在内核态拦 `rseq` / `set_robust_list`，加载器够不着。
- Chromium 系必须 `--no-sandbox`：本机内核没有 user namespace。

## 12 月 11 日夜间的改动（文件与交互补丁）

> **批注**：本轮只改应用层 UI 与交互。运行时（Husk 0.0.40 / `libld.so`）与系统镜像一行未动 ——
> 可覆盖安装，不需要重新初始化，不涉及 139。`versionCode 202` 不变，桌面家族仍是 Myth-Zeus。

### 一、本轮改动（最新）

#### 1. 文件图标按后缀区分，不再全员一个方块

- 新增 14 组 **Material Symbols**（Google 开源，Apache-2.0）矢量图标，随包内置在 `res/drawable/ic_file_*.xml`。
- 后缀各自成套：`html / css / js·ts / json·yaml·toml·ini / md / sh / db / py / C·C++ / rs / go / java·kt / php / lua / xml / pdf / doc / xls / ppt / ttf / apk / 压缩包 / 图片 / 视频 / 音频 / 字幕 / 二进制 / 未知`，每种配该格式的品牌色。
- `png / jpg / mp4 / apk` 仍然优先显示**真图**（缩略图 / 视频首帧 / 应用自己的图标），取不到才退回类型图标。
- 文件夹**造型与颜色未改**，仍为原实现（顶盖 + 圆角矩形，`AppleSecondary × 0.62`），只把尺寸对齐到与其他行同一槽位。

#### 2. 长按菜单成为唯一操作入口，底部不再换成一排按钮

- 底部条现在只负责**导航**：返回 / 前进 / 新建文件夹 / 刷新 / 上一级。选中文件、等待粘贴这些状态不会再让底部变出一排「复制 N / 移动 N / 删除 / 取消」。
- 「复制 / 移动」在**菜单内进第二页**：标题写明 `复制「文件名」到`，下一行写目标目录，两个按钮 `取消 / 复制`，当场执行。
- 目标目录 = **另一栏当前所在的目录**（双栏同屏，与 MT 的双栏逻辑一致）。
- 理由：原来点「移动」后菜单关掉、底部突然换一排按钮，用户会以为误触或失败。现在提示与结果都在同一张卡片里。

#### 3. 文件可以用系统应用打开

- 新增 `FileProvider`（authority `${applicationId}.files`）与 `res/xml/linuxhub_file_paths.xml`。
- 安卓侧单击文件走系统打开（按 MIME 派发），Linux 侧单击给出属性页。

#### 4. 弹窗玻璃改在呈现场景的 overlay 层渲染（全应用生效）

- 根因：本库的玻璃画的是“场景录下来的底片”，不是实时模糊。**page 层的底片只有背景那张白渐变**，所以放在页面里的弹窗永远是白卡、还把下面的列表整块盖住；**overlay 层的底片是 `background + page` 合成**，才是真“透出下面内容”。
- 因此弹窗不再就地渲染，改为注册到 `ModalHost`，由 `LiquidGlassScene` 的 overlay 最末层统一画出（`GlassDialogHost()`）。
- `Dialog` / `Popup` 那条路彻底废弃：独立窗口采不到底片，出来就是死灰卡。
- 影响面：设置页、关于页、远程桌面页、文件页的弹窗**一起**从白卡变成玻璃。

#### 5. 玻璃参数收敛到单一来源

- 新增 `LinuxHubGlass.kt`：`GlassStyle`（strength 0.62 / rimAlpha 0.70 / elevation 8dp / 圆角 26dp / `surfaceTint = 透明`）+ `GlassPane` + `GlassDialog`。
- 此前各页面各自写一套参数（0.54～0.70 / 0.50～0.82 / 4～8dp，十来个版本），同样材质在不同页面手感不一致。现在任何地方要玻璃都走 `GlassPane`，不再直接调 `LiquidGlassSurface`。

### 二、之前已完成（已含在本版）

- Husk 0.0.40 运行时：三层路径缓存、`execve` 策略注入（主进程与 `--type=` 子进程幂等注入 `--no-sandbox`）、`/sdcard` 上的 `..` 词法折叠、`env -i` 不再被 seccomp 打死。
- 呈现链统一处理首帧可见性、Surface 尺寸变化与窗口消失后的空帧，修复黑屏、残影、桌面停止后残留进程。
- 远程桌面：硬失步看门狗（有客户端 + 正在输入 + 2.5 s 无新帧 → 自动重建呈现）、输入零失败、H.264 硬编 + WebCodecs 播放、编码器随窗口尺寸重配。
- 容器：DNS 跟随手机当前网络（去掉 `rotate` 与硬编码 8.8.8.8）、`/tmp` 补 1777、统一注入 `XDG_RUNTIME_DIR`、`su` 提权位自相矛盾修复、Claude Code 目录 0755 与启动归位。
- 初始化：整包镜像一次解压（约 132～154 s 进桌面），5 项真实进度，覆盖升级、中断回准备页。
- 桌面：GNOME 46 / Mutter 46 / Wayland 直连 SurfaceFlinger；Adreno 走 Zink→Turnip→KGSL，Mali 走 Zink→PanVK→kbase，失败回退 llvmpipe。
- 应用：Electron 系（VSCode / Claude Desktop / Chromium）移出镜像，改由 `.lhapp` 增量分发（APK 3.4 GB → 1.8 GB）。

### 三、无法解决（内核与平台决定）

- **glibc 静态程序 `rc=159`**：seccomp 在内核态拦 `rseq` / `set_robust_list`，loader 够不着；静态程序只能走 musl / Rust。
- **Chromium 系必须 `--no-sandbox`**：本机内核没有 user namespace，`unshare --user` 直接 EINVAL。

## 12 月 06 日夜间的改动（Husk 0.0.40）

本轮同时动了两层：**Husk 运行时（0.0.40）** 和 **应用侧打包口径**。安装包版本号仍是 `versionCode 202 / Myth-Zeus`，未递增。

### 版本口径

| 对象 | 版本 | 说明 |
|---|---|---|
| Husk 运行时 | **0.0.40** | 本次发行，含 loader 与缓存策略 |
| 应用 | `versionCode 202` / `Myth-Zeus` | 未递增；内容整体重打 |
| 应用包仓库 | [linuxhub-apps](https://github.com/xishanp/linuxhub-apps) | Electron 应用改由 `.lhapp` 分发 |

### 系统镜像瘦身（APK 3.4 GB → 1.8 GB）

- 整包镜像从 **2,400,709,559 B（2.24 GB）** 回退到 **1,544,142,248 B（1.54 GB）**，不再包含 VSCode / Claude Desktop / Chromium。
- 删除 `vendor-apps-arm64.tar`（820 MB）——那批应用**在镜像里已经有一份**，等于同一批东西打了两遍。
- **代价**：Electron 应用不再开箱即用。要 VSCode / Claude Desktop / Chromium 必须自己装 `.lhapp`，装之前抽屉里是没有的。

### 初始化流程

- **中断后回准备页，不再直跳用户页。** GPU 芯片线路只在准备页选，而 `startInitialization()` 没有线路会直接拒绝——原来进用户页会让用户填完用户名又被踢回去。
  **代价**：重试时多一次点击，但不会再出现"填完表单被弹回、报没选 GPU 线路"。
- `installVendorApps` 不再硬性要求镜像里带 Electron 应用，改为只核对基础系统标记。
  **代价**：镜像真的不完整时，错误会推迟到应用启动阶段才暴露，而不是初始化就早失败。

### Chromium / Electron 支持（本轮主要工作量）

四个 loader 侧修复 + 一条 scoped exec policy：

| 提交 | 修什么 |
|---|---|
| `7742601e` | loader syscall errno 折返错误 → Chromium 系 SIGTRAP |
| `c80b3894` | `access()` 里父目录检查二次反查了可能被并发复用的 fd → 多线程场景误判 |
| `d4e268fe` | Electron 的 Wayland / MAC 地址读取路径 |
| `d7171f54` | scoped exec policy：只对 Chromium/Electron 特征注入 `--no-sandbox` / `--ozone-platform=wayland` / `--password-store=basic` 等 |

真机验收（`scripts/validate-electron-runtime.sh`）：

```
ELECTRON_RUNTIME_PASS  chromium=5/5  vscode=edit+terminal  claude=login-page
```

**代价（必须写进发行说明）：**

- 仍是**软件 GPU 路径**，`--disable-gpu` 还在 → **网页视频、3D / WebGL、DRM 内容都不正常**
- 跑在 `--no-sandbox` 下 → 安全性靠容器边界，不靠 Chromium 沙箱
- 只验了 VSCode / Claude Desktop / Chromium 三个，不等于"所有 Chromium 系都能跑"

### 性能：路径层缓存

三层缓存（`cwd` / `fd → 路径` / 父目录 fd）+ 分阶段启用：首次启动桌面关闭，成功起来后写 `cache-warm.marker`，之后每次 `NR_PERF_CACHE=7`。

| 设备 | 无缓存 | 有缓存 | 提升 |
|---|---:|---:|---:|
| RMX3357（天玑 / Android 13） | 19.13 µs | 3.77 µs | 5.1× |
| PLE110（SM8735 / Android 16） | 22.73 µs | 15.67 µs | **1.45×** |

**代价与边界：**

- 倍数是**设备限定**的。Android 16 那台的单次 syscall 地板约 15.7 µs，是 RMX3357 的 4 倍，缓存的收益被吃掉大半。对外只能说"某机型上 5.1 倍"，不能说"Husk 快 5 倍"。
- 与 PRoot 的对比数据仍是 **11-24 的旧基准**（Husk 650 ms vs PRoot 3,734 ms，5.7×），**PRoot 没在新条件下重测**，不能把新数据直接代入。
- 首轮桌面走非缓存路径，是保守兜底。
- 细节与复现命令见 [路径层性能记录](docs/performance/path-shim.md)。

### 输入与键盘

- 软键盘组合键打通：去掉"按输入法写分支"的错误假设。**微信输入法走 `InputConnection.sendKeyEvent()`、Gboard 走 `commitText()`**，只处理后者会造成"换个输入法就失灵"。
- 外接键盘 / 输入法输入对齐远程桌面语义；无障碍组件包名修正。
- 键盘拦截自愈 + 准备页一键开启，覆盖安装与全新初始化都不再丢。
- **代价**：依赖无障碍服务授权；系统可能回收，需要重新授权。

### 桌面交互

- 双指捏合呼出功能键条，两行直角半透明板，跟随 IME 上移。
- **代价**：入口只有手势 + 键盘联动；键条是一个覆盖层，不参与窗口管理。

### 诊断通道

- 新增 `DiagnosticsProvider`（`content://com.linuxhub.myth.diagnostics`，`android.permission.DUMP` 保护），可在不点界面的前提下读状态、跑 guest 命令。
- **代价**：只能由持有 DUMP 权限的调用方（`adb shell`、root）使用；普通应用进不来。

### 已知限制

- **Chromium 系视频 / 3D / DRM 不可用。** 真机核实 `/dev/video*`、`/dev/media*` 均为 0 个，`vainfo` 只打印版本无任何解码器——Android 的硬解藏在 `MediaCodec / Codec2 HAL` 后面，不向 Linux 用户态暴露 V4L2 节点。同路线（proot / Andronix / Termux:X11）的方案同样做不到 4K 硬解。
- GPU 渲染能力本身是够的：`gegl` 实测 **OpenGL 4.6 Core（zink Vulkan 1.4 / Turnip / Adreno 825）**，瓶颈不在 GL 版本。
- 进入远程桌面后不能直接切回本地桌面（沿用 2.0.0 的设计取舍）。
- 键盘输入的持久化仍依赖系统无障碍服务状态。

### 欠账（未验证项）

- [ ] 新 loader / 旧 loader / PRoot 在**同一台设备、同一 rootfs、同一脚本**下重跑 `stat` / `open+close` / `find /usr`，产出正式的新比例。
- [ ] Android 16 上 ~15.7 µs 地板的成因（推断是 seccomp / SIGSYS 成本，未验证）。
- [ ] Chromium 视频与 3D 是否能在打开 GL 合成后改善（GL 4.6 已具备，未验）。

## 12 月 01 日的改动（2.0.0 · Myth-Zeus）

### 安装方式（2026-12-02 改）

- 首次初始化改成**整包镜像**：Ubuntu 24.04 + GNOME 46 + 37 个桌面应用 + Turnip/PanVK 两套 GPU 驱动打成一个整包镜像（2026-12-06 起为 2.4 GB，并含 VSCode / Claude Desktop / Chromium）（`offline/rootfs-gnome-arm64.bin`，内部 gzip），解压一次即完成系统层，装机阶段不再执行任何 dpkg。
- 删除旧路径：729 个 deb 逐包 `dpkg -i --unpack` + 逐轮 configure（任一包失败砍断整轮，真机实测卡在 729/729 二十分钟），连同 `OfflineInstallScript`、bootstrap 安装器、`gnome/vendor/bootstrap` 三个归档一起移除。
- 镜像里两套驱动同时存在，线路仍由 `DeviceGpuProbe` / `HuskRuntime.writeGpuEnv()` 按设备身份与 `/dev/kgsl-3d0`、`/dev/mali0` 在开机时选择：高通走 Turnip，天玑走 PanVK，互不影响。
- `TarGzExtractor` 支持 PAX / GNU 长文件名（整机镜像里必然有超过 ustar 256 字节的路径），并流式拷贝大文件。
- 初始化界面按真实耗时收敛：清单从 16 项（多数是已消失的 dpkg 步骤，一秒过）改成 5 项——系统镜像解包 / 桌面环境与桌面应用 / 登录账户 / 管理员权限 / GPU 线路；解包那一项实时显示「已解包 N% · 已用 M 秒」，进度条 12→78 跟着解包走，不再出现假的「729 个包」进度。
- 真机 RMX3357（天玑 1200 / Mali-G77）两次全新初始化：**132 s** 与 **154 s**，均 `INITIALIZATION COMPLETE` 并进入桌面，HuskWD `present hb` 帧数递增、`stall=0 drop=0`。


### 修复（2026-12-03 晚）

- **Claude Code 装好了但普通用户进不去**：`/opt/claude-code` 被 `mkdirs()` 建成 `0700`（Android 的 umask 是 077），容器里就是 `root:root 0700`，桌面用户连目录都进不了。现在目录归 0755、可执行 0755、随附文档 0644，旧容器每次启动也会自动归位一次（不用重新初始化）。
  说明口径：**不是「程序放错目录」**——Bun 打包的独立 ELF 放 `/opt/claude-code` 是合法的，问题只在部署后的权限位（以及启动时 `/tmp/claude-*` 的 EEXIST→ENOENT，目前未定位）。
- **`/tmp` 补成 1777**：rootfs 镜像的 tar 列表里**没有 `./tmp`**（2026-12-03 核实），它一直是运行时被谁顺手建出来的——
  谁先建、用什么 umask 建，就决定了后来的模式与归属，这是「一会儿能用一会儿不能用」这类现象的来源。
  现在初始化与每次进桌面都会把 `/tmp` 补成 1777（只补目录本身，不动已有内容）。
- **所有会话统一注入 `XDG_RUNTIME_DIR=/tmp/runtime-<user>`**（POSIX 约定：0700、属于当前用户），
  终端入口在 guest 内 `mkdir` + `chown` + `chmod 700` 后 `exec bash -l`。缺了它，程序会退回共享 `/tmp`，
  然后卡在「那个名字到底是谁的」上。
- **`/tmp/claude-<uid>` 的 EEXIST→ENOENT：还没修，不要当成权限问题。** 现场实测该目录是 `qwer:qwer 0700`（就是调用者自己的目录，完全正常），删了重建仍然复现；换 `TMPDIR` 变成 ENOENT；而 `claude --version` 正常 —— 所以 exec / loader / glibc 都是好的，问题在「建目录 → 立刻 stat」这两步的语义上。定位命令见 husk 仓库 `runtime-probe server-parity dir-errno`。

### DNS（2026-12-03 晚）

- **容器 DNS 改成跟随手机当前网络**：以前硬编码 `223.5.5.5 / 119.29.29.29 / 8.8.8.8` 再加 `rotate`——国内 UDP/53 到 8.8.8.8 基本不通，rotate 又让 glibc 轮流从三个里挑开头，于是每三次解析就有一次先去撞墙、白等 timeout 秒，现场表现是「下一会儿停一会儿」。现在优先取系统 DNS（只取 IPv4，guest 没有 IPv6 地址），兜底才用 `223.5.5.5 / 119.29.29.29`，`options timeout:3 attempts:2`，并去掉 `rotate`。
- 用户自己改过 `etc/resolv.conf` 的话不再被覆盖（marker 判断，与 mimeapps 同一套口径）。
### 已知限制（发行说明要带上）

- **进入远程桌面后，不能直接再回本地桌面**：远程会话会接管显示后端，切回本地画面会黑屏，需要结束 App 再打开。
  这是当前设计取舍，不是待修缺陷；产品决定暂不做无缝切换。发布页与首次说明里要写明这一条。

### 相机与音频（2026-12-03）

- **相机预览不再错切**：宿主 `v4l2-shim` 以前按相机真实尺寸表枚举（最高 1080p），而 App 侧预览封顶 1280×720，`STREAMON` 拿回小尺寸后仍按大尺寸交付 → 画面横排三份几乎相同的镜像、下半整片绿。现在上限写进协商（超限尺寸不再枚举），`DQBUF`/`read()` 对几何不一致的帧走 `nv12_letterbox()` 居中 1:1 + 黑边，绝不把短帧塞进宽行。
- **音频**：播放管道 FIFO 容量从默认 64 KiB（371 ms）申请到 512 KiB，guest 的写入突发不再被管道卡住；同时把 underrun 计数与最长读间隔写到容器内 `/tmp/doro-audio-bridge.log`（每 5 秒一行），「每隔几秒声音顿一下」可以直接读数定位。

### AI 工具

- 内置 **Claude Code CLI 2.1.332**（npm `stable` 标签那一版，`@anthropic-ai/claude-code-linux-arm64` 的 aarch64 原生二进制）。初始化时解到 `/opt/claude-code/claude` 并链到 `/usr/local/bin/claude`，幂等、失败只记日志不阻断初始化；不经过 `apt` → `node-babel7` → `update-alternatives` 这条会崩的链，也不需要 Node。
  它只是「装得上、一定能启动」：跑起来仍要网络和凭据（或自备 `base_url`），内置不解网络问题。体积代价：APK +175 MB（压缩包），容器内 +368 MB。
  出处与校验见 `app/src/main/assets/offline/claude/PROVENANCE.md`。

### Runtime and display

- Husk native glibc userland replaces the PRoot desktop path; the Linux userland runs as the Android application process on the Android kernel.
- GNOME 46 / Mutter 46 now runs on Wayland through HuskWD and presents directly to Android SurfaceFlinger.
- Qualcomm Adreno uses `Zink → Turnip → KGSL`; MediaTek Mali uses `Zink → PanVK → kbase`.
- Xwayland remains available for compatibility applications only; the desktop path is native Wayland.
- Wayland input, pointer capture, window move/resize, clipboard and first-frame visibility fixes.
- Husk loader reads the guest `ld.so.cache`, provides `realpath` and `dladdr`/`dladdr1`, and keeps synthetic `/proc/version` metadata consistent with reads.

### Desktop and interaction

- Full GNOME desktop, Dock, application grid, desktop icons, workspaces and window management.
- Touch, touchpad, external mouse, hardware keyboard and on-screen keyboard. Direct-touch remains in code but is not exposed in the UI.
- 二级页面的系统返回键统一回主页：文件传输、修复、USB / 局域网远程桌面之前没人接管返回键，按一下会直接结束应用落到安卓桌面；传输浏览页里按「当前这一步」逐级退（对话框 → 选中 → 上一层目录 → 列表）。
- 声音不再拖累画面：音频搬运从 0.25 s 整块改成约 23 ms 一片，工作线程提到音频级优先级，AudioTrack 缓冲 0.5 s → 0.25 s；PulseAudio 的写阻塞不再忽快忽慢，播放器的音频时钟稳定，「一开声音视频就一阵一阵」消失。
- 触摸板成为桌面默认输入语义（`touchMode` 默认 `1`）：相对指针，滑动手感与笔记本一致；想用「点哪指哪」的人在设置里切回模拟触摸，已改过的偏好不受影响。
- Multi-tab terminal, tap-anywhere keyboard activation, and a stable tab strip.
- Dual-pane Android ↔ Linux file transfer with multi-select, copy, move, back, forward, new folder and refresh.
- Bidirectional clipboard and desktop drag-and-drop.
- Native return gestures, animated transitions and corrected safe-area handling.

### Hardware and media

- Camera, microphone, audio output, sensors, location, video decode and video encode bridges under the application UID.
- PipeWire / WirePlumber media session and AAudio input/output paths.
- Camera and location permissions are requested during initialization.
- MediaCodec video endpoints available to desktop applications and remote desktop.

### Network, packages and recovery

- Android network bridge, shared storage, XDG user directories and CA trust store.
- APT, `.deb` installer, application-menu refresh and MIME associations.
- Offline payload is a single 2.4 GB gzip image (~6.8 GB unpacked) holding the system layer, GNOME 46, 37 desktop applications, VSCode, Claude Desktop, Chromium and both GPU driver stacks.
- APK upgrades preserve rootfs, home directory and configuration and reconcile new vendor assets.
- Initialization task visibility, failure reasons, watchdog handling and content-fingerprint self-repair.
- Root access for guest administration through the supported `su` path.


### 桌面功能键条（2026-12-05）

- 双指捏合呼出/收起一块**直角半透明板**，两行功能键常驻，跟随软键盘上移（`imePadding`）。
- 键位：上 `Esc Tab Shift Home ↑ End PgUp ⌨`，下 `Alt Ctrl Del ← ↓ → PgDn ✕`；↑ 与 ↓ 严格同列（每格固定 46×28dp）。
- 四向箭头是**代码画的矢量折线**（同一路径旋转 0/90/180/270），不用字体符号 —— 之前用 `^ v < >` 会出现"一大一小"。
- ⌨ 带常驻淡紫底（`#7C4DFF` 18%）；✕ 是纯紫字符无底；其余键无底只有文字；底色 `#F2EDF6` 42% 半透明。
- 已知限制：**不是真液态玻璃**。库的玻璃画的是 backdrop 采样结果（不透明图），桌面是 `SurfaceView`，录不进 Compose 的 backdrop —— page 槽采到浅底⇒白板，overlay 槽采到黑底⇒黑板，两条都实测否掉。要真折射只能换 TextureView（掉延迟）或系统级 blur-behind（全屏窗口被拒）。

### Android application

- Release package `com.linuxhub.myth`, versionCode `202`, versionName `Myth-Zeus`.
- Production release signing.
- Separate session bus for the production package and the legacy test package.
- New home screen, file transfer, remote desktop, about and settings flows.
- USB / LAN remote desktop remains optional and uses hardware H.264 plus browser WebCodecs.

## 11 月 22 日的改动（2.0.0 · Myth-Prometheus）

### Desktop

- Ubuntu 24.04.4 ARM64 with official GNOME Shell 46 and Mutter 46 X11.
- Lorie X11 and a PRoot container run the desktop locally on Android without a virtual machine.
- Chinese environment, Yaru theme, Ubuntu Dock, desktop icons, and window management.
- Nautilus, GNOME Settings, Terminal, Text Editor, screenshot tools, LibreOffice, Chrome, Thunderbird, Evince, Remmina, Transmission, Rhythmbox, Totem, Shotwell, Disks, System Monitor, and Archive Manager.
- Offline GNOME payload with 729 official Ubuntu DEBs covering desktop components and dependencies.
- Dedicated LinuxHub GNOME session mode, private D-Bus, first-frame diagnostics, stop, restart, and failure-log collection.

### Compatibility hooks and bridges

- PRoot `ptrace` / `seccomp` interception, path rewriting, `fake_id0`, UID / GID mapping, and ashmem-to-memfd conversion.
- Recovery for Android seccomp-denied syscalls and PRoot memfd read / write mode handling.
- Rootfs symlink, hardlink, SUID / SGID, and merged `/usr` repair.
- `LD_PRELOAD` getifaddrs hook with a Rust Android helper, private Unix socket, and length-prefixed `TIF1` protocol.
- IPv6 `sockaddr_in6` truncation, short-read, disconnect, and data-coalescing fixes.
- Automatic libc fallback when the network bridge is unavailable.
- Client refresh from the APK on every terminal and desktop start.
- GNOME `G_RESOURCE_OVERLAYS`, session compatibility resources, and DING clipboard / file drag-and-drop fixes.
- Unified `doro-gpu-run` application launcher with `doro-chrome` Chrome wrapper.
- Xserver Present, VBlank, Damage, buffer submission, GPU-copy completion, buffer recycling, and stale-frame patches.
- Direct X11-to-MediaCodec Surface presentation and one-frame-per-second idle keepalive.
- PulseAudio `module-pipe-sink` to FIFO to Android `AudioTrack` audio bridge.
- Android battery status in the GNOME top bar.

### Downloads, networking, and installation

- Chrome as the default handler for `http`, `https`, and HTML files.
- Normal and incognito Chrome Desktop Actions.
- Standard XDG Downloads, Documents, Pictures, Music, and Videos directories with Chinese GTK names.
- `/storage/emulated/0`, `/sdcard`, and `/sdcard/Download` bindings.
- Bidirectional file exchange between Android and Ubuntu.
- Offline OpenSSL and CA certificates with automatic trust-store generation.
- `/etc/hosts`, hostname, and localhost resolution fixes.
- Ubuntu 24.04 `noble` APT source pinning.
- LinuxHub `.deb` installer association, ARM64 and package validation, and APT installation.
- APT `Post-Invoke` launcher refresh and automatic GPU / MIME metadata for third-party applications.
- Content-addressed vendor application migration during APK overwrite upgrades.
- Two-stage `doro-fetch` terminal card for narrow screens with a plain-text fallback.

### GPU and browser

- Qualcomm Adreno Mesa Zink / Turnip application rendering.
- MediaTek Mali VirGL / virpipe application rendering.
- GNOME Shell / Mutter on llvmpipe for compositor stability.
- Automatic llvmpipe fallback when a vendor GPU path fails.
- Mesa 27 Qualcomm AArch64 CPU feature detection, SVE `SIGILL`, and first-frame timeout fixes.
- `GSK_RENDERER=cairo` on affected Qualcomm GTK4 applications to fix corrupted tabs and damaged regions.
- Chrome GPU acceleration for Canvas, Compositing, Rasterization, Video Decode, WebGL, and WebGPU.
- Hardware video encoding deferred to the next release.

### Remote desktop

- Browser-based USB and LAN remote desktop without a client installation.
- HTTPS, self-signed certificate, and six-digit pairing code.
- macOS and Windows one-command connection helpers.
- X11 directly into a MediaCodec Surface with Android hardware H.264 encoding.
- Browser WebCodecs decoding.
- Keyboard, mouse, touch, wheel, and dynamic frame-size support.
- Latency- and queue-aware bitrate control.
- Stale-frame dropping, keyframe requests, and `drop-input-frames` for congested input queues.

### Initialization and upgrades

- Guided permissions, GPU route, username, and password setup.
- Per-task completion, failure, timeout, and diagnostic messages.
- Total timeout and no-output process watchdog.
- Recoverable state after cancellation or failure.
- APK overwrite upgrades preserve rootfs, user directories, and configuration.
- Automatic GNOME, Mesa, and vendor application reconciliation.
- Runtime resource refresh by APK content version without requiring a new initialization.
- Removal of obsolete components from older releases.
- At least 5 GB free-space recommendation for first initialization.

### Android control center and interface

- LinuxHub dashboard with Ubuntu version, user, device, architecture, and GPU route.
- Live memory, storage, network, and desktop status.
- Desktop resolution, uptime, and remote connection count.
- Direct access to Terminal, Desktop, USB Remote, LAN Remote, and About.
- Liquid-glass cards, local glass toolbars, and a transparent LinuxHub mark.
- Foreground desktop notification with an immediate force-stop action.
- Picture-in-picture, fullscreen, orientation, and display-cutout support.
- Keep-awake control and Android user-activity refresh every 120 seconds.

### X11 input and display settings

- Native, scaled, exact, and custom desktop resolutions.
- Nearest-neighbor and bilinear filtering.
- Compressed display while the keyboard is open.
- Touchpad, simulated-touch, and direct-touch modes.
- Pointer speed, pointer capture, and capture-direction transforms.
- Stylus-as-mouse support.
- Hardware keyboard, scancode, DeX Meta key, and character input.
- Clipboard synchronization.
- Configurable swipe-up, swipe-down, and Back actions.

### Stability fixes

- Qualcomm vendor GID names filled in `/etc/group`.
- `groups: cannot find name` error after `su` fixed.
- Oplus three-second Surface buffer warning fixed with Lorie idle keepalive.
- GNOME first-frame timeout and invisible-window failure fixed.
- X11 process cleanup after desktop stop fixed.
- Initialization watchdog latest-activity timestamp fixed.
- Chrome and LibreOffice launch environment and shared-library conflicts fixed.
- Rust `linuxhub-sessiond` now owns startup planning, environment checks, helper orchestration, and session restart.
- Rust `getifaddrs-bridge` replaces the legacy C bridge.
- Release builds force the current Xlorie native library to avoid packaging an old copy.

### Release

- Display name: `LinuxHub`
- GNOME desktop family: `Myth`
- Version: `Myth-Prometheus`
- applicationId: `com.linuxhub.myth`
- versionCode: `201`
- Architecture: ARM64 only
- Signing: APK Signature Scheme v3
- APK size: approximately 990 MB
- Distribution: GitHub Releases

### Boundaries

- Browser hardware video encoding is deferred to the next release.
- Production Chrome Wayland integration is deferred to the next release.
- AAC / MP4 packaging is deferred to the next release.
- The Canvas 2D left-edge artifact under Wayland / Zink remains unresolved.

### Chromium / Electron compatibility（2026-12-06，进行中）

- 修复 Husk fake-root `access()` 的 fd 编号复用竞态：父目录 X 权限检查不再反查可能被并发复用的最终 fd，而是按规范化 guest 路径逐级检查。Chromium 启动阶段 `VariationsService::EnsureLocaleEquals()` 的 SIGTRAP 已消失。
- 新 loader `553be72a…` 已打进 Release APK（资产 revision `husk-runtime-chromium-access-race-20261206`），覆盖安装后由 `HuskRuntime` 的 SHA-256 校验确认落盘。
- PLE110 真机、默认 exec-policy、不手写 `--no-sandbox`：Chromium 150 headless 连续 5/5 `RC=0` 且 DOM 输出成功；真实 Wayland 窗口的页面 JS、中文标题和正文均通过。
- 新 APK / 新 loader 上重新回归 VSCode 1.149.0：默认 exec-policy 自动注入 Wayland/no-sandbox，编辑器插入并保存成功，集成终端真实启动 `dash` 并写出标记；VSCode 主日志无 SIGSEGV/SIGTRAP/code 11。
- 新 APK / 新 loader 上重新回归 Claude Desktop 18.35363.2：真实 Wayland 窗口进入 `Claude for Linux` / `Get started`，日志加载 `https://claude.ai`；调试端口被应用自身安全策略拒绝，不是兼容层故障。
- 离线 vendor 构建加入 VSCode、Claude Desktop、Chromium 及 Debian 兼容库；依赖解析为 362 个包、37 个应用任务，生成 859,781,671 字节的 `vendor-apps-arm64.tar`（SHA-256 `dc62eb26…`）。
- 已重建整包系统镜像：`rootfs-gnome-arm64.bin` 现在直接包含 VSCode 1.149.0、Claude Desktop 18.35363.2、Chromium 150.0.7871.100，并带 `.doro-electron-apps-v1` 标记。镜像 2,400,709,559 字节，解压 6,778,982,400 字节，SHA-256 `0e58f83d…`；初始化只解压镜像，不现场安装这三套应用。
- 当前仍未完成的是全新初始化真机回归；真实网络网页、登录态、多标签、输入法、剪贴板、文件选择器、GPU 路径也仍需逐项验证。
- 现场证据：`docs/design/evidence/396-chromium-installed-apk-20261206/README.md`。
