# GPU 兼容矩阵（按家族，不按机型）

> 一句话：**探针通过 ≠ 桌面可用**。这张表把两件事分开记，任何一格没测过就写 UNKNOWN，
> 不拿"某台机器起来过"外推到整个家族。

## 六个台阶

| # | 台阶 | 判据 |
|---|---|---|
| 1 | Probe | `husk-gpu-probe` 优先从 kbase `RAW_GPU_ID` 读 arch（`source=kbase authority=authoritative_arch scope=arch`）；该结果只证明 arch，不证明 Vulkan/EGL/Mutter；UAPI 不可用时 `source=vk_name authority=fallback_name` 仅用于诊断，不参与选路；universal 路径另需随包钉死的 `libSPIRV-Tools.so`、Wayland 1.24、libxcb 1.17 DRI3/Present |
| 2 | Vulkan | `vulkaninfo --summary` 能枚举出物理设备（不是 `VK_ERROR_INITIALIZATION_FAILED`） |
| 3 | EGL / Zink | `eglinfo -B` 在 `EGL_PLATFORM=surfaceless` 下不报 `failed to create dri2 screen` |
| 4 | Mutter | `gnome-shell` 起到合成器（进程活着 + 真出窗口，不是只活不画） |
| 5 | Presentation | 画面真的上屏（截图 / 远程桌面流里能看到完整桌面） |
| 6 | Stability | 连续 ≥30 分钟不崩、不闪、不花 |

## 现状（2026-12-14）

| 家族 | arch | 驱动线路 | 1 Probe | 2 Vulkan | 3 EGL/Zink | 4 Mutter | 5 Presentation | 6 Stability |
|---|---|---|---|---|---|---|---|---|
| Mali-G77 MC9（RMX3357 / MT6893） | 9 | 旧 `fristonerr-1.2.0` | ✅ | ✅ | ✅ | ✅ | ✅ 2400×1080 | ✅ 30 min / 60.69 fps（HuskWD 378–380） |
| Adreno 825（PLE110 / SM8735） | — | Turnip `d211037c` | ✅ | ✅ | ✅ | ✅ | ✅ 2362×1080 | 🟡 有过长跑，未按本表口径重测 |
| Mali-G610 MC6（天玑 8200 用户实机） | 10 | universal 新驱动（arch 10） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | ✅ 用户实机确认（2026-12-14） | 🟡 用户反馈“完美运行”；未按 30 min 日志口径复核 |
| Mali-G710（天玑 9000S 用户报） | 10 | universal 新驱动（arch 10） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | ❌ 报"进不去桌面"，未取日志 | UNKNOWN |
| Mali-G715 / G615（天玑 9200 / 8300） | 11 | universal 新驱动（arch 11） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN |
| Mali-G720 | 12 | 新 universal（arch 12） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN |
| Mali-G925 / G725（9400e / 9500S） | 13 | 新 `panvk-kbase` universal 33.9 MB | ✅ 9500S：`41 pass / 0 fail`、`gpu_id 0xd8300015` | ✅ 9500S 新驱动实机可用 | 🟡 用户确认正常使用，但未取日志区分硬件 Zink / llvmpipe | ✅ 9500S 已进入 GNOME | ✅ 9500S 用户实机确认“完美运行”（2026-12-14） | 🟡 9500S 运行正常；未按 30 min / 帧率口径复核；9400e 白横线待查 |
| Mali v14 | 14 | 新驱动 | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN |

## 几条不能省的注解

- 2026-12-14 用户实机确认：天玑 9500S（arch v13）与天玑 8200（Mali-G610，arch v10）均可正常使用。这是用户侧端到端反馈，不等于已经采集完六台阶的全部原始日志。
- **v13 的 `deviceName` 是合并名 `Mali-G725/G925`**：上游 27.0 才拆开，别把它当成"识别错了"。
- **旧驱动没有 `G925` 这一行**，v13 会落到 `G725` 那行匹配；能匹配 ≠ 能渲染。
- **9400e 的白横线最强候选是 AFBC pitch 未对齐**（驱动里自带 `WSI pitch is not aligned on an AFBC tile`、
  `wsi_no_afbc` / `noafbc` 两个调试开关），**未做决定性验证**：要看远程桌面流里是否同样出现——
  流里干净、手机屏花，问题在 Android 显示管线（下游）；流里也花，才是渲染/取帧。
- 选路默认 universal 新驱动；只有探针权威给出 arch≤9 才选旧驱动。`--vk` 只记录 Vulkan 能否枚举，不再在失败时自动降级。
- 2026-12-13 的全局 32/16 客户区对齐已撤回：该规避会同时改变 Qualcomm 与 MediaTek 在 `exact / custom / scaled` 下的桌面尺寸。9400E 的 139 与 AFBC/WSI pitch 仍只是候选假设；历史 9500S 小窗 139 需按最新包复测。任何后续处理都必须拿到实机日志后再按 GPU family 定向。

## 怎么加一行

1. 先跑台阶 1，把探针原始输出贴进来（不要转述）。
2. 台阶 2/3 用 `VK_ICD_FILENAMES=<该家族该走的 ICD>` 单独跑，不要叠我们的会话 env。
3. 台阶 5 必须给**画面证据**（截图或远程桌面流），进程活着不算。
4. 任何一格没数据就留 UNKNOWN，不要用"同系列应该没问题"补。
