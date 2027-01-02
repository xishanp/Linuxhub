# LinuxHub 跨会话记忆清单

> 给下一个会话（和我自己）看的：当前状态、发版铁律、待办清单、踩过的坑。
> 每次动发版或桌面栈之前，先读这一页。

## 一、当前状态（Myth-Athena 213）

- 已构建、已装机并发布（RMX3357 / Android 13，`UKHMMB8PYTGECMNV`，`adb install -r` 成功，`dumpsys package` 确认 versionCode 213 / Myth-Athena）：versionName **Myth-Athena**，versionCode **213**，tag `myth-athena`（Husk 0.0.69 已发）。APK 已覆盖 `~/Desktop/LinuxHub-Myth-Athena.apk`：1,935,428,204 B，SHA-256 `286f5e94…61b2`；最终镜像 1,563,427,523 B，SHA-256 `e5e42215…b953`。
- 包名 `com.linuxhub.myth`，显示名 `LinuxHub`；运行时 **Husk 0.0.69**，呈现 **HuskWD 1.0.0**
- 当前架构：Husk 原生 glibc 用户态 + GNOME/Mutter Wayland → HuskWD → SurfaceFlinger；不是 PRoot、虚拟机或第二套内核
- 当前 APK 与 SHA-256 以 [README.md](README.md) 和构建产物为准；已发布 GitHub Releases `myth-athena`（含液态玻璃 SSH 开关修复后的重建 APK）
- 历史版本 Myth-Prometheus（201）的签名、安装包和回滚记录属于旧发布线，不能当作当前版本
- 源码分支：`main`、`codex/linuxhub-2.0`

## 二、发版铁律（吃过大亏）

1. 必须：
   ```sh
   sh ./gradlew :app:assembleRelease -x lintVitalRelease --no-daemon
   ```
2. 签名前后按当前发布脚本核对包名 `com.linuxhub.myth`、`versionCode 213` / `Myth-Athena`、Husk `0.0.69`、HuskWD `1.0.0` 与 loader / libc 哈希；`tools/ci/check-doc-consistency.sh` 必须通过。
   每次 Release 还必须多挂 `update.json`（`versionCode`/`versionName`/`apk`/`notes`），否则 app 自动检查更新查不到、不弹窗。
3. 当前版本 tag 为 `myth-athena`；换版本名才新开 tag，只有同一版本名内的补丁才替换该 tag 资产。
4. 上传后用 `gh api repos/xishanp/Linuxhub/releases/tags/myth-athena` 核对 asset 的 `digest=`。
5. 旧包不要删；历史 Myth-Prometheus（201）的 X11 构建步骤不再适用于当前 Husk 主线。

## 三、待办清单（都能做，按优先级；用户说晚点弄）

- [ ] **1. kgsl 环境变量 A/B（最优先，1 小时）**
  `GALLIUM_DRIVER=freedreno` + `MESA_LOADER_DRIVER_OVERRIDE=kgsl` + `TURNIP_KMD=kgsl` + `FD_FORCE_KGSL=1`
  对比现在的 `GALLIUM_DRIVER=zink`。看三样：`chrome://gpu` 的 Vulkan / Video Encode、拖动帧率、CPU 占用。
  参考实现：`lfdevs/anland-termux` 的 `scripts/startgnome-anland.sh` → `enable_kgsl()`，按 `/dev/kgsl-3d0` 自动选路。
- [ ] **2. dma-buf 直通 Surface**（大工程，方向确定）
  让 Xlorie 渲染到我们分配的 dma-buf，再用 `ANativeWindow_queueBuffer` + render-done fence 直接交给 SurfaceFlinger；
  参考 `libdisplay_consumer/display_consumer.c`（`buf_info{stride,width,height,format,modifier,offset}`、8 个 buffer、5 秒超时降级 shm）。
  收益：拿到 native pixmap → VAAPI 硬件编码才有可能（也是 Chrome 里 Video Encode 软件化的根因）。
- [ ] **3. 输入模型**：相对位移 `pointer_motion{x,y,dx,dy}` + 独立 `pointer_axis{axis,value,discrete}` + pointer capture，
  配 4 个手感参数（scroll_speed / scroll_reverse / touchpad_scroll_threshold / gesture_scale）。对上“拖动卡顿”。
- [ ] **4. 刷新率回灌 pacing**：把 Android 当前刷新率回传给合成循环（对方协议里 `INPUT_TYPE_DISPLAY_REFRESH`）。
- [ ] **5. 音频独立通道**：音频走独立 socketpair，避免 PCM 把输入/剪贴板队头阻塞；AAudio 开流后读回设备真实 rate/channels 再回报生产端。
- [ ] **6. 剪贴板/文本输入/相机/麦克风**统一走事件通道，剪贴板用“最后发送内容”去重防回声。
- [ ] **7. 离线镜像 apt pin**：把 mutter / xwayland / mesa 用 `/etc/apt/preferences.d/` 钉住，防止系统升级把补丁冲掉。
- [ ] **8. `gnome-shell-ubuntu-extensions`** 进桌面镜像 → GNOME 托盘 + 桌面图标。风险极低。
- [ ] **9. HUD 浮层控件**（D-pad / 虚拟触控板 / 滚动条 / 按键组合 / 吸附几何）参考对方 `hud/` 目录。
- [ ] **10. 视频编码**：VAAPI 编码要 native GMB，X11 下拿不到 → 依赖第 2 项；或走 Termux:VA 式方案。
- [ ] **11. Wayland 双轨决策**：高通走 Wayland（Anland 式 dma-buf），天玑保留 X11。
  对方明确：天玑/Tensor/Exynos 只有 LLVMpipe，整体切换会让天玑倒退。切换前必须高通真机实测。
- [ ] **12. 平板 4K 本地桌面性能**：`displayResolutionMode` 默认 `native`，可见 Surface 绑上后 X11 根窗口会被拉到面板原生尺寸。
  要不要给本地桌面也加预算 clamp（牺牲清晰度换流畅）——未决定。

- [x] **13. 双 UI 风格：液态玻璃 + Material Design 3（局内切换，已并入 212 发布）**
  需求：保留液态玻璃为默认，新增一套真正的 Material Design 3 风格；在「设置 → 外观」里选择「界面风格：液态玻璃 / Material Design 3」，切换后即时生效，不重启 Activity、不退出桌面/丢页面状态；软键盘、鼠标、触控板、终端和桌面路径都不受影响。
  参考：KernelSU（`tiann/KernelSU`）用 `UiMode { Miuix, Material }` + `LocalUiMode`（`staticCompositionLocalOf`），`ui_mode` 存 `SharedPreferences`，`MainActivity` 下发并由 `KernelSUTheme` 选 `MaterialExpressiveTheme` 或 `MiuixTheme`；每页共享 `*Screen.kt` 的 ViewModel/状态/actions，再 `when (LocalUiMode.current)` 调 `*Material.kt` / `*Miuix.kt` 两套渲染。切风格只是状态变化触发 Compose 重组，不重建页面。
  我们的做法：不要只换 `MaterialTheme` 配色冒充 MD3。新增 `AppUiStyle { LiquidGlass, Material3 }` + `LocalUiStyle` + 持久化；根主题分叉，玻璃模式保留 `AppleLiquidGlassScene` / `GlassPane` / `LiquidBottomTabs` / 按压光与拉伸动效，M3 模式走 `Scaffold` / `NavigationBar` / `TopAppBar` / `Card` / `AlertDialog` / `Switch` / `Slider` + Material ripple/tonal surface，且不录 backdrop、不跑玻璃动效；业务状态/路由共享，先抽公共语义组件（AppCard / AppButton / AppDialog / AppBottomBar / AppHeader）或按主要页面拆玻璃/M3 两套渲染器。
  现状：约 14 个 UI 文件、约 200 处玻璃调用；`MyApplicationTheme` 目前只把配色映射进 MaterialTheme，页面大量用 `AppleInk` / 固定字号与自定义玻璃组件，所以不能靠单开关完成。建议先做主题框架 + 公共组件 + 主页/设置/关于三页，跑通后再铺文件传输、连接页和终端控件。

- [ ] **14. 无 root 兼容性提升（先记录方案，未动手；要求任何内核都通吃）**
  目标：无 root 下把应用兼容性做到极限；不动已稳定的软键盘/鼠标/触控板/GPU 上屏/输入法路径。
  已更正的事实：星火“一直加载不出来”不是白屏（且只在部分机型，疑似网络，不是 Qt WebEngine 沙箱）；“新版不适配需旧版、旧版也打不开”= 新旧都不行（环境/依赖问题）；静态 ELF 用**仅限静态进程子树**的 ptrace 翻译，动态程序零影响。
  本轮划掉：x86/架构（box64/Wine）、deepin 源混用、蓝牙、音频（“音屏”）；Flatpak/Snap/bwrap 无 userns 无解。
  A 系统集成（通用低风险）：① `pkexec` → `husk-su`（现在只有 sudo 换了；星火 `pkexec ssinstall`、gdebi 都走它）；② `systemctl` 兼容壳（daemon-reload/enable/start 等返回成功或映射 husk-init，另加 `loginctl`/`systemd-detect-virt` 空壳）——.deb postinst 调 systemctl 失败是“装不上”的直接原因；③ polkit 授权链（`polkitd`+`pkexec` 实测，`pkcheck` 已过）；④ postinst 工具核对（desktop-file-utils / shared-mime-info / hicolor-icon-theme / libglib2.0-bin 镜像已有）。
  B 沙箱/包格式/网络：见下方第 15 条（已扩成 B1–B9，2027-01-02 开工）。
  C 硬件桥：⑧ 视频硬解 VA-API（照 Termux:VA：MediaCodec→Mesa VA driver；现仅 720p Constrained Baseline）——若“音屏”含视频则去掉；⑨ 摄像头 V4L2 完整度（DMABUF/controls/跨进程假 fd）；⑩ USB Host API 桥（Android USB fd 交给用户态，无 root 可做）；~~⑪ 虚拟 evdev（`/dev/input/event*`）~~ —— 2027-01-02 用户确认这台设备不打游戏 → 砍掉，C 只剩 ⑧⑨⑩。
  D 静态 ELF：⑫ 仅静态 ELF 进程子树走 ptrace 路径翻译（`PTRACE_TRACEME` 可用；4.19 无 seccomp-notify）；Go / musl / Rust-static 可行，静态 glibc 无解（`rseq`/`set_robust_list` 被 seccomp 杀）。
  **顺序（2027-01-02 用户指定）：D12 放最后做，先不做；C10 USB Host 桥也暂停不做。**
  内核通吃审查（做之前逐项过）：不依赖某一内核或厂商 seccomp——不用 seccomp user-notif（4.19 EINVAL）；不用 `PTRACE_GET_SYSCALL_INFO`（<5.3 无，改 `PTRACE_GETREGSET`）；不调会被 app seccomp SIGSYS 的 syscall（mount/unshare/openat2/clone3/io_uring）；不写死页大小（16K/64K）；能力探测必须在 app 域做（shell 域结果不算）；ptrace 只 trace 自己 fork 的子进程、不用 attach；`process_vm_readv` 不可用时退回 `PTRACE_PEEKDATA/POKEDATA`。
  现状：仅记录，未改代码、未提交。
  D12 答疑（2027-01-02）：「单独把静态 ELF 拦截了翻译」就是本方案本身（只对无 PT_INTERP 的静态 ELF 子树 ptrace，动态程序零 ptrace）；前面第 1–8 条讲的是「用哪个内核机制拦截」——seccomp-notify 4.19 EINVAL 不能当主路径，ptrace 才全内核通吃；静态 glibc 无解是因为启动 syscall 被 seccomp 杀，不是路径没翻译到。
  Chrome 硬加速答疑（2027-01-02）：不是拦截问题。现状默认注入 `--disable-gpu`（B6 开关可放行，默认关、未真机 A/B）；12-05 旧实测 ANGLE 三后端死因=GLES 缺 GLX、Vulkan 缺 VK_KHR_surface/wayland_surface、另有 H70 SIGTRAP。下一步先取证（开 B6 看 chrome://gpu + 日志）再定补 GLX/EGL 还是补 Vulkan WSI；proot 那边为何行 UNKNOWN（需看对方 chrome://gpu 与启动参数）。

- [x] **15. B 组：网络 / 浏览器 / 包格式（B1–B9，2027-01-02 收尾）**
  用户报障：微信读书打开“加载存在错误”、更新提示“无连接”；ChatGPT 浏览器登录最后一步 `token exchange failed`；切后台就没网络（下载必须前台完成，Agent 跑不了）。
  本机实测（RMX3357，2027-01-02）：HOME 切后台 12s，容器内 curl 每 2s 全 200，curProcState=4（FGS），netpolicy blocked=NONE → 不是所有机器都必现，先取证再改。
  - [x] **B1 网络诊断与一键导出日志**：Android LinkProperties / NetworkCapabilities / DNS / MTU / 代理 / Data Saver / 电池白名单 / FGS / procState；guest `resolv.conf`、`hosts`、`ip addr/route`（v4+v6）、`/proc/net/if_inet6`、`/proc/net/ipv6_route`、代理 env（脱敏）、MIME/默认浏览器，DNS→TCP→TLS→HTTP 分层探测；导出 `/sdcard/Download/LinuxHub-网络诊断-<时间>.txt`。真机导出成功。
  - [x] **B2 切后台断网 / Agent 跑不了**：`DesktopSessionService` 前台服务 `START_STICKY`；`onCreate` 关幻影进程监控（`settings_enable_monitor_phantom_procs=0`，失败只记日志）；回前台 FGS 丢了会补启。真机该设置已是 0。
  - [x] **B3 切网后应用仍“无连接/加载错误”**：网路回调绑主线程 Looper + 回前台刷新；Husk 假 netlink 读 `network.conf` 输出 IPv4+IPv6 地址/路由，新增 `/proc/net/if_inet6`、`/proc/net/ipv6_route`；`poll/ppoll` 切片拦截检测 token 变化并推 `RTM_NEWROUTE`/`RTM_DELROUTE`（GLib `GNetworkMonitorNetlink` 只认路由消息，收到 `RTM_NEWLINK` 会报 `unexpected netlink message 16` 并撤掉监听源）。真机开关 Wi‑Fi 复测。
  - [x] **B4 通用网络层（代理部分）**：`HuskNetworkConfig.proxyEnvironment()` 把 Android 全局代理转成 `http_proxy/https_proxy/no_proxy` 注入登录/会话进程（`localhost`/`127.0.0.1`/`::1` 不代理；暂不支持带认证代理，`ProxyInfo.username/password` 是 @hide）。DNS/IPv6/MTU/TLS/QUIC 通用层未动：本机无代理、无复现场景，未验证。
  - [x] **B5 ChatGPT 登录 `token exchange failed`**：直连探测 `auth.openai.com/oauth/token` 返回 403 `unsupported_country_region_territory`（出口 IP 地区限制）；另叠加 B2 的“浏览器前台、CLI 后台被断网”。判定：OpenAI 地区限制 + 后台断网，不是本地栈缺陷。B2 已修；地区限制需支持地区节点（VPN 模式全容器透明；HTTP 代理模式走 B4 注入）。未取得报障人 VPN 下原始错误码。
  - [x] **B6 Chromium/Electron GPU 可选（实验，默认关）**：Husk `execpolicy` 支持 `LINUXHUB_CHROMIUM_GPU=1` 时不注入 `--disable-gpu`；设置页「Chromium 硬件加速（实验）」开关。容器内无 Chromium，未做真机 A/B。
  - [x] **B7 Qt WebEngine 沙箱**：guest 全局注入 `QTWEBENGINE_DISABLE_SANDBOX=1`（已确认 env 可见）；容器里只有 `QtWebEngineProcess` 没有 Qt WebEngine 应用，未实测效果。
  - [x] **B8 浏览器与应用衔接**：默认浏览器 `firefox.desktop`；`xdg-open https://example.com` 在桌面会话环境实测拉起 Firefox 并打开页面（真机截图）。OAuth `localhost` 回跳未单独验证。
  - [x] **B9 AppImage 无 FUSE**：`APPIMAGE_EXTRACT_AND_RUN=1` 全局注入；`linuxhub-appimage` 包装器 + `.desktop` + MIME 注册（`xdg-mime query default application/vnd.appimage` → `linuxhub-appimage.desktop`）；`/etc/xdg/mimeapps.list` 仅在未设置时追加，不覆盖用户选择。
  - **镜像**：以上 6 个文件（`linuxhub-appimage`、`linuxhub-appimage.desktop`、`linuxhub-packagekitd`、PackageKit service、修正 servicedir 顺序的 `linuxhub-system-bus.conf`、含 AppImage 关联的 `/etc/xdg/mimeapps.list`）同时烘焙进重打的 rootfs 镜像，也进了 `container-assets` 增量包（revision `2027-01-02-husk063-b-group-v1`，180 payload、484 delete）；旧容器覆盖安装由增量包更新，APK `ensureGnomeSessionAssets()` / `ensureAppImageHandler()` 仅兜底。
  - **Husk 发布**：改动（假 netlink IPv4/IPv6、poll 推送、Chromium GPU 开关）发 **Husk 0.0.63**；CI cargo fmt 红叉由 `d20c611` 修复（main CI 绿）；LinuxHub 侧 `HuskRuntime.VERSION=0.0.63`、资产修订 `husk-runtime-0.0.63-20270102-r239`、loader `9cff32bd33d6…c74142`。

- [x] **16. 硬件键盘回车失效 + 增量包覆盖 `~/.bashrc`（2027-01-02 已修，同 versionCode 212 重编）**
  用户反馈（蓝牙键盘，`lyeeon@Linuxhub`）：① 第一次正常；完全杀进程再进桌面，输 `python -V` 后回车不起作用，切到 Android 再切回 Ubuntu 才恢复回车；② 第二次进入 `python` 未找到，`ls /usr/bin/py*` 只有 python3/python3.12（无 `python`），`cd python3-config` 报“符号链接的层数过多”；用户称第一次装过 python/pip 并配了环境变量，问是不是丢了。
  - ① 推断：`WdKeyRouter.shouldYieldToIme` 对 ENTER 也返回 true（只放过 Ctrl/Alt/Meta 与 CapsLock）；冷杀重进后 `WdIme.hardwareImeReady()` 仍为真但 IME 会话/焦点实际已失效，回车让路后没人回传 → 被吞；切前后台重新 attach/focus 即恢复（与现象吻合）。修前先抓 `a11yKey` / `WdIme sendKeyEvent` 日志确认是谁吃掉；兜底方向：回车/退格等编辑键在无组字时直接 evdev。
  - ② FACT：Ubuntu 24.04 默认只有 `python3`，没有 `python`（需 `python-is-python3` 包或 alias；本机容器装了 `python-is-python3` → `/usr/bin/python -> python3`）。截图说明 python3 本体没丢；“第一次装的 pip/库还在不在”要看 `dpkg -l | grep python3-pip`、`pip list`、`~/.local/lib/python3.12/site-packages`，截图看不出来。`python3-config` 成环本机同版本容器没有（→ `python3.12-config` → `aarch64-linux-gnu-python3.12-config`），疑用户手动改过 /usr/bin 或包状态坏。
  - 我们自己的真 bug：`container-assets` 增量带 `home/@HOME@/.bashrc`（内容 = `/etc/skel/.bashrc`）和 `home/@HOME@/.config/dconf/user`，`ContainerAssetUpdater` 哈希不同就覆盖 → 每次 APK 更新应用增量都会把用户改过的 `~/.bashrc`（alias/PATH，如 `alias python=python3`）冲回模板，dconf 设置也会被重置。改法：家目录文件只在目标不存在时补种（或移出增量）。
  - 附图 1000143740：看是重进后的 GNOME 桌面（顶栏 + 左侧 dock）+ 新开的终端只有一行提示符（紫底）；若用户意思是“第二次进来紫屏/桌面没画出来”，要再取日志确认，不能只凭照片定。
  - **已修（App 侧，未发版）**：① `WdKeyPolicy.isEditingKey()` + `shouldYieldToIme(keyCode, metaState, composing)`：编辑/导航键没组字时不让路（直通 evdev）；`WdIme.isComposingNow()`，`composing` 改为以锚点 Editable 真实组字 span 为准；`WdKeyRouter` 打 `editingKey code= composing= yield=` 日志；`WdKeyPolicyTest` 6 例，全量单测 233/233 过。真机待蓝牙键盘复测。② `container-assets` 删 3 个 home 文件（180→177）+ 4 条 home delete（484→480），revision `2027-01-02-husk063-b-group-v2`，manifest sha `ac65c617…7839de`；`ContainerAssetUpdater.parseManifest` 拒绝任何 `home/` 目标，`ContainerAssetUpdaterTest` 加用例；`verify-shipping-assets.py` 断言无 home/。`python` 命令缺失是 Ubuntu 24.04 默认（只有 python3），与增量覆盖无关。

- [x] **17. D12 静态 ELF 的 ptrace 路径翻译（Husk 0.0.65，2027-01-02 完成并发版）**
  - Husk：`runtime/crates/path-shim/src/trace.rs`（no_std）+ `lib.rs` 接线；`execve` 命中静态 ELF → `fork` + `PTRACE_TRACEME` 只跟进该子树；入口改写路径（`openat`/`openat2`/`newfstatat`/`statx`/`faccessat*`/`*at` 系列/`statfs`/`truncate`/`chdir`/`chroot`/`inotify_add_watch`/`execve*`），`readlinkat`/`getcwd` 出口折回；动态 ELF 改写成 loader 调用后 detach；`NR_STATIC_TRACE=0` 可关。
  - 关键坑（FACT）：arm64 改 syscall 号必须 `PTRACE_SETREGSET(NT_ARM_SYSTEM_CALL)`（x8 无效）；注入 `mmap` 后 pc 要拨回 `svc`；`PTRACE_EVENT_EXEC` 后清 scratch 但 `in_syscall` 保持 true；tracer 里读真实 fd 路径必须自己 `readlinkat /proc/self/fd/N`（不能用 shim 缓存）；`getcwd` 返回含 NUL、`readlinkat` 不含。
  - loader sha256 `22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695`（1,529,344 B）；Husk 0.0.65 已 push + tag + Release（`v0.0.65`）。
  - LinuxHub 侧：`HuskRuntime.VERSION=0.0.65`、资产修订 `husk-runtime-0.0.65-20270102-r241`、`versionCode 212` / `Myth-Hebe`；APK 已编并覆盖安装，用户手机快没电，本轮未做真机复测。
  - 事故记录：测试期有 bug 的 loader 曾删掉容器 `/etc/passwd`、把 `/etc/hostname` 写成 `ok`，已从 `/etc/passwd-` 恢复（1432 B、644），hostname 恢复 `Linuxhub`。

- [x] **18. Husk 0.0.68 + Myth-Athena 213（2027-01-02 已编、已装机，LinuxHub 未发版）**
  - 1) loader `exec_library_path()` 先 `append_runpath_dirs()` 再合并 `/etc/ld.so.husk-path`，`exec_declared_dirs()` 用 `runpath::out_has_dir` 去重（修 0.0.62 RUNPATH 被 4060/4096 缓冲耗尽的失效）。loader sha256 `114e743f642c8ef4d735b15fd49a0c7468bcca5a888586abad90f85c985ce530`。
  - 2) 镜像内 `/etc/ld.so.husk-path` 旧索引：`ensureHuskLibraryPath(force)` 加 `var/lib/doro/husk-library-path.version` 代数标记（`linuxhub-husk-library-path-20270102-r2`），新镜像/旧容器首启重扫一次；不重烘镜像。
  - 3) APK 装包后刷新索引：`ldconfig` 包装脚本追加 `husk-ldconfig --library-path-file /etc/ld.so.husk-path`（保留退出码）；`ensureGnomeSoftwarePackage()` 装完 `force = true` 重扫。
  - 4) 主页自动检查更新：`UpdateCenter.requestAutoCheck()` 进程级 `SupervisorJob+IO` scope（切页不取消）+ `AtomicBoolean` 防重入 + 全局 `available` 驱动弹窗；新增 `KEY_LAST_CHECK_CODE` 与 `autoCheckDue()`（versionCode 变了立即重查）。
  - 验证：Gradle 单测 235/235；`verify-shipping-assets.py --source-only` PASS；`check-doc-consistency.sh` PASS；APK `com.linuxhub.myth` 213 Myth-Athena，1,927,709,633 B，SHA-256 `f3772826f5f88cb23718b144f76392653b84fb23ba5fe8c3e57375c144076da3`，已覆盖安装 PLE110；真机功能待用户自测。
  - Husk Release：[v0.0.68](https://github.com/xishanp/Husk/releases/tag/v0.0.68)（`husk-arm64.tar.gz` 25,395,632 B，SHA-256 `b3392963c3d11906e2152cf130a03040d50e2644dcf61af09b855c8fb3e95a75`）。

- [x] **19. Husk 0.0.69 + Myth-Athena 213 热修（2027-01-02 已装机，LinuxHub 未提交/发版）**
  - 根因：Husk 0.0.67 的 `cef_like()` 把 `icudtl.dat` / `snapshot_blob.bin` / `v8_context_snapshot.bin` 当作 CEF 特征（Electron / Chromium / CEF 共用），星火商城 `/opt/spark-store/bin/spark-store` 与写作 `/opt/xiezuo` 被 `cef_helper()` 截走，漏注 `--disable-gpu` / `--in-process-gpu` / `--ozone-platform=wayland` / `--password-store=basic`，GPU 进程 `exit_code=11`，星火商城打开一片空白。
  - 修复：`cef_like()` 只按名字认 `promecefpluginhost` / `QtWebEngineProcess`，结构特征只认 CEF 独有的 `libcef.so`，并显式排除 Chromium 名字、`chrome-sandbox`、`resources/app.asar`；WPS/QtWebEngine 保持 CEF 分支，不写单应用特判。
  - Husk 0.0.69：commit `d07b1be`，tag `v0.0.69`，Release 已发（`husk-arm64.tar.gz` 25,396,873 B，SHA-256 `b0e8da6420b5d8bed80a1829a40b8924a83df36a3be7020700cd5c6338e6bac3`）；loader SHA-256 `37dff008115bfd9bd84fa68b1ee49d7ee8c34c6875355ab4d813638647d0434e`（1,529,344 B）。
  - LinuxHub：`HuskRuntime.VERSION=0.0.69`、资产修订 `husk-runtime-0.0.69-20270102-r245`、loader `37dff008115b…`；APK 1,927,709,645 B，SHA-256 `b3970f8ae30842ff737355f829e679bf30b3b9463385fdd474ecc08d32f961c9`，已覆盖桌面与手机。
  - 验证：`check-loader-repro.sh` PASS（ubuntu-24.04  loader `37dff008…`）；`check-doc-consistency.sh` PASS；`verify-shipping-assets.py` PASS（Husk 0.0.69，10/10 hashes match）；`HuskHardwareAssetsTest` PASS。真机星火商城待用户打开验证。

- [x] **20. Myth-Athena 213 正式发布（2027-01-03）**
  - SSH：实验室新增可选 Dropbear 服务（端口 2222，仅公钥认证、禁用密码与 root），支持 `linuxhub-sshd` 终端命令与可选前台服务后台常驻；运行时为 Dropbear 0.2022.83 补丁版。
  - 最终镜像：1,563,427,523 B，SHA-256 `e5e42215a282df8db2e111d171f52c822e07d98f6168a9b102e6a5362e01b953`，117,142 个条目（补回 123 个 Yaru 图标别名符号链接）；container-assets revision `2027-01-03-husk069-ssh-v1`（203 payload / 480 delete，manifest SHA-256 `90f5a878b90ddf0163484e764373e4dd5c5e6c418bee897bc157507e92e96c29`）。
  - APK：`LinuxHub-Myth-Athena.apk`，1,935,428,204 B，SHA-256 `07c287469a30d9e3d44cb466a2395539206fcf84f08b37898c4416b8a12d78e9`；已覆盖桌面并 `adb install -r` 到 RMX3357。
  - 验证：`:app:assembleRelease`、`apksigner verify`、`verify-shipping-assets.py` 全量、`check-doc-consistency.sh`、`test_rootfs_image_lock.py` 均通过；SSH 端到端连接待用户真机自测。
  - 液态玻璃 SSH 开关修复：`CapsuleSwitch` 玻璃分支补自身的 `clickable`，SSH 页两个开关行整行可点；重建 APK 1,935,428,204 B，SHA-256 `07c287469a30d9e3d44cb466a2395539206fcf84f08b37898c4416b8a12d78e9`，已覆盖桌面并 `adb install -r` 到 RMX3357。
  - GitHub Release：`myth-athena`（LinuxHub 2.0 · Myth-Athena），资源为 APK、`.sha256`、`update.json`、Shizuku、Brevent。

## 四、不要再犯的坑

- **不要删 worktree 的主仓库**：`LinuxHub-1.1.9-rebuild` 里放着所有 worktree 共享的 `.git`，删它等于删掉整个仓库元数据（2026-11-22 发生过，靠 GitHub 重建）。
- `docs/research/` 在 `.gitignore` 里：研究笔记不进仓库、不发布。**但总账在本地**：
  `docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md`，续做先读最后一节（当前是 §12，2026-12-06）。
- 别拿视频/观感当性能结论，先在同一台机器上量数据。
- 天玑 vs 高通是两条腿：任何“只在测试机上爽”的方案都要问一句天玑怎么办。
