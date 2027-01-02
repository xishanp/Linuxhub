# LinuxHub 跨会话记忆清单

> 给下一个会话（和我自己）看的：当前状态、发版铁律、待办清单、踩过的坑。
> 每次动发版或桌面栈之前，先读这一页。

## 一、当前状态（Myth-Iris 211）

- 已构建并真机验证：versionName **Myth-Iris**，versionCode **211**（GitHub Release tag `myth-iris` 待发布）
- 包名 `com.linuxhub.myth`，显示名 `LinuxHub`；运行时 **Husk 0.0.62**，呈现 **HuskWD 1.0.0**
- 当前架构：Husk 原生 glibc 用户态 + GNOME/Mutter Wayland → HuskWD → SurfaceFlinger；不是 PRoot、虚拟机或第二套内核
- 当前 APK 与 SHA-256 以 [README.md](README.md) 和构建产物为准；发布后以 GitHub Releases `myth-iris` 为准（当前尚未上传）
- 历史版本 Myth-Prometheus（201）的签名、安装包和回滚记录属于旧发布线，不能当作当前版本
- 源码分支：`main`、`codex/linuxhub-2.0`

## 二、发版铁律（吃过大亏）

1. 必须：
   ```sh
   sh ./gradlew :app:assembleRelease -x lintVitalRelease --no-daemon
   ```
2. 签名前后按当前发布脚本核对包名 `com.linuxhub.myth`、`versionCode 211` / `Myth-Iris`、Husk `0.0.62`、HuskWD `1.0.0` 与 loader / libc 哈希；`tools/ci/check-doc-consistency.sh` 必须通过。
   每次 Release 还必须多挂 `update.json`（`versionCode`/`versionName`/`apk`/`notes`），否则 app 自动检查更新查不到、不弹窗。
3. 当前版本 tag 为 `myth-iris`；换版本名才新开 tag，只有同一版本名内的补丁才替换该 tag 资产。
4. 上传后用 `gh api repos/xishanp/Linuxhub/releases/tags/myth-iris` 核对 asset 的 `digest=`。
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

- [ ] **13. 双 UI 风格：液态玻璃 + Material Design 3（局内切换，晚点做）**
  需求：保留液态玻璃为默认，新增一套真正的 Material Design 3 风格；在「设置 → 外观」里选择「界面风格：液态玻璃 / Material Design 3」，切换后即时生效，不重启 Activity、不退出桌面/丢页面状态；软键盘、鼠标、触控板、终端和桌面路径都不受影响。
  参考：KernelSU（`tiann/KernelSU`）用 `UiMode { Miuix, Material }` + `LocalUiMode`（`staticCompositionLocalOf`），`ui_mode` 存 `SharedPreferences`，`MainActivity` 下发并由 `KernelSUTheme` 选 `MaterialExpressiveTheme` 或 `MiuixTheme`；每页共享 `*Screen.kt` 的 ViewModel/状态/actions，再 `when (LocalUiMode.current)` 调 `*Material.kt` / `*Miuix.kt` 两套渲染。切风格只是状态变化触发 Compose 重组，不重建页面。
  我们的做法：不要只换 `MaterialTheme` 配色冒充 MD3。新增 `AppUiStyle { LiquidGlass, Material3 }` + `LocalUiStyle` + 持久化；根主题分叉，玻璃模式保留 `AppleLiquidGlassScene` / `GlassPane` / `LiquidBottomTabs` / 按压光与拉伸动效，M3 模式走 `Scaffold` / `NavigationBar` / `TopAppBar` / `Card` / `AlertDialog` / `Switch` / `Slider` + Material ripple/tonal surface，且不录 backdrop、不跑玻璃动效；业务状态/路由共享，先抽公共语义组件（AppCard / AppButton / AppDialog / AppBottomBar / AppHeader）或按主要页面拆玻璃/M3 两套渲染器。
  现状：约 14 个 UI 文件、约 200 处玻璃调用；`MyApplicationTheme` 目前只把配色映射进 MaterialTheme，页面大量用 `AppleInk` / 固定字号与自定义玻璃组件，所以不能靠单开关完成。建议先做主题框架 + 公共组件 + 主页/设置/关于三页，跑通后再铺文件传输、连接页和终端控件。

- [ ] **14. 无 root 兼容性提升（先记录方案，未动手；要求任何内核都通吃）**
  目标：无 root 下把应用兼容性做到极限；不动已稳定的软键盘/鼠标/触控板/GPU 上屏/输入法路径。
  已更正的事实：星火“一直加载不出来”不是白屏（且只在部分机型，疑似网络，不是 Qt WebEngine 沙箱）；“新版不适配需旧版、旧版也打不开”= 新旧都不行（环境/依赖问题）；静态 ELF 用**仅限静态进程子树**的 ptrace 翻译，动态程序零影响。
  本轮划掉：x86/架构（box64/Wine）、deepin 源混用、蓝牙、音频（“音屏”）；Flatpak/Snap/bwrap 无 userns 无解。
  A 系统集成（通用低风险）：① `pkexec` → `husk-su`（现在只有 sudo 换了；星火 `pkexec ssinstall`、gdebi 都走它）；② `systemctl` 兼容壳（daemon-reload/enable/start 等返回成功或映射 husk-init，另加 `loginctl`/`systemd-detect-virt` 空壳）——.deb postinst 调 systemctl 失败是“装不上”的直接原因；③ polkit 授权链（`polkitd`+`pkexec` 实测，`pkcheck` 已过）；④ postinst 工具核对（desktop-file-utils / shared-mime-info / hicolor-icon-theme / libglib2.0-bin 镜像已有）。
  B 沙箱/包格式/网络：⑤ AppImage 注入 `APPIMAGE_EXTRACT_AND_RUN=1` + 注册 MIME（无 `/dev/fuse`）；⑥ “一直加载”网络诊断日志（DNS / IPv6 / MTU / TLS / 代理 / 商店域名可达性）；⑦ Chromium/Electron GPU 可选（现固定 `--disable-gpu`，先 A/B）；Qt WebEngine 沙箱已撤。
  C 硬件桥：⑧ 视频硬解 VA-API（照 Termux:VA：MediaCodec→Mesa VA driver；现仅 720p Constrained Baseline）——若“音屏”含视频则去掉；⑨ 摄像头 V4L2 完整度（DMABUF/controls/跨进程假 fd）；⑩ USB Host API 桥（Android USB fd 交给用户态，无 root 可做）；⑪ 虚拟 evdev（`/dev/input/event*`）。
  D 静态 ELF：⑫ 仅静态 ELF 进程子树走 ptrace 路径翻译（`PTRACE_TRACEME` 可用；4.19 无 seccomp-notify）；Go / musl / Rust-static 可行，静态 glibc 无解（`rseq`/`set_robust_list` 被 seccomp 杀）。
  内核通吃审查（做之前逐项过）：不依赖某一内核或厂商 seccomp——不用 seccomp user-notif（4.19 EINVAL）；不用 `PTRACE_GET_SYSCALL_INFO`（<5.3 无，改 `PTRACE_GETREGSET`）；不调会被 app seccomp SIGSYS 的 syscall（mount/unshare/openat2/clone3/io_uring）；不写死页大小（16K/64K）；能力探测必须在 app 域做（shell 域结果不算）；ptrace 只 trace 自己 fork 的子进程、不用 attach；`process_vm_readv` 不可用时退回 `PTRACE_PEEKDATA/POKEDATA`。
  现状：仅记录，未改代码、未提交。

## 四、不要再犯的坑

- **不要删 worktree 的主仓库**：`LinuxHub-1.1.9-rebuild` 里放着所有 worktree 共享的 `.git`，删它等于删掉整个仓库元数据（2026-11-22 发生过，靠 GitHub 重建）。
- `docs/research/` 在 `.gitignore` 里：研究笔记不进仓库、不发布。**但总账在本地**：
  `docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md`，续做先读最后一节（当前是 §12，2026-12-06）。
- 别拿视频/观感当性能结论，先在同一台机器上量数据。
- 天玑 vs 高通是两条腿：任何“只在测试机上爽”的方案都要问一句天玑怎么办。
