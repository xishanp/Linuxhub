# 13 · 原生桌面媒体与音画同步（2026-12-16，只记账未开工）

> 状态：只记账，未改实现、未重打包、未真机验收。范围是 guest 内的原生 Linux 桌面应用；不含 Android 原生应用窗口、Shizuku 或远程桌面。

## 1 · 新提交的两个 Issue

两个 Issue 都开在 `xishanp/Linuxhub`；Husk 仓库目前没有新 Issue/PR。

| Issue | 时间 | 用户原话 | 当前判定 |
|---|---|---|---|
| [#20 视频解码很容易出现故障 而](https://github.com/xishanp/Linuxhub/issues/20) | 2026-12-16 · open | 「在软件运行中，一旦涉及到播放声音，绝对会一卡一卡的」 | 与本地音频/音画链路有关，但缺设备、日志、播放器、文件类型、复现步骤；根因 **UNKNOWN**，不能直接认定等于 ~90 ms 固定延迟 |
| [#19 视频播放好卡](https://github.com/xishanp/Linuxhub/issues/19) | 2026-12-07 · open | 「视频似乎无法正常编码，尝试更换编码方式了，效果不佳」 | 与 #20 不是同一描述；需区分软解、硬解、渲染合成和音频卡顿；根因 **UNKNOWN** |

## 2 · 已核对的链路事实（FACT）

1. **本地显示没有视频编码**：只有权威探针判定 `Mali arch >= 10` 的新驱动走 `host-ahb`（宿主线性 AHB 环 + GLES 上传）；高通和旧 Mali v9 仍走原生 `direct`（SurfaceView BufferQueue 的 dmabuf 直交 guest）。两条路径都不做 H.264/H.265 视频编码。
2. **本地音频不做编码**：这是 PipeWire → `AF_UNIX` → AAudio 的 S16LE 裸 PCM。本地直通正确，不应为了本地播放增加 AAC/Opus。
3. **A/V 同步未闭环**：Husk 账本 §13.3 / 2026-12-01 实测音频约 107 ms、视频约 17 ms，声音仍晚约 90 ms；`AAudioStream_getTimestamp` 的 `written - pos` 恒定约 85.3 ms（固定延迟、无累积漂移）。宿主只记录日志，guest 只设 `PW_KEY_NODE_LATENCY`（服务图调度 quantum），没有把真实 AAudio/HAL 延迟通过 `SPA_PARAM_Latency` 回传。
4. **原生应用硬件编码未打通**：当前 `husk_drv_video.so` 只暴露 H.264 `VAEntrypointVLD`，没有 `VAEntrypointEncSlice`；`encoder.sock` 是实验/摄像头录制桥，输入固定 PTS=0、输出 PTS 丢弃，`husk-record` 的 MP4 只有单条 H.264 轨、按平均 fps 生成时间轴，没有音频轨。不能当作通用音视频编码。
5. **标准 VA 硬解仍未稳定完成**：1080p/High 路径存在过去停摆记录，当前公开口径仍是软解兜底；不能说“硬解已经没问题”。

## 3 · 社区方案结论（只读）

- 最接近通用路线的是 [lfdevs/termux-va](https://github.com/lfdevs/termux-va)：Mesa VA 前端 + Android MediaCodec daemon，无 root，支持多容器；decode 覆盖 AVC/HEVC/VP8/VP9/AV1，encode 覆盖 AVC/HEVC/VP9。
- 但它自己的兼容表只明确 FFmpeg 在 Snapdragon 与非 Snapdragon 可用；Chromium、Firefox、OBS、VLC 在非 Snapdragon 为 ❌，OBS/VLC 还需专用构建。它没有音频/A/V 同步桥，视频侧仍以 NV12 CPU 拷贝和同步提交为主，不能当 MediaTek 上的直接替代品。
- 其许可证为 GPL-3.0，Husk 为 Apache-2.0；只能参考架构，不能直接复制代码进 Husk。
- 音画同步的社区标准路线是：PipeWire 用 `SPA_PARAM_Latency` 上报包含硬件渲染延迟的实际输出延迟；`PW_KEY_NODE_LATENCY` 只控制调度 quantum。本地播放保持 PCM 直通；只有录制/推流才编码音频，并保留视频/音频的统一 PTS。

## 4 · 当前决定与恢复开工条件（USER_STATED，2026-12-16）

- **这些先不做**：不改本地显示路径，不动高通/旧 v9 的 native direct，不引入本地桌面视频编码，不改 VA 驱动与 AAudio。
- 恢复开工的顺序：
  1. 向 #20/#19 补设备、系统版本、播放器/网页、文件类型、日志和复现步骤；把“声音卡顿”“视频卡/编码失败”分开定位。
  2. 再做 AAudio 实际延迟 → guest `SPA_PARAM_Latency` 的反馈闭环，避免把 ~90 ms 固定延迟误算成播放器能力。
  3. 最后评估标准 VA-API 编码入口与 PTS 贯穿；`encoder.sock` 的现有实验代码不升级成正式方案，除非补齐 PTS、音轨和标准封装。

技术侧完整核对已记在 Husk `LEDGER.md` §119。
