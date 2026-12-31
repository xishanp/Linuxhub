# LinuxHub 跨会话记忆清单

> 给下一个会话（和我自己）看的：当前状态、发版铁律、待办清单、踩过的坑。
> 每次动发版或桌面栈之前，先读这一页。

## 一、当前状态（Myth-NewYearsDay 209）

- 已发布：GitHub Release tag `myth-newyearsday`，versionName **Myth-NewYearsDay**，versionCode **209**
- 包名 `com.linuxhub.myth`，显示名 `LinuxHub`；运行时 **Husk 0.0.59**，呈现 **HuskWD 1.0.0**
- 当前架构：Husk 原生 glibc 用户态 + GNOME/Mutter Wayland → HuskWD → SurfaceFlinger；不是 PRoot、虚拟机或第二套内核
- 当前 APK 与 SHA-256 以 [README.md](README.md) 和构建产物为准；发布后以 GitHub Releases `myth-newyearsday` 为准
- 历史版本 Myth-Prometheus（201）的签名、安装包和回滚记录属于旧发布线，不能当作当前版本
- 源码分支：`main`、`codex/linuxhub-2.0`

## 二、发版铁律（吃过大亏）

1. 必须：
   ```sh
   sh ./gradlew :app:assembleRelease -x lintVitalRelease --no-daemon
   ```
2. 签名前后按当前发布脚本核对包名 `com.linuxhub.myth`、`versionCode 209` / `Myth-NewYearsDay`、Husk `0.0.59`、HuskWD `1.0.0` 与 loader / libc 哈希；`tools/ci/check-doc-consistency.sh` 必须通过。
   每次 Release 还必须多挂 `update.json`（`versionCode`/`versionName`/`apk`/`notes`），否则 app 自动检查更新查不到、不弹窗。
3. 当前版本 tag 为 `myth-newyearsday`；换版本名才新开 tag，只有同一版本名内的补丁才替换该 tag 资产。
4. 上传后用 `gh api repos/xishanp/Linuxhub/releases/tags/myth-newyearsday` 核对 asset 的 `digest=`。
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

## 四、不要再犯的坑

- **不要删 worktree 的主仓库**：`LinuxHub-1.1.9-rebuild` 里放着所有 worktree 共享的 `.git`，删它等于删掉整个仓库元数据（2026-11-22 发生过，靠 GitHub 重建）。
- `docs/research/` 在 `.gitignore` 里：研究笔记不进仓库、不发布。**但总账在本地**：
  `docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md`，续做先读最后一节（当前是 §12，2026-12-06）。
- 别拿视频/观感当性能结论，先在同一台机器上量数据。
- 天玑 vs 高通是两条腿：任何“只在测试机上爽”的方案都要问一句天玑怎么办。
