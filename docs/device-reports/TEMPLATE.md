# 实机兼容性报告

> 复制本文件为 `docs/device-reports/<GitHub用户名>-<设备名>.md`，删除不适用的说明。
> 只写实际观察到的内容；没有数据就写 `UNKNOWN`，不要用“同系列应该可以”补格。

## 贡献者

- GitHub：`@your-name`
- 是否同意合并后在 README / ACKNOWLEDGEMENTS 中列出：是 / 否

## 设备与软件

| 项 | 值 |
| --- | --- |
| 设备型号 | |
| SoC | |
| GPU 型号 | |
| Mesa `pan_arch` | |
| Android 版本 | |
| 内核版本 | |
| 页大小 | 4 KiB / 16 KiB / 64 KiB / UNKNOWN |
| LinuxHub 版本名 | |
| LinuxHub versionCode | |
| APK SHA-256 | |
| 安装方式 | 全新安装 / 覆盖安装 |

## 验证结果

| 台阶 | 结果 | 证据 |
| --- | --- | --- |
| Probe | PASS / FAIL / UNKNOWN | `/tmp/doro-gpu-probe.log` 关键输出 |
| Vulkan | PASS / FAIL / UNKNOWN | `vulkaninfo --summary` 关键输出 |
| EGL / Zink | PASS / FAIL / UNKNOWN | `eglinfo -B` 关键输出 |
| Mutter | PASS / FAIL / UNKNOWN | 进程与画面证据 |
| Presentation | PASS / FAIL / UNKNOWN | 截图或远程桌面画面 |
| Stability | PASS / FAIL / UNKNOWN | 连续运行时长；30 分钟为完整验收 |

## 最终线路

```text
GPU selection attach:
后端=
桌面分辨率 / 帧率=
```

## 问题与边界

- 是否出现黑屏、花屏、横向白线、崩溃、残影或转屏异常：
- 是否只在某个分辨率 / 小窗 / 动画场景出现：
- 其他说明：

## 证据附件

- 截图：
- 脱敏日志：
- 复现步骤：
