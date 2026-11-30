# 388 · 浏览器视频解码（Firefox / 天玑 RMX3357）· 2026-12-01

真机：Realme RMX3357（MT6893 / Mali-G77 MC9），Android 13，Husk 运行时（无 root），
包名 `com.linuxhub.myth.husk`，rootfs `files/linux/distributions/ubuntu-24.04/rootfs`。

## 一、症状

网页里任何视频都失败：

- 直接打开 mp4/webm：`没有找到支持的视频格式和 MIME 类型`（`MEDIA_ERR_SRC_NOT_SUPPORTED`）。
- `<video>` 页面：同上，`video.error.code=4`。

## 二、定位过程（原始输出）

### 1. 解封装是好的，缺的是解码器

`MOZ_LOG=MediaDecoder:5,MediaFormatReader:5,MediaDemuxer:5`：

```
[Child 19238: MediaPDecoder #1]: D/MediaDemuxer WebMDemuxer[...]::ReadMetadata: Read metadata OK
[Child 19238: MediaSupervisor #1]: D/MediaFormatReader ::OnDemuxerInitDone: No supported decoder for video track (video/vp9)
[Child 19238, MediaDecoderStateMachine #1] WARNING: Decode error: NS_ERROR_DOM_MEDIA_METADATA_ERR (0x806e0006)
```

即：WebM 元数据读成功，PDMFactory 没有任何解码器。

### 2. 解码库互相找不到

在 guest 内 dlopen 三个库：

```
FAIL opt/firefox/libmozavutil.so  libgkcodecs.so: cannot open shared object file: No such file or directory
FAIL opt/firefox/libmozavcodec.so libgkcodecs.so: cannot open shared object file: No such file or directory
OK   opt/firefox/libgkcodecs.so
```

`libmozavcodec.so` / `libmozavutil.so` 依赖同目录的 `libgkcodecs.so`，按裸名查找。
husk 的加载器只按 `LD_LIBRARY_PATH` / `NR_LIBRARY_PATH` 搜索，不替 Firefox 解
`$ORIGIN`，所以这三个库互相看不见，PDMFactory 于是零解码器。

补链接后同一测试：

```
OK opt/firefox/libmozavutil.so
OK opt/firefox/libmozavcodec.so
OK opt/firefox/libgkcodecs.so
```

### 3. 解码器能建了，但落在 Utility 进程里，被 SIGSYS 打死

只补链接时的 mp4 日志：

```
Telemetry MEDIA_CODEC_USED= 'audio/mp4a-latm'
Telemetry MEDIA_CODEC_USED= 'video/avc'
D/MediaFormatReader ::NotifyError: Audio Decoding error: NS_ERROR_FAILURE (0x80004005)
  - Couldn't create decoder in Utility Generic process
[Parent ..., IPC I/O Parent] WARNING: process ... exited on signal 31
```

`process 31` 是 SIGSYS。Utility 进程在本环境里起来就被打死。

### 4. 回归

`media.allow-audio-non-utility=true` + `media.cubeb.sandbox=false`（连同
`security.sandbox.*.level=0`、`media.utility-process.enabled=false`）之后：

```
Telemetry MEDIA_CODEC_USED= 'audio/mp4a-latm'
Telemetry MEDIA_CODEC_USED= 'video/avc'
```
（无任何 Decode error）

VP9 同样通过：

```
Telemetry MEDIA_CODEC_USED= 'video/vp9'
```

真机画面：`https://www.w3schools.com/html/mov_bbb.mp4` 正常出画、进度条 0:10/0:10。

## 三、固化

两条路径都进初始化，不再依赖手工：

- 新装：`assets/firefox/install.sh` 建三条 `libgkcodecs/libmozavcodec/libmozavutil`
  链接到 `/usr/lib/aarch64-linux-gnu/`；资产 `user.js` 携带上述 prefs。
- 已装容器：`ensureFirefoxMediaFix()`（标记 `.doro-firefox-media-v1`）补链接 +
  补齐缺的 prefs，跑一次写标记。

验证（2026-12-01 07:34，先手工删掉链接和 prefs 再冷启动 APK）：

```
libgkcodecs.so     -> /opt/firefox/libgkcodecs.so
libmozavcodec.so   -> /opt/firefox/libmozavcodec.so
libmozavutil.so    -> /opt/firefox/libmozavutil.so
---MARK--- firefox media fix v1
---PREFS--- 6        # 4 条 security.sandbox.* + allow-audio-non-utility + cubeb
```
