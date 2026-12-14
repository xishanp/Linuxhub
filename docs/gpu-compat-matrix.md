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

## 当前对外结论（2026-12-14）

- **已有成功实机数据的 GPU 档位全部通过端到端上屏，可以正常进入 GNOME 桌面并使用：**Adreno 825 / 830v1、Mali-G77 MC9（v9）、Mali-G610（v10）、Mali-G615（v11）、Mali-G720 MC12（v12 整档）、Mali-G925 MC12（v13 整档）。
- **尚无成功实机数据的档位仍是 UNKNOWN，不判定为跑不通：**Mali-G710（v10）、Mali-G715（天玑 9200 / v11）、Mali v14。
- 支持结论与六台阶工程日志分开记录。“用户确认可用”能证明端到端结果；没有原始日志的 Probe / Vulkan / EGL / 30 分钟稳定性格子继续保留 UNKNOWN / 🟡，不拿结果反推日志。

## 现状（2026-12-14，最终台账）

| 家族 | arch | 驱动线路 | 1 Probe | 2 Vulkan | 3 EGL/Zink | 4 Mutter | 5 Presentation | 6 Stability | 支持结论 |
|---|---|---|---|---|---|---|---|---|---|
| Mali-G77 MC9（RMX3357 / MT6893） | 9 | 旧 `fristonerr-1.2.0` | ✅ | ✅ | ✅ | ✅ | ✅ 2400×1080 | ✅ 30 min / 60.69 fps（HuskWD 378–380） | ✅ 已验证 |
| Adreno 825（PLE110 / SM8735） | — | Turnip `d211037c` | ✅ | ✅ | ✅ | ✅ | ✅ 2362×1080 | 🟡 有过长跑，未按本表口径重测 | ✅ 已验证 |
| Mali-G610 MC6（天玑 8200 用户实机） | 10 | universal 新驱动（arch 10） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | ✅ 用户实机确认（2026-12-14） | 🟡 用户反馈“完美运行”；未按 30 min 日志口径复核 | ✅ 用户确认 |
| Mali-G710（天玑 9000S 用户报） | 10 | universal 新驱动（arch 10） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN（此前报进不去桌面，未取日志） | UNKNOWN | 🟡 尚无成功实测样本，不判定为跑不通 |
| Mali-G615（天玑 8300 系用户实机） | 11 | universal 新驱动（arch 11） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | ✅ 用户实机确认 | UNKNOWN | ✅ 已实机跑通 |
| Mali-G715（天玑 9200） | 11 | universal 新驱动（arch 11） | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | 🟡 尚无成功实测样本 |
| Mali-G720 MC12（天玑 9300 / 9300+ / 9400E） | 12 | universal 新驱动（arch 12） | 🟡 用户侧通过；原始探针日志待补 | 🟡 家族用户侧通过 | 🟡 家族用户侧通过；硬件链路日志待补 | ✅ 家族用户侧确认 | ✅ 用户确认 V12 整档正常（2026-12-14） | ✅ 用户侧确认；30 min 日志待补 | ✅ V12 整档 |
| Mali-G925 MC12（天玑 9400 / 9500S） | 13 | 新 `panvk-kbase` universal 33.9 MB | ✅ 9500S：`41 pass / 0 fail`、`gpu_id 0xd8300015` | ✅ 9500S 新驱动实机可用 | 🟡 用户确认正常使用，但未取日志区分硬件 Zink / llvmpipe | ✅ 家族用户侧确认 | ✅ 用户确认 V13 整档正常（2026-12-14） | ✅ 用户侧确认；30 min 日志待补 | ✅ V13 整档 |
| Mali v14 | 14 | 新驱动 | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | 🟡 待实机 |

## 几条不能省的注解

- 2026-12-14 用户实机确认：天玑 8200（G610 / v10）、天玑 8300 系（G615 / v11）、v12 整档（G720 MC12）与 v13 整档（G925 MC12）均可正常使用。这是用户侧端到端反馈，不等于已经采集完六台阶的全部原始日志；支持结论可以打勾，工程日志仍按 UNKNOWN / 🟡 保留。
- **当前没有成功实测样本的是 G710（v10）、G715（天玑 9200 / v11）与 v14；G710 只是尚未完成测试，不判定为跑不通。**
- **v13 的 `deviceName` 是合并名 `Mali-G725/G925`**：上游 27.0 才拆开，别把它当成"识别错了"。
- **旧驱动没有 `G925` 这一行**，v13 会落到 `G725` 那行匹配；能匹配 ≠ 能渲染。
- **9400E 的型号/arch 已校正**：MediaTek 官方规格是 Immortalis-G720 MC12，属 `arch v12`；天玑 9400 / 9500S 才是 Immortalis-G925，属 `arch v13`。不能把 9400E 的历史白线归到 G925 家族。
- **新代 Mali 白横线已按呈现层统一处理**：权威探针 `arch >= 10` 时，本地 SurfaceView 改走宿主自有线性 AHB 环，`AHardwareBuffer_lock` 同步 cache，GL 上传后由 `eglSwapBuffers` 产生显示 fence；GLES3 直接用 `GL_UNPACK_ROW_LENGTH` 消费 stride，GLES2 保留逐行打包。该路径复用远程呈现链路，不改高通、旧 v9 和远程编码器。V12/V13 已由用户确认整档可用；原始转屏、残影和帧率日志仍可作为后续工程证据补测。
- 选路默认 universal 新驱动；只有探针权威给出 arch≤9 才选旧驱动。`--vk` 只记录 Vulkan 能否枚举，不再在失败时自动降级。
- 2026-12-13 的全局 32/16 客户区对齐已撤回：该规避会同时改变 Qualcomm 与 MediaTek 在 `exact / custom / scaled` 下的桌面尺寸。9400E 的早期 139 与 AFBC/WSI pitch 仍只是候选假设，但 V12 整档已由用户确认可用，不再作为发布阻塞项。

## 怎么加一行

> 普通用户跑通后不需要填完整矩阵；只需在 [已确认设备登记](device-reports/confirmed-devices.md) 追加一行设备型号并提交 PR。

1. 先跑台阶 1，把探针原始输出贴进来（不要转述）。
2. 台阶 2/3 用 `VK_ICD_FILENAMES=<该家族该走的 ICD>` 单独跑，不要叠我们的会话 env。
3. 台阶 5 必须给**画面证据**（截图或远程桌面流），进程活着不算。
4. 任何一格没数据就留 UNKNOWN，不要用"同系列应该没问题"补。
