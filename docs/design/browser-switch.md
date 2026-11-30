# 更换浏览器（Chrome → Firefox）

更新时间：2026-12-01
适用范围：LinuxHub 2.0 / Husk 运行时的桌面（GNOME 46 · Wayland · WD 后端）

本轮把产品浏览器从 Chrome 换成 Firefox，并把两者在初始化链路上的位置对调。
下面第二节起是这次换轨留下的待办（图标、通知条、视频解码等），归到
《成为真正的应用》这一档里。

## 一、本轮已完成

- [x] 产品浏览器从 Chrome 换成 Firefox 161（Mozilla 官方 linux-aarch64 原版，
      Vendor=Mozilla / BuildID=20261118180411，未改一行源码）。
      原因：这份 Mesa 只导出 GLES 3.2，Chromium 只认 ANGLE，ANGLE-GL 需要桌面
      GL 4.x，`--use-angle=vulkan` 又要 PanVK 没有的扩展，GPU 进程必定 SIGSEGV。
      Firefox 走 EGL/GLES（zink → PanVK → Mali），是当前唯一能跑的浏览器。
- [x] 浏览器进初始化：`ensureFirefoxProduct`（解包 → 图标 → 桌面项 → 默认浏览器
      → 预置 profile），带 sha256 + 版本标记，换包自动重装。
- [x] Chrome 全链路下架：vendor 任务清单、离线包 tar、`doro-chrome`、桌面项、
      hicolor 图标、`libgbm-husk.so`。老容器由 `removeLegacyChrome` 清残留。
- [x] 真机验收（2026-12-01 06:56，天玑 RMX3357）：会话重启后 Dock 显示真正的
      Firefox 狐狸图标（不再是通用齿轮）；页面顶部**没有**沙箱提示条；首启不弹
      「条款/隐私」窗；直接打开 www.baidu.com 且渲染完整。

## 二、待办

### 1. 图标 / 停靠栏

- [x] 图标与桌面项在会话启动前就绪后，Dock 与窗口都能正确取到 Firefox 图标。
- [ ] 遗留：**会话运行中**才新增的桌面项仍会被 GNOME Shell 缓存成通用齿轮图标
      （Shell 不会因文件出现自动重扫；guest 里没有 `gtk-update-icon-cache` /
      `update-desktop-database`，`gsettings` 也因缺 glib schemas 跑不了）。
      需要在 guest 补齐这些工具，或提供一个「重进会话就绪」之外的刷新钩子。
- [ ] Dock 默认只 pin 了 home / terminal，Firefox 还没进 Dock 固定项。

### 2. 通知条 / 沙箱提示

- [x] 提示条已消除，真机确认（`userChrome.css` 隐藏 `#notifications` /
      `.notificationbox-stack` / `notification-message` 生效）。
- 注意这只是**收掉提示**，沙箱本身仍然起不来：容器内是 uid 0，没有 `/dev`，
  没有 user namespace，`libmozsandbox.so` 预加载失败。真要修得给 guest 补
  `/dev` 和 userns，属于另一个量级的活。

### 3. 视频播放（浏览器侧）

- [x] 已跑通，H.264 与 VP9 都能解（真机 2026-12-01，证据见
      `docs/design/evidence/388-firefox-media-20261201/`）。
- 根因有两条，都是环境侧，不是 Firefox 侧：
  1. `libmozavcodec.so` / `libmozavutil.so` 依赖同目录的 `libgkcodecs.so`，三个库
     按裸名互相查找。husk 的加载器只按 `LD_LIBRARY_PATH` 搜索，不替 Firefox 解
     `$ORIGIN`，于是 PDMFactory 一个解码器都拿不到，现象是「没有找到支持的视频格式」，
     日志是 `OnDemuxerInitDone: No supported decoder for video track`。
  2. 解码若落进 Utility 进程，那个进程起来就被 SIGSYS 打死
     （`Couldn't create decoder in Utility Generic process` + `exited on signal 31`）。
- 修法：install.sh（新装）与 `ensureFirefoxMediaFix()`（已装容器，标记
  `.doro-firefox-media-v1`）把三条库链接到 `/usr/lib/aarch64-linux-gnu/`；
  `user.js` 关掉 RDD/Utility 通道、允许音频在内容进程内解码、关内核侧 seccomp。

### 4. 首启体验

- [x] 真机确认：首启不弹「条款/隐私」，不弹欢迎页，直接进首页。

### 5. 体积与内存

- APK +78MB（Firefox 压缩包），解压 307MB；运行时整棵进程树 RSS ≈ 1.7GB。
- 决策：不与 Chrome 并存（已下架），单浏览器方案确定。

### 6. husk-bridges 里的 Chrome 时代残留

- `app/src/main/cpp/wd/gbm_alloc.c`（gralloc dma-buf 分配服务）与 `wd_bridge.c`
  里的 `husk_gbm_alloc_start()` 是给 Chromium 的 gbm 替身用的，Kotlin 侧已不再
  安装 `libgbm-husk.so`。
- 二进制必须在 guest 内原生重编，所以这段 C 代码留到下次重建 `husk-bridges`
  时一起删，避免源码与已发布二进制不一致。

### 7. 第三方浏览器 / PWA

- Chrome 若要回来，只有两条路：Mesa 补桌面 GL（要动 panvk kbase 补丁，风险高），
  或者给 PanVK 补 ANGLE 需要的 Vulkan 扩展（工作量大）。
- 桌面里的 PWA / 网页快捷方式还没做：Firefox 已设成默认浏览器（`/etc/xdg/mimeapps.list`），
  但从桌面双击链接打开、以及「安装为应用」的图标还没接。

## 三、已知红灯（与本轮改动无关）

`GnomeDesktopCompatibilityTest` 有 5 项在 HEAD 上就是红的：测试断言
`gnome-shell --wayland --mode=linuxhub-ubuntu-min`、`dbus-run-session` 等串，
而当前 `GnomeDesktopCompatibility.sessionScript()` 里没有这些内容。属于上一轮
GNOME 会话脚本改动没同步测试，等桌面链路收口时一起处理。
