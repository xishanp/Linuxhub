# 台前调度实施账本

- 账本起点：2026-12-19
- 规则：每轮只追加，不删除或改写旧条目；记录错误用新条目勘误。
- 长期目标与边界见 [`README.md`](README.md)。

## 条目模板

```md
## RNNN — YYYY-MM-DD

- 状态：IN_PROGRESS / DONE / BLOCKED
- 本轮目标：
- 已核实事实：
- 本轮改动：
- 验证结果：
- 决策/风险：
- 未完成/阻塞：
- 下一轮第一动作：
```

## R000 — 2026-12-19

- 状态：DONE
- 本轮目标：建立台前调度长期目标与每轮账本，确认主资料位置和当前工作区约束。
- 已核实事实：
  - 长期目标已在 Codex 目标系统创建，状态为 `ACTIVE`，唯一主线为 LinuxHub 台前调度。
  - 完整逆向主资料位于 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`；当前版本包含布局状态、枚举、偏好项、控制面、状态机、组件模型、布局公式、动画/几何常量和覆盖度审计。文档末尾明确保留了少数 `NOT VERIFIED`/高可信疑似项，不能当已证实事实使用。
  - `stage-manager-reverse/` 还包含 `report.md`、`prefs-types.txt`、`part30-components.md`、`wmapp-*`、`syms.txt`、`demangled.txt` 等配套证据文件，后续按主题交叉核对。
  - 当前没有台前调度业务代码；本轮只在仓库新增 `docs/stage-manager/README.md` 与 `docs/stage-manager/LEDGER.md`。
  - 工作区已有未提交的 CodeBuddy 改动（`LinuxContainerManager.kt`、`ContainerPaths.kt`、`MainActivity.kt`、`container-assets.*`、`OFFLINE_ASSETS.md`、`PROVENANCE.md`），必须保留，未做任何修改或回退。
- 本轮改动：
  - 创建 `docs/stage-manager/README.md`。
  - 创建 `docs/stage-manager/LEDGER.md`。
- 验证结果：
  - 已通过工具调用确认长期目标状态为 `ACTIVE`。
  - 已核对主逆向文件、配套证据文件和仓库未提交改动清单。
  - 尚未开始实现，尚未运行编译/单测/镜像校验。
- 决策/风险：
  - 主规格固定为 Apple Stage Manager 逆向资料；`gnome-stage-manager` 降为 GNOME 46 接入第二参考。
  - 现有未提交改动与台前调度尚未冲突，但后续若改到 `LinuxContainerManager.kt` 或 `container-assets.*` 必须逐段核对，不能覆盖已有内容。
- 未完成/阻塞：
  - 尚未把逆向主文档整理成可实现的状态机表、布局公式表、动画参数表、输入行为表和验收场景表。
  - 尚未定位右上角状态栏/控制中心、“暗色模式”卡片和现有桌面会话桥接代码。
- 下一轮第一动作：从 `stage-manager-full.md` 抽取并核对状态机、布局、动画、输入与边界规则，形成第一版实现规格和验收矩阵；随后只读定位控制中心与桌面桥接。

## R001 — 2026-12-19

- 状态：DONE
- 本轮目标：只读定位 GNOME Shell 46 控制中心、暗色模式卡片与现有 LinuxHub GNOME overlay 接入点，并确认后续台前调度的落地位置。
- 已核实事实：
  - 本机 GNOME Shell 的 JS 资源位于 `app/src/main/assets/offline/rootfs-gnome-arm64.bin` 内 `./usr/lib/gnome-shell/libshell-14.so` 的 `.gresource.shell_js_resources` section（文件偏移 `0x471b8`，大小 `0x2791e8`）；已切片为 `/tmp/linuxhub-shell-js.gresource`，其中包含 `/org/gnome/shell/ui/panel.js`、`/org/gnome/shell/ui/quickSettings.js`、`/org/gnome/shell/ui/status/darkMode.js`。
  - `panel.js` 使用 `N_QUICK_SETTINGS_COLUMNS = 2`，创建 `DarkModeStatus.Indicator()`；`darkMode.js` 中 `DarkModeToggle extends QuickToggle`，监听 `org.gnome.desktop.interface` 的 `color-scheme` 并在 `default` / `prefer-dark` 间切换。
  - `QuickSettingsMenu` 提供 `addItem` / `insertItemBefore` / `getFirstItem`；`QuickToggle` 支持 `title`、`subtitle`、`iconName`、`checked`、`clicked`。
  - 当前 LinuxHub overlay 通过 `G_RESOURCE_OVERLAYS=/org/gnome/shell=$OVERLAY_RESOURCE_ROOT` 注入（`GnomeDesktopCompatibility.kt:210`），overlay 目录目前只有 `ui/main.js`、`ui/layout.js`、`ui/sessionMode.js`，尚无 `panel.js`、`quickSettings.js` 或 `status/stageManager.js`。
  - 主逆向文档 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md` 中已确认状态模型、分组/舞台模型、枚举 rawValue、关键偏好默认值、布局公式与部分交互参数；具体转场 spring 参数、完整输入状态转移、默认 HotKey、SkyLight/Dock/ControlCenter 函数级逻辑仍标为 `NOT VERIFIED` 或待核。
- 本轮改动：
  - 仅新增 `docs/stage-manager/README.md`、`docs/stage-manager/LEDGER.md`，并追加本账目 `R001`。
  - 未改任何业务代码、rootfs、container-assets 或现有未提交改动。
- 验证结果：
  - 已确认长期目标状态为 `ACTIVE`。
  - 已确认 overlay 路径与 `G_RESOURCE_OVERLAYS` 注入位置。
  - 已确认 rootfs 内 GNOME Shell JS 资源包含 `panel.js`、`quickSettings.js`、`status/darkMode.js`。
  - 尚未运行编译、单测、镜像校验；尚未实现台前调度业务功能。
- 决策/风险：
  - 固定入口保持为右上角状态栏 → 控制中心 → 在暗色模式卡片旁新增“台前调度”卡片。
  - GNOME 46 接入壳仍需在“完整 overlay `panel.js`”与“LinuxHub 自有 GNOME Shell extension 插入 QuickSettings”之间选定一条；无论哪条，都不能改变以主逆向文档为唯一体验标准。
  - 工作区已有 CodeBuddy 未提交改动，后续触碰 `LinuxContainerManager.kt`、`container-assets.*` 前必须先逐段核对。
- 未完成/阻塞：
  - 未写 `docs/stage-manager/SPEC.md` 与 `ACCEPTANCE.md` 的可执行规格/验收矩阵。
  - 未确定台前调度状态机的数据结构和 GNOME Shell 46 实现入口。
  - 未实现控制中心卡片、持久化状态或 GNOME Shell 桌面桥接。
- 下一轮第一动作：选定控制中心接入方案（优先评估原生 overlay 或自有 extension 哪种能最小改动接入 QuickSettings），然后实现“台前调度”卡片、独立持久化状态和开关事件，再接状态机核心。

## R002 — 2026-12-19

- 状态：DONE
- 本轮目标：确认长期目标与每轮记账机制已经落地，并把当前已生成但尚未入账的台前调度扩展骨架、纯逻辑模块和测试结果补记清楚，保持账本与工作区一致。
- 已核实事实：
  - Codex 长期目标当前为 `ACTIVE`，目标内容已固定为“只做 LinuxHub 台前调度”，并写入“每轮开工先读账本，收工追加本轮事实、改动、验证和遗留项”的约束。
  - `docs/stage-manager/README.md` 已写明唯一长期主线、Apple 逆向主规格、`gnome-stage-manager` 2.0.4 第二参考、固定控制中心入口、实现范围、不碰其他模块和不提交/不推送的边界；`docs/stage-manager/LEDGER.md` 已建立只追加的条目模板。
  - 工作区已存在首版自有 GNOME Shell 46 扩展骨架：`extension.js`、`metadata.json`、`stage-core.js`、`stage-layout.js`、`stage-store.js`、`stage-runtime.js`。
  - 当前扩展入口会在 Quick Settings 中新增“台前调度”开关卡片，并尝试插到暗色模式卡片后面；它仍依赖 `quickSettings._darkMode` 这一内部属性，尚未在 GNOME 46/GJS 运行时验证。
  - `stage-core.js`、`stage-layout.js`、`stage-store.js` 提供无 GI 依赖的状态机、已核实公式、配置持久化与容错解析；`singleWindowWithPromotion` 的精确 Apple 触发条件仍标记为 `PROVISIONAL`，不能当作已验证事实。
  - 当前未接入 `ensureGnomeSessionAssets()`、GNOME session mode、`apply-ubuntu-defaults.sh`、rootfs 或 `container-assets`；尚未实现完整侧栏/缩略图、动画、拖拽、输入和窗口边界行为，因此不能宣称台前调度核心体验已完成。
  - 工作区原有 CodeBuddy 未提交改动仍在，未回退或覆盖；本轮未修改手机、音频、终端、CodeBuddy、HuskWin、rootfs 或 `container-assets`。
- 本轮改动：
  - 仅追加本账目 `R002`，记录既有工作区状态和验收边界；未改业务代码。
- 验证结果：
  - 已调用目标状态接口确认长期目标为 `ACTIVE`。
  - 已核对 `docs/stage-manager/README.md` 与 `LEDGER.md` 内容完整。
  - 已重新运行 `node --test app/src/test/js/stage-manager-core.test.mjs`：12 tests / 12 pass / 0 fail。
  - 已重新执行扩展目录全部 JS 语法检查：6 个文件全部通过。
  - 尚未执行 Gradle 编译/单测、GNOME/GJS 实机验证、rootfs 修改与 `gzip -t`、`container-assets` 合并、release 构建。
- 决策/风险：
  - 长期目标与每轮账本协议以 `docs/stage-manager/README.md`、`docs/stage-manager/LEDGER.md` 为仓库内的唯一记账口径。
  - 控制中心卡片插入依赖 Quick Settings 私有属性，后续必须做 GNOME 46 兼容验证；失败时不得静默宣称可用。
  - 当前扩展只是接入与编排骨架，不是完整 Apple Stage Manager 体验实现。
  - 后续修改 `LinuxContainerManager.kt`、`container-assets.*` 时必须叠加在现有 CodeBuddy 改动之上，禁止整文件覆盖或重新生成单文件 delta。
- 未完成/阻塞：
  - 扩展尚未接入现有 GNOME 会话资源复制、启用配置和权限设置。
  - 尚未在 GNOME 46/GJS 实际加载验证 QuickSettings 插入、D-Bus 服务、窗口信号和最小化/恢复。
  - 尚未实现完整的侧栏/舞台/pile 视觉、缩略图、布局与动画、拖拽和全部窗口生命周期边界。
  - rootfs、`container-assets`、Gradle 测试与 release 构建均未完成。
- 下一轮第一动作：先读本账本和 `README.md`，然后把 `linuxhub-stage-manager@linuxhub` 接入 `LinuxContainerManager.ensureGnomeSessionAssets()`、`linuxhub-ubuntu-min.json` 与 `apply-ubuntu-defaults.sh`，并核对复制后的目录/文件权限。

## R003 — 2026-12-19

- 状态：DONE
- 本轮目标：保持长期目标与每轮记账机制生效，把台前调度自有扩展接入 GNOME 会话资源与启用配置，并补齐侧栏布局、Stage 排序和对应验证；不进入完整 UI/实机阶段。
- 已核实事实：
  - Codex 长期目标状态仍为 `ACTIVE`，唯一主线、Apple 逆向主规格、`gnome-stage-manager` 2.0.4 第二参考、固定控制中心入口及不碰其他模块的边界已经写入 `docs/stage-manager/README.md`，每轮开工读账本、收工追加账目的协议已写入 `docs/stage-manager/LEDGER.md`。
  - `LinuxContainerManager.ensureGnomeSessionAssets()` 已通过新增的 `copyAssetTree()` 把 `desktop/gnome/extensions/linuxhub-stage-manager@linuxhub` 递归复制到 rootfs 的 `/usr/share/gnome-shell/extensions/linuxhub-stage-manager@linuxhub`；复制后目录设置可读且可进入，文件设置所有用户可读，避免 Android asset 的 `0600/0700` 权限阻止桌面身份加载。
  - `app/src/main/assets/desktop/gnome/linuxhub-ubuntu-min.json` 与 `apply-ubuntu-defaults.sh` 均已加入 `linuxhub-stage-manager@linuxhub`，保留原有 Ubuntu Dock、AppIndicators、Ding、Tiling Assistant 项。
  - 扩展文件当前为 6 个：`extension.js`、`metadata.json`、`stage-core.js`、`stage-layout.js`、`stage-runtime.js`、`stage-store.js`；`metadata.json` 面向 GNOME Shell 46。
  - `stage-layout.js` 新增 `REFERENCE_STAGE_FRAME`、`stripLayoutScale()`、`resolveStripLayout()`、`nearestStageIndex()`、`stripHoverScale()`、`stripClickScale()`；`stage-core.js` 新增 `reorderStage()`。
  - 逆向文档只确认了 `stripHoverScaleDistance=16`、`stripClickDownScaleDistance=16`、行数范围等常量，没有完整恢复所有缩放归一化和行数选择公式；因此当前缩放归一化属于 LinuxHub 自适应实现，不能写成已验证 Apple 原公式。`singleWindowWithPromotion` 仍为 `PROVISIONAL`。
  - 当前仍只有状态机、公式模块、持久化、D-Bus 服务和最小窗口编排骨架；没有 GNOME actor 侧栏、`Clutter.Clone` 缩略图、完整动画转场、拖拽排序/合并、预览和全部窗口生命周期边界，不能宣称台前调度体验完成。
  - 工作区原有 CodeBuddy 未提交改动仍在，本轮修改 `LinuxContainerManager.kt` 时是在其现有 diff 上窄范围追加；未触碰手机、音频、终端、CodeBuddy、HuskWin、rootfs 二进制或 `container-assets`。
- 本轮改动：
  - `app/src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt`：追加 `copyAssetTree()` 与扩展目录复制调用（保留原有 CodeBuddy 改动）。
  - `app/src/main/assets/desktop/gnome/linuxhub-ubuntu-min.json`、`app/src/main/assets/desktop/gnome/apply-ubuntu-defaults.sh`：启用台前调度扩展。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/`：扩展骨架及本轮 `stage-core.js`、`stage-layout.js` 增量。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：覆盖 UUID、GNOME 46 元数据、本地模块导入、启用配置和递归复制/权限代码的契约测试。
  - `app/src/test/js/stage-manager-core.test.mjs`：补充侧栏布局、边界索引、缩放范围、Stage 重排与非法参数测试。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R003`。
- 验证结果：
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：13 tests / 13 pass / 0 fail。
  - 扩展目录 6 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `apply-ubuntu-defaults.sh` 执行 `sh -n`：通过；`linuxhub-ubuntu-min.json` 通过 JSON 解析。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`。
  - 检查 `app/build/outputs/apk/debug/app-debug.apk`：6 个扩展文件、启用 JSON 与 defaults 脚本均打包在 `assets/desktop/gnome/` 下。
  - 尚未执行 GNOME 46/GJS 实机加载、D-Bus 交互、窗口最小化/恢复、缩放与 Stage 切换验证；尚未更新 rootfs 镜像、`container-assets` 或 release 包。
- 决策/风险：
  - 继续以 `docs/stage-manager/README.md` 为唯一长期目标口径，以 `LEDGER.md` 只追加记账。
  - Quick Settings 插入仍依赖 GNOME 46 的 `quickSettings._darkMode` 内部属性，需在 GNOME 46 实际运行时验证；验证失败必须记录，不得静默宣称可用。
  - 下一阶段先实现 GNOME actor 层，保持纯状态机和布局公式独立，避免把窗口生命周期逻辑塞回状态机。
- 未完成/阻塞：
  - 尚未实现真正的 GNOME 侧栏 actor、`Clutter.Clone` 实时缩略图、液态玻璃视觉、打开/关闭/切换/合并动画、悬停与按压反馈、拖拽排序/合并/拖出/取消、预览、热区自动隐藏、滚轮和键盘输入。
  - 最大化/取消最大化、全屏进入退出、锁屏/解锁、工作区切换、空 Stage、单窗口、关闭最后窗口、溢出等完整边界尚待实现和实机验收。
  - 尚未更新 `rootfs-gnome-arm64.bin` 与 `container-assets.*`，尚未做镜像完整性校验和 release 构建。
- 下一轮第一动作：先读 `LEDGER.md`、`README.md` 和主逆向文档的布局/输入章节，然后新增独立的 `stage-sidebar.js` GNOME 46 actor 层，先接入侧栏显示、窗口 `Clutter.Clone` 缩略图和 Stage 点击切换，再逐步补动画与拖拽输入。

## R004 — 2026-12-19

- 状态：DONE
- 本轮目标：实现第一版真正的 GNOME Shell 46 actor 侧栏，把纯状态机/布局模块接到 `Clutter.Clone` 缩略图、点击切换、拖拽排序/合并和滚动；保持只做台前调度。
- 已核实事实：
  - `extension.js` 现在先启动 `StageManagerController`，再创建并启动 `StageSidebar`；扩展禁用时先停止侧栏再停止 controller，保证 actor、信号、监听和窗口编排按顺序清理。
  - `StageSidebar` 使用 `Main.layoutManager.addChrome()` 挂载一个独立侧栏面板；面板放在当前主显示器 `getWorkAreaForMonitor()` 工作区内，因此不会覆盖 LinuxHub 当前固定左侧的 Ubuntu Dock。该避让属于 LinuxHub 集成规则，不是 Apple 原始常量。
  - 侧栏以 `resolveStripLayout()` / `resolveStripPanelHeight()` 计算面板和卡片尺寸；使用 `St.ScrollView` + 竖向 `St.BoxLayout` 承载 Stage 卡片，支持滚轮滚动并把当前 Stage 滚入可视区。
  - 每张 Stage 卡片最多显示 `leftStripPileMaximumWindowCount`（默认 3）层 `Clutter.Clone` 实时窗口缩略图；每层按窗口原始纵横比用 `fitSizeWithin()` 适配，不拉伸变形；层叠顺序、缩放和偏移由 `resolvePileStackLayout()` 计算。
  - 窗口缩略图有两条回退：最小化前用 `paint_to_content()` 缓存画面并在 `Clutter.Clone` 不可用时显示静态帧；仍不可用时显示应用图标或窗口标题，不会让卡片变成空白。
  - 卡片下方显示最多 3 个去重后的应用图标行；当前 Stage 使用独立液态玻璃高亮样式。
  - 输入已接入：悬停按 `stripHoverScale()` 放大、按下按 `stripClickScale()` 反馈、点击释放调用 `switchToStage()`、拖拽超过阈值后在侧栏内用 `nearestStageIndex()` + `reorderStage()` 排序、拖出侧栏则调用 `mergeStages()` 合并进当前 Stage、滚轮调用滚动调整。
  - 侧栏在显示器工作区发生全屏时隐藏；显示器变化、缩放变化和 `in-fullscreen-changed` 会触发重建。
  - `StageManagerRuntime` 新增 `connect()`、`getActiveSnapshot()`、`getWindow()`、`getPreferences()`、`switchToStage()`、`reorderStage()`、`mergeStages()`、`moveWindowToStage()`；窗口/工作区/焦点/状态变化后会向 UI 发送快照。
  - `stage-layout.js` 新增 `fitSizeWithin()`、`resolveStageCardMetrics()`、`resolvePileStackLayout()`、`resolveStripPanelHeight()`；这些是无 GI 依赖的纯函数，已由 Node 单测覆盖。
  - 尚未实现 `autoHide` 边缘触发和隐藏丝滑过渡、拖拽幽灵/拖拽取消动画、Stage 切换完整进出场动画、3D 透视与堆叠旋转、最大化提升/恢复、最小化到 strip 的精确分组边界、锁屏/解锁和空 Stage 行为。
  - 尚未在本机 GNOME Shell 46 / GJS 实际运行验证 St/Clutter API 行为和 Quick Settings 卡片插入；当前只有静态契约、语法、Node 单测和 APK 打包证据，不能宣称真机已经可用。
  - 工作区原有 CodeBuddy 未提交改动仍保留；本轮未改手机、音频、终端、CodeBuddy、HuskWin、rootfs、`container-assets` 或 release 包，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：新增 GNOME 46 actor 层。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stylesheet.css`：新增液态玻璃侧栏/卡片/缩略图样式。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：新增运行时快照、Stage 操作 API 和变更通知。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js`：新增缩略图适配、卡片指标、堆叠几何和面板高度纯函数。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/extension.js`：接入 `StageSidebar` 生命周期。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增 actor 组合几何测试，Node 测试增至 14 项。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：扩展文件清单加入侧栏和样式，新增 clone/输入/快照/合并/运行时 API 契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R004`。
- 验证结果：
  - 扩展目录 7 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：14 tests / 14 pass / 0 fail。
  - `apply-ubuntu-defaults.sh` 的 `sh -n` 与 `linuxhub-ubuntu-min.json` JSON 解析：通过。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`。
  - 检查 debug APK：`assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/` 共 8 个文件（7 个 JS + metadata + stylesheet 计入总数为 8 个扩展文件清单项：metadata、6 个核心/入口 JS、sidebar JS、stylesheet），全部进入 APK。
  - 尚未执行 GNOME 46/GJS 运行时加载、实际 Quick Settings 插入、D-Bus 开关、真实窗口 clone 和鼠标/滚轮/拖拽交互验证。
- 决策/风险：
  - 继续以 `stage-core.js` 维护状态机、`stage-layout.js` 维护无 GI 公式、`stage-runtime.js` 维护 GI/窗口编排、`stage-sidebar.js` 维护 actor/输入，避免职责混杂。
  - 本轮未实现的视觉/动画细节不得在后续汇报中写成已经完成；尤其是 3D 透视、弹簧参数默认值和自动隐藏边缘触发仍待实现。
  - 侧栏避让左侧 Ubuntu Dock 是当前工作区约束下的临时集成策略，后续需在真实 GNOME 46 会话中确认是否与 Dock、Tiling Assistant 发生输入或工作区冲突。
- 未完成/阻塞：
  - 未完成全部 Stage 进出场、切换、合并、最大化/全屏退出、拖拽取消和回弹动画。
  - 未实现 `autoHide` 的悬停边缘显示/离开延迟隐藏及隐藏动画。
  - 未实现最大化/取消最大化、最小化到 strip、锁屏/解锁、空 Stage 点击和完整单窗口边界规则。
  - 未更新 `rootfs-gnome-arm64.bin`、`container-assets.*`，未做 `gzip -t` 镜像完整性校验与 release 构建。
  - 当前环境没有可执行的 GNOME Shell 46/GJS 会话；真机运行验证仍是外部阻塞，但在用户允许之前不操作手机。
- 下一轮第一动作：继续只改台前调度：先补面板/Stage 切换转场和 `autoHide` 边缘触发（默认仍关闭），并为最小化/最大化/全屏/空 Stage 边界补纯状态机测试；不碰 rootfs、container-assets、手机或其他模块。

## R004-勘误 — 2026-12-19

- `R004` 的验证结果把扩展文件数量写错了：当前扩展目录实际是 **8 个文件**，即 `extension.js`、`stage-core.js`、`stage-layout.js`、`stage-runtime.js`、`stage-sidebar.js`、`stage-store.js` 共 **6 个 JS**，加上 `metadata.json` 和 `stylesheet.css`。
- 已重新核对：6 个 JS 的 `node --input-type=module --check` 全部通过；APK 清单确认这 8 个扩展资源文件全部被打入 debug APK。`R004` 中“7 个 JS 文件”的表述作废。

## R005 — 2026-12-19

- 状态：DONE
- 本轮目标：补齐自动隐藏边缘触发与显隐过渡、空 Stage、最大化/全屏/最小化状态跟踪、拖拽取消保护和桌面点击进入空 Stage 的第一版桥接，并在最新工作树上完成验证与记账。
- 已核实事实：
  - Codex 长期目标状态仍为 `ACTIVE`；唯一主线仍是 LinuxHub 台前调度，主规格仍是 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`。
  - 逆向主文档已确认 `autoHide=false`、`autoHideWhenOccluded=true`、`autoHideDelay=0.15s`、`autoHideOverlapThreshold=30pt`、`hiddenStripPeekWidth=0`、`animationSpeed=1.0`；完整遮挡判定和边缘探测公式仍为 `NOT VERIFIED`，代码中已明确标为 LinuxHub 自适应规则。
  - LinuxHub 实际通过 `GNOME_SHELL_SESSION_MODE=linuxhub-ubuntu-min` / `gnome-shell --mode=linuxhub-ubuntu-min` 启动，因此 `Main.sessionMode.currentMode` 是 `linuxhub-ubuntu-min`，不是通用 `user`。本轮已移除只允许 `user` 的错误限制，避免桌面点击进入空 Stage 在真实 LinuxHub 会话中被整体挡掉。
  - 桌面点击桥接现在要求左键按下与松开都命中 GNOME 背景、按下后移动不超过拖拽阈值，才会切换/进入有意保留的空 Stage；这样不会因为从窗口或其他区域拖拽后在桌面松手而误建空 Stage。
  - 工作区原有 CodeBuddy 未提交改动仍在；本轮只修改台前调度扩展、对应测试和账本，未修改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js`：新增 `autoHideEdgeWidth()`、`autoHideDelayMs()`、`resolveAutoHideDecision()`、`stripTransitionDurationMs()`、`stripVisibilityProgress()`、`stripVisibilityPosition()`、`stripOverlapDistance()`；所有未在逆向文档闭环的公式均带 LinuxHub 自适应说明。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：窗口记录增加独立 `maximized` 字段；Stage 增加 `keepEmpty` 与序列化/反序列化；新增 `showEmptyStage()`，移入窗口后会取消该 Stage 的保留空状态。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：D-Bus 增加 `ShowEmptyStage()`；监听 `size-change`、`in-fullscreen-changed`、`workspace-added`；记录最大化/全屏状态；后台 Stage 窗口最大化或全屏时切换到其所在 Stage；未最小化事件会把 `minimized` 回写为 `false`；快照增加 `keepEmpty`、`empty`、`visibleWindowCount`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：增加自动隐藏边缘探测 actor、面板悬停保持与离开延迟隐藏、显示/隐藏位移和淡入淡出、全屏/锁屏隐藏；增加拖拽按钮轮询、`Escape` 取消和事件丢失保护；增加背景点击进入空 Stage；修正 LinuxHub 会话模式下背景点击被误拦截的问题，并加入按下/松开/移动距离校验。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stylesheet.css`：新增 `.linuxhub-stage-card-empty` 空 Stage 卡片样式。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增自动隐藏判定、边缘宽度、延迟、隐藏位置、遮挡距离、过渡时长/进度、空 Stage 创建复用与序列化、窗口 `maximized/fullscreen/minimized` 独立状态测试。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：新增自动隐藏、拖拽轮询、`Escape`、锁屏、D-Bus、最大化、背景点击及按下/松开保护契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R005`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：17 tests / 17 pass / 0 fail。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务（7 个实际执行）。
  - 检查 debug APK 时间与内容：`app/build/outputs/apk/debug/app-debug.apk` 为本次构建产物；其中 `assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/` 共 8 个扩展文件，且最新 `_desktopPressPoint` / `BUTTON_PRESS` / 背景命中校验已进入 APK。
  - 尚未执行 GNOME 46/GJS 运行时加载、真实 Quick Settings 卡片插入、自动隐藏边缘/遮挡实测、真实窗口 clone、拖拽/桌面点击实测；这些不能在静态单测和 APK 清单检查中冒充已验证。
- 决策/风险：
  - 自动隐藏判定、边缘宽度和 `animationSpeed` 的应用点仍有 LinuxHub 自适应成分，不能报告为 Apple 原始公式已经完整还原。
  - `Main.layoutManager._backgroundGroup` 是 GNOME Shell 私有属性；当前按 GNOME Shell 46 源码接入，仍需实机确认与 DING 桌面图标、右键菜单、多显示器和 overview 的交互。
  - 自动隐藏后继续使用 `hiddenStripPeekWidth=0`；逆向文档未给出 `prolongedMouseEdgeEnterDelayInterval` 默认值，因此本轮没有凭空补该参数。
  - 最大化/全屏提升、锁屏/解锁与空 Stage 已补第一版状态和桥接，但精确 Apple 边界仍未完全闭环；不得把状态跟踪等同于完整体验已经一致。
  - 桌面点击保护中“按下/松开都命中背景且未移动”是 LinuxHub 为使事件语义安全而加的约束，需要在真实桌面图标层验证是否需要进一步放宽或收紧。
- 未完成/阻塞：
  - 尚未实现完整 Stage 切换/打开/关闭/合并/拖拽进出场动画，以及 `pilePerspectiveDistance`、`pileRotation` 和透视矩阵在 actor 上的真实应用。
  - 尚未实现 `stageManagerMinimizationBehavior` 的 `strip/stripBottom/dock` 三种实际分支。
  - 尚未实现完整拖拽幽灵、目标热区、拖拽中预览、跨 Stage 合并反馈、滚轮惯性/物理滚动和 Shift-click 加入当前 Stage。
  - 尚未完成快捷键、Quick Settings 卡片真机插入验证、完整最小化/最大化/全屏/工作区/锁屏边界验收。
  - 尚未更新 `rootfs-gnome-arm64.bin`、`container-assets.*`，未做 `gzip -t`、正式 release 构建或手机验证。
- 下一轮第一动作：先读本账本与 `README.md`，继续只改台前调度：把 `stageManagerMinimizationBehavior` 三种分支和当前缺失的 Stage 切换/合并/拖拽/透视动画落到 actor 层，并补对应纯逻辑测试；仍不碰 rootfs、`container-assets`、手机或其他模块。

## R006 — 2026-12-19

- 状态：DONE
- 本轮目标：把 `stageManagerMinimizationBehavior` 的三种语义、最小化窗口侧栏卡片与恢复、透视/旋转/钟形 hover 适配，以及拖拽 ghost、目标反馈和精确命中落到 GNOME Shell 46 actor 层，并完成纯逻辑、静态契约和 debug APK 验证。
- 已核实事实：
  - Codex 长期目标状态仍为 `ACTIVE`；唯一主线仍是 LinuxHub 台前调度，主规格仍是 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`。
  - 主规格 §R.3 已确认最小化枚举语义：`strip` 进入 strip、`stripBottom` 进入 strip 底部、`dock` 交给 Dock；未给出最小化卡片的精确几何，因此 `resolveMinimizationPlacement()` 的目标映射与最小化卡片尺寸明确标为 LinuxHub 集成布局规则。
  - 主规格已确认透视表（1440×900 `-1475`、1592×982 `-1550`、1728×1117 `-1750`、2560×1440 `-3000`）、`m34 = 1 / perspectiveDistance`、`pileRotation = 75°`、`stripHoverScaleDistance = 16` 和 `stripClickDownScaleDistance = 16`。
  - GNOME Shell 46 / Clutter 公共 API 没有给 actor 直接设置自定义 `m34` 矩阵的接口；本轮把恢复出的 `m34` 保留在纯逻辑描述中，actor 使用单独标记的 22° GNOME 显示倾斜适配，不能报告成 Apple 矩阵已经应用到 Clutter actor。
  - 钟形 hover 的中心卡片缩放沿用已恢复的 `stripHoverScale`，相邻卡片的高斯衰减、透明度变化和 22° 倾斜属于本轮的 GNOME 展示适配，不作为 Apple 原公式已完全还原。
  - 工作区原有 CodeBuddy 未提交改动仍在；本轮只修改台前调度扩展、对应测试和账本，未修改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：新增 `resolveMinimizationPlacement()`，把 `STRIP/STRIP_BOTTOM/DOCK` 映射为 `strip/strip-bottom/dock`，非法值回退 `strip`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js`：新增 `resolveStripPerspective()`、`resolveCardHoverMotion()`、`resolveMinimizedCardMetrics()`；`resolveCardHoverMotion()` 接受 perspective 的 actor 倾斜；`resolveStripPanelHeight()` 支持计入顶部/底部最小化区块高度；全部未闭环公式带 LinuxHub 适配注释。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：D-Bus 增加 `RestoreMinimizedWindow()`；快照把用户最小化窗口从 Stage 预览中移出，增加 `minimizedWindows`、`minimizationPlacement`、`empty/visibleWindowCount/minimizedWindowCount`；`.dock` 分支保持 Mutter 原生最小化；新增 `restoreMinimizedWindow()` 负责 `unminimize()`、状态回写和跨 Stage 聚焦。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：新增顶部/底部最小化卡片区与恢复点击；加入 `resolveCardHoverMotion()` 的邻接钟形缩放/透明度/旋转；加入拖拽 ghost（优先 `paint_to_content()` 静态画布，失败回退 `Clutter.Clone`）、源卡片降透明度、目标卡片高亮、基于 `get_transformed_position()/get_transformed_size()` 的卡片命中、`_endDrag()/Escape` 全量清理；面板高度与目标滚动计入最小化区块。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stylesheet.css`：新增最小化卡片、顶部/底部变体、预览、标签、拖拽 ghost 和落点高亮样式。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增最小化映射、透视/m34/倾斜适配、钟形 hover、最小化卡片几何和带最小化区块的面板高度测试。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：新增最小化、D-Bus 恢复、侧栏区块、hover、透视、拖拽 ghost、目标高亮和 CSS 契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R006`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：21 tests / 21 pass / 0 fail。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务（7 个实际执行）；`StageManagerAssetsTest` 9 tests / 9 pass / 0 fail。
  - 检查 debug APK：`app/build/outputs/apk/debug/app-debug.apk` 为本次构建产物（2026-12-19 02:41:23，1,953,947,096 bytes）；内含 8 个 `linuxhub-stage-manager@linuxhub` 扩展文件，`_dragGhost`、`_stageBox`、`resolveCardHoverMotion`、`paint_to_content()`、最小化/拖拽 CSS 标记均已进入 APK。
  - 尚未执行 GNOME 46/GJS 运行时加载、真实 Quick Settings 卡片插入、真实窗口 clone、最小化/恢复、3D 倾斜、拖拽 ghost/落点、面板滚动和锁屏/全屏状态实测；上述静态验证不能冒充实机验证。
- 决策/风险：
  - `resolvePerspective` 的 `m34` 仅作为纯逻辑描述保留；GNOME actor 使用明确标注的 22° 倾斜适配，后续不得在汇报中写成 Apple 原始透视矩阵已在 Clutter 上生效。
  - 最小化卡片尺寸、顶部/底部区块间距、hover 邻接衰减和拖拽 ghost 外观均为 LinuxHub 展示适配；主规格只确认了最小化目的地语义和若干恢复出的数值。
  - `dock` 行为不生成侧栏最小化卡片，完全保留 Mutter/GNOME Dock 的原生最小化；该分支尚未实机验证。
  - 拖拽 ghost 的 `paint_to_content()` 与回退实时 clone 路径、`Main.uiGroup` 挂载和目标高亮都需要在 GNOME 46 实机上确认内存释放、层叠和输入命中。
- 未完成/阻塞：
  - 尚未实现完整拖拽预览/边缘热区、跨 Stage 合并的精细反馈、滚轮惯性/物理滚动、Shift-click 加入当前 Stage 和键盘快捷键。
  - 尚未完成最大化/全屏/工作区/锁屏的精确 Apple 边界、Quick Settings 卡片真机插入、所有转场曲线与弹簧参数实机校准。
  - 尚未更新 `rootfs-gnome-arm64.bin`、`container-assets.*`，未做 `gzip -t`、正式 release 构建或手机验证。
- 下一轮第一动作：先读本账本与 `README.md`，继续只改台前调度：先补键盘快捷键、Shift-click 加入当前 Stage 与滚轮惯性滚动，再逐项核对最大化/全屏/工作区/锁屏边界；仍不碰 rootfs、`container-assets`、手机、其他模块，不提交、不推送。

## R006-勘误 — 2026-12-19

- 上文 R006“决策/风险”中的函数名 `resolvePerspective` 应为 `resolveStripPerspective`；不改写原条目，特此勘误。

## R007 — 2026-12-19

- 状态：DONE（代码、静态契约与本地打包验证完成；GNOME 46 真机未验证）
- 本轮目标：补齐台前调度的 Stage 循环、窗口循环、全局快捷键、Shift-click 合并当前 Stage、滚轮物理惯性，并核对最大化、全屏、工作区和锁屏边界。
- 已核实事实：
  - 主规格已确认 5 个键盘动作名：`ToggleStageManager`、`StageManagerFrontmostAppCycleForward/Backward`、`StageManagerGlobalCycleForward/Backward`；Apple 的默认真实键位标为 `NOT VERIFIED`，不能把本轮默认键位写成 Apple 原值。
  - 主规格确认 `enableShiftClickToAddToSet` 偏好存在，但未恢复逐窗口精确操作；本轮把它实现为：Shift-click 后台 Stage 时，将该 Stage 全部窗口并入当前 Stage；目标就是当前 Stage 时不操作；当前无 Stage 时回退普通切换。该语义标记为 LinuxHub 规则，不是 Apple 已证实行为。
  - 主规格未给出滚轮惯性的精确 Apple 阻尼公式；本轮使用第二参考的 16 ms 物理帧和 0.82 每帧摩擦作为 LinuxHub 适配参数，并明确不把它当成 Apple 常量。
  - 边界核对结果（代码事实）：`_onWindowSizeChange()` 会在活动工作区后台窗口最大化/全屏时切到其 Stage，`_syncWindowFlagsFor()` 只更新状态不改变 Stage 归属；`_onDisplayFullscreenChanged()` 会同步 flags/通知；工作区通过 `active-workspace-changed`、`workspace-added`、`workspace-removed` 维护独立 Stage 状态；侧栏通过 `Main.sessionMode`、`_isFullscreen()`、`_isLocked()` 在锁屏/全屏时清理并在恢复时重建。
  - 反向验证缺口：以上边界只有静态代码与纯逻辑测试证据，尚未在 GNOME Shell 46/GJS 实机确认实际信号顺序、最大化提升、退出全屏后的恢复、工作区移动窗口和锁屏解锁恢复。
  - 工作区原有 CodeBuddy 未提交改动仍在；本轮只修改台前调度扩展、对应测试和账本，未修改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：`resolveCycleIndex()` 增加有限数校验；新增 `cycleWindow(currentWindowID, direction)`，在当前 Stage 的可见非最小化窗口间循环并处理空集合、越界回退和单窗口。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js`：新增 `resolveScrollMomentum()` 与 16 ms、0.82 摩擦、最小速度、最大速度、输入混合等明确标记为 LinuxHub 适配的滚轮参数。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：新增 `cycleStage()`、`cycleWindow()` 及 Controller 包装；Stage 循环切换到目标 Stage，窗口循环只选当前 Stage 的可见实时窗口并调用 `activate()` 聚焦，避免把引擎最小化或用户最小化窗口当作循环目标。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/extension.js`：接入 `this.getSettings()`，用 `Main.wm.addKeybinding()` / `removeKeybinding()` 注册并清理 5 个快捷键：`toggle-stage-manager`、`cycle-stage-forward/backward`、`cycle-window-forward/backward`；模式为 `Shell.ActionMode.NORMAL | OVERVIEW`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/metadata.json`：增加 `settings-schema`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/schemas/org.gnome.shell.extensions.linuxhub-stage-manager.gschema.xml` 与 `schemas/gschemas.compiled`：新增 5 个字符串数组键；默认键位临时设为 `<Super><Alt>s`、`<Super><Alt>Page_Down/Page_Up`、`<Super><Alt>Down/Up`，避开 GNOME 46 已占用的 `<Super><Alt>Left/Right` 工作区切换。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：`_onCardPress()` 读取 SHIFT 修饰位，Shift-click 优先于拖拽并调用 `_handleShiftClickStage()`；新增 `_scrollMomentumId/_scrollVelocity`、`_startScrollMomentum()`、`_stepScrollMomentum()`、`_cancelScrollMomentum()`，滚轮输入改走 16 ms 惯性衰减并在重建、隐藏、按下卡片、停止和禁用时清理。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增循环索引、Stage 循环、窗口循环跳过最小化、滚动惯性边界与衰减测试；扩展最大化/全屏不改 Stage 归属断言。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：扩展必要资源清单为 10 个扩展文件，并增加快捷键/schema/Shift-click/惯性/边界信号静态契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R007`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：25 tests / 25 pass / 0 fail。
  - `glib-compile-schemas --strict .../schemas`：通过；使用 `gsettings list-keys` 验证 5 个键存在，`cycle-stage-forward` 读出 `['<Super><Alt>Page_Down']`。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`；最终测试报告 `StageManagerAssetsTest` 10 tests / 0 failures / 0 errors。
  - 检查 debug APK：`app/build/outputs/apk/debug/app-debug.apk`（2026-12-19 02:58:26，1,953,941,925 bytes）内含 `linuxhub-stage-manager@linuxhub/` 共 10 个文件，包含 `schemas/gschemas.compiled` 与 schema XML。
  - 尚未执行 GNOME 46/GJS 运行时加载、真实快捷键抓取、Shift-click 合并、滚轮惯性、最大化/全屏/工作区/锁屏边界实测；静态验证不能冒充实机验证。
- 决策/风险：
  - 快捷键默认值是 LinuxHub 临时默认，不是 Apple 已验证默认值；后续获得真实键位或用户指定键位时只改 schema 默认值，不改变动作语义。
  - Stage 循环的环绕和不合法索引回退是 LinuxHub 规则；窗口循环暂按当前 Stage 的可见非最小化窗口实现，未能用逆向资料证明 Apple “frontmost app” 在混合 Stage 中的精确窗口集合。
  - Shift-click 整 Stage 合并和滚轮惯性参数均为 LinuxHub 适配，不能写成 Apple 已还原机制；实机需确认不会与拖拽、Dock、Tiling Assistant 或滚轮手势冲突。
  - schema 由本机 GLib 2.88.3 编译；GNOME 46 客户机运行时（GLib 2.80 级别）尚未实机验证 `getSettings()` 加载该本地 `gschemas.compiled`，如果加载失败只处理 schema 兼容，不能退回运行时写配置。
- 未完成/阻塞：
  - 仍需 GNOME Shell 46 实机/无头 GJS 运行验证快捷键抓取、窗口 `activate()`、Shift-click 事件状态、滚动物理和边界信号链。
  - 主规格尚未完整落地的交互/状态细节仍需继续对照补齐；本轮未更新 `rootfs-gnome-arm64.bin`、`container-assets.*`，未做 release 构建或手机验证。
- 下一轮第一动作：先读本账本与 `README.md`，在不触碰其他模块和手机的前提下继续按主规格核对 R007 未实机验证项与剩余状态机/输入/动画缺口；先解决 schema 在 GNOME 46 客户机的加载兼容风险，再继续实现下一批明确缺口。

## R008 — 2026-12-19

- 状态：DONE（代码、GLib 2.80 schema 读取、静态契约、Node/Gradle 和 Debug APK 验证完成；GNOME 46 实机/GJS 运行未验证）
- 本轮目标：先闭环 R007 留下的本地 schema 兼容风险，再补主规格已恢复的 0.2 秒线性转场与拖拽落定/取消动画，保持只做台前调度。
- 已核实事实：
  - 镜像 `app/src/main/assets/offline/rootfs-gnome-arm64.bin` 内是 `libglib-2.0.so.0.8000.0`（GLib 2.80 级别）；当前 `schemas/gschemas.compiled` 由本机 GLib 2.88.3 生成。
  - 在 Ubuntu 24.04 的 GLib 2.80 环境用 `gsettings --schemadir` 实测当前扩展 schema：`org.gnome.shell.extensions.linuxhub-stage-manager` 可见，5 个键全部可读，`cycle-stage-forward` 读到 `['<Super><Alt>Page_Down']`。因此当前本地 `gschemas.compiled` 可被 GLib 2.80 读取，不需要改为运行时写配置。
  - 逆向主规格 §CP/§DT 已确认：基础时长 `0.2s`，`progress = clamp(elapsed × (duration / 0.2), 0, duration)`，值按 `current + (target - current) × progress` 线性插值；没有额外 ease 曲线。
  - 翻译规则（`initial/noop/switch/reorder/merge/close/open/content`）和卡片起始参数是 LinuxHub 的 GNOME actor 集成规则；主规格没有恢复到每个事件的单独曲线/位移表，不能写成 Apple 原公式。
  - 工作区原有未提交 CodeBuddy 等改动仍在；本轮只改台前调度扩展、对应测试与账本，未改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js`：新增 `STAGE_SNAPSHOT_TRANSITION`、`classifyStageSnapshotTransition()`、`resolveStageCardTransitions()`；识别初始、无变化、切换、重排、合并、关闭、打开和内容变化，并计算每张卡片的起始竖向偏移、缩放、透明度和 200ms/speed 时长。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：接入卡片转场计划；`_animateBuiltCards(transition, animateMinimized)` 用 `Clutter.AnimationMode.LINEAR` 让既有卡片从旧槽位滑到新槽位，新卡淡入，合并目标收缩，当前 Stage 变化做短强调；最小化卡只在自身集合变化或面板重建时入场。拖拽落定新增 `_landingForCard()`、`_startDragSettle()`、`_finishDragSettle()`、`_cancelDragSettle()`、`_cancelDragAnimated()`：拖到另一张卡时 ghost 滑向目标槽位、拖出面板时滑向当前 Stage、`Escape` 时滑回原卡，动画期间通过 `_dragSettle` 延迟重建，完成后清理并触发一次重建；期间忽略新的卡片按压，失败/超时用 GLib 定时器兜底。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增快照转场分类、0.2 秒时长、切换强调、重排位移、打开/关闭/合并/内容变化和面板重建入场测试。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：新增转场函数、拖拽落定、ghost 落点、`onComplete` 和侧栏接入契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R008`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --input-type=module --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：26 tests / 26 pass / 0 fail。
  - GLib 2.80 兼容性：Ubuntu 24.04 one-off 容器中安装 `libglib2.0-bin` 后执行 `/usr/bin/gsettings --schemadir /schema list-schemas`、`list-keys` 和默认值读取：通过。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务（13 个实际执行）；`StageManagerAssetsTest` 10 tests / 0 failures / 0 errors。
  - 检查 debug APK：`app/build/outputs/apk/debug/app-debug.apk`（2026-12-19 03:14:42，1,953,954,479 bytes）内含扩展 10 个文件；APK 内 `stage-layout.js` / `stage-sidebar.js` 已包含 `STAGE_SNAPSHOT_TRANSITION`、`resolveStageCardTransitions`、`_startDragSettle`、`onComplete`。
  - 尚未执行 GNOME Shell 46 真实扩展加载、GJS actor `ease({x,y,...})` 运行、拖拽落定视觉、跨 Stage 转场视觉、真实窗口最小化/全屏/工作区/锁屏信号、快设置卡片插入和真实快捷键抓取；静态验证不能冒充实机验证。
- 决策/风险：
  - 继续使用扩展本地 `schemas/gschemas.compiled`；不改为应用运行时写 `dconf`/配置，避免破坏权限与离线环境。
  - `resolveStageCardTransitions()` 的合并识别依赖被删除 Stage 的窗口 ID 出现在目标 Stage；空 Stage 合并与普通关闭在纯快照上不可区分，会按关闭处理，后续若需精确区分再引入显式 action hint，不能把它当成 Apple 已验证规则。
  - 拖拽落定用 200ms 线性 ghost 动画并延迟一次重建；GNOME 46 上需确认 `Clutter.Actor.ease({x,y,...})`、`onComplete`、`get_transformed_position()` 在滚动条和非 1x 缩放下都符合预期。
  - 本轮没有改镜像或 release 包，也没有把扩展复制进 `rootfs-gnome-arm64.bin`；最终集成仍待台前调度核心闭环后统一做。
- 未完成/阻塞：
  - 仍需 GNOME Shell 46/GJS 实机和日志验证完整交互、动画和边界信号链。
  - 最大化提升/恢复、全屏进入退出、工作区移动窗口、锁屏解锁后显示、Quick Settings 卡片插入/真实 D-Bus 开关仍缺实机证据。
  - 主规格里的完整 Stage 状态机与窗口生命周期边界尚未全部覆盖到可宣布完成；最终 rootfs/container-assets、镜像完整性校验和 release 构建尚未做。
- 下一轮第一动作：先读本账本和 `README.md`；在不触碰其他模块与手机的前提下，优先用 GNOME Shell 46 源码/无头 GJS 可行性检查验证本轮 `ease`、schema 加载和转场路径，再继续补主规格剩余的窗口生命周期/输入边界。

## R009 — 2026-12-19

- 状态：DONE（代码、GNOME 46 GI 核对、GJS 运行时模拟、Node/Gradle 和 Debug APK 验证完成；真实 GNOME Shell 46 锁屏/解锁与视觉未验证）
- 本轮目标：按 GNOME Shell 46 真实源码与 GI 类型核对台前调度运行链，修掉已确认的锁屏状态丢失和 sticky 窗口筛选缺口；不扩大范围。
- 已核实事实：
  - GNOME Shell 46 `ui/sessionMode.js` 的 `unlock-dialog` 会话模式设置 `isLocked: true`；扩展元数据默认只支持 `user` 会话，`extensionSystem.js` 会在锁屏时禁用不支持当前模式的扩展，并在解锁后对同一个扩展实例重新调用 `enable()`。
  - 旧版 `disable()` 会恢复引擎最小化的所有窗口，同时清空 `_workspaces` / `_windowsByID`；解锁重新 `enable()` 时只能从当前可见窗口重新建 Stage，因此 Stage 分组和当前 Stage 会在每次锁屏后丢失。这是代码路径事实，已用 GJS 模拟复现并在本轮修正。
  - Ubuntu 24.04 容器内用 GJS 1.80.2、`gir1.2-mutter-14` 46.2、`gnome-shell` 46.0 核对 GI：`Meta.Window` 的 `get_maximized`、`is_fullscreen`、`is_on_all_workspaces`、`is_always_on_all_workspaces`、`is_attached_dialog`、`get_compositor_private`、`get_workspace`、`get_user_time`、`minimize`、`unminimize`、`activate` 以及 `minimized` / `skip_taskbar` 属性均存在。
  - 同一 GI 核对确认：`Meta.Workspace` 有 `list_windows()` / `index()`，`Meta.WorkspaceManager` 有 active/n_workspaces/get_workspace_by_index 方法，`Shell.ActionMode.NORMAL=1` / `OVERVIEW=2`，`Clutter.AnimationMode.LINEAR=1`，`St.PolicyType.EXTERNAL=3`，GNOME 46 的 `St.BoxLayout` 提供 `vertical` 而非 `orientation`（当前代码已有该回退）。
  - GNOME Shell 46 源码确认 `global.window_manager` 的 `map` / `destroy` / `minimize` / `unminimize` / `size-change` 信号、`Meta.WorkspaceManager` 的 `active-workspace-changed` / `workspace-added` / `workspace-removed`、`Meta.Display` 的 `focus-window` / `in-fullscreen-changed` 均真实存在；`Clutter.Actor.ease` 由 `ui/environment.js` 提供，`paint_to_content(null)` 由 GNOME Shell 46 自身在 `windowMenu.js` / `screenshot.js` / `layout.js` 中直接使用。
  - 旧版 `isManagedWindow()` 只排除了 `is_always_on_all_workspaces()`，没有排除用户手动设为所有工作区可见的 `is_on_all_workspaces()` 窗口；这类窗口不应被收进某一个 Stage。
  - 工作区原有 CodeBuddy 等未提交改动仍在；本轮只修改台前调度扩展、对应测试和本账本，未修改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：新增 `STAGE_LOCK_STATE_VERSION`、`createStageManagerLockState()`、`stageManagerLockStateMap()`、`restoreStageManagerCore()`；锁屏状态保存时做 JSON 纯数据化，解锁时按当前离线窗口剪枝、刷新元数据、保留 Stage 分组/顺序/当前选择和空 Stage，并让锁屏期间新出现的窗口按正常分组规则加入且不抢走已保存的当前 Stage。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：`isManagedWindow()` 同时过滤 `is_on_all_workspaces()` 和 `is_always_on_all_workspaces()`；新增 `_pendingRestore`、`_workspaceIndex()`、`_workspaceWindows()`、`exportState()`；`enable(restoredState)` 在活动工作区和后续切换到的其他工作区惰性恢复；`disable()` 清空前仍保留导出给扩展层的状态。`StageManagerController` 增加 `start(restoredState)` 和 `exportState()`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/extension.js`：锁屏 `disable()` 在停止 controller 前导出纯状态，非锁屏禁用不保留；解锁 `enable()` 把保存状态传给新的 controller。没有把扩展声明为在 `unlock-dialog` 运行，也没有在锁屏上显示侧栏。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增锁屏状态保留/剪枝/新窗口加入/当前 Stage 恢复和损坏状态拒绝测试。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：新增锁屏状态导出/恢复、sticky 窗口过滤和“不在 unlock-dialog 运行”的静态契约测试。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R009`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：28 tests / 28 pass / 0 fail。
  - Ubuntu 24.04 容器 GJS 1.80.2 + Mutter 46.2 GI 核对脚本：窗口方法 / 属性、工作区和窗口管理器方法、Clutter 几何方法缺失项均为 0，枚举值读取正常。
  - GJS 1.80.2 导入并执行 `stage-core.js` / `stage-runtime.js`：纯恢复 smoke 通过；用模拟 `global.window_manager` / `display` / `workspace_manager` 和 4 个模拟窗口（含 2 个 Firefox、1 个 Files、1 个用户 sticky 窗口）走完 enable → switchStage → exportState → disable → enable(saved) → 再导出/禁用：2 个 Stage、当前 Stage 保留、后台窗口重新最小化、sticky 窗口未被收进 Stage；这是 GJS/GI 模拟，不是真实 GNOME Shell 46 桌面运行。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：第一次因测试字符串与实际可选链不符失败（1 failure），修正断言后 `BUILD SUCCESSFUL`；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors。
  - `app/build/outputs/apk/debug/app-debug.apk`：2026-12-19 03:31:45，1,953,964,464 bytes；内含扩展 10 个文件，`stage-core.js` / `extension.js` / `stage-runtime.js` 已确认包含锁屏状态与 sticky 过滤代码。
- 决策/风险：
  - 不把 `"session-modes": ["unlock-dialog"]` 加进扩展元数据；锁屏时保持扩展禁用，依靠同一扩展实例内的纯锁屏状态恢复，避免侧栏出现在锁屏上或保留 GObject。
  - 锁屏分组状态目前只保存在扩展实例内存中，GNOME Shell 进程重启后仍会丢失；若主规格要求跨 Shell 重启持久化，需要单独设计磁盘状态与窗口/工作区稳定性校验，不能把本轮内存恢复当成持久化已完成。
  - GJS 模拟验证的是运行时代码路径和模拟窗口接口，不替代真实 GNOME Shell 46 的锁屏/解锁、窗口实际最小化动画、Quick Settings 插入、Clutter actor 视觉和输入验证。
  - 本轮未更新 rootfs 镜像、`container-assets.*` 或 release 包，也未操作手机。
- 未完成/阻塞：
  - 真实 GNOME Shell 46 桌面中的锁屏/解锁保留、最大化/取消最大化、全屏进入退出、工作区移动、关闭最后窗口、空 Stage、Quick Settings 卡片插入和真实快捷键仍缺实机验证。
  - 主规格中仍待继续补齐/核对的交互包括：完整 Stage 切换/打开/关闭/合并动画的可见验收、侧栏卡片真实视觉和输入冲突、以及跨 Shell 生命周期持久化。
  - 最终集成到 `rootfs-gnome-arm64.bin`、必要的 `container-assets.manifest` / `container-assets.tar` 同步、镜像完整性和 release 构建尚未做。
- 下一轮第一动作：先读本账本与 `README.md`；在不触碰其他模块和手机的前提下，优先寻找可用的 GNOME Shell 46 实机/无头验证路径验证本轮锁屏恢复，或继续按主逆向规格补齐仍缺的窗口生命周期与状态机边界，并保持每轮追加账本。

## R010 — 2026-12-19

- 状态：DONE（真实 GNOME Shell 46 无头集成的主要窗口生命周期链路已通过；真机/真实 GPU、锁屏解锁、完整视觉与输入仍未验收）
- 本轮目标：用真实 GNOME Shell 46 无头会话验证运行时窗口分组、Stage 切换、最小化恢复、最大化、关闭和工作区隔离，修掉先开窗口再启用/运行时新开窗口与 `seed()` 不一致的问题；不扩大范围。
- 已核实事实（FACT）：
  - 在 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 中启动了真实 `gnome-shell 46.0` + `mutter 46.2` 的 `--wayland --headless --no-x11 --virtual-monitor 1024x768` 会话；测试使用临时系统 D-Bus、临时移开 `/run/systemd/seats`、GJS/GTK 测试窗口和容器内临时 D-Bus 诊断方法，未把测试探针或诊断方法写入仓库。
  - R010 初次实跑复现了核心错误：先启用扩展，再打开 2 个 Firefox 窗口和 1 个 Files 窗口时，3 个窗口全部被分进同一个 `stage-1`。原因是 `StageManagerCore._chooseStageForWindow()` 在 `ALL_WINDOWS` 下把新应用直接并入当前 Stage，和 `seed()` 的按应用分组不一致。
  - 同次实跑确认 `Shell.WindowTracker` 对没有 `.desktop` 的测试应用返回 `window:1` / `window:3`，该进程内 ID 遮住了真实 `gtk_application_id`，导致无法还原真实应用身份。
  - 修正后同一真实 GNOME Shell 46 会话中：Firefox-1 和 Firefox-2 进入同一 Stage，Files-1 进入独立 Stage，共 2 个 Stage；窗口记录的 `appId` 为 `org.example.Firefox` / `org.example.Files`，不再是 `window:N`。
  - 真实会话中已通过：从 Files Stage 切到 Firefox Stage、`CycleStage(+1)` 再切回、关闭台前调度后全部后台窗口恢复到 Mutter、重新开启后恢复当前 Stage 并按 Stage 重新最小化后台窗口。
  - 扩展后的真实生命周期测试已通过：最大化后台 Firefox 窗口会将其 Stage 带到前台并恢复该 Stage 窗口；取消最大化不改变当前 Stage；当前 Firefox 窗口用户最小化后进入 `minimizedWindows` 最小化列表，`RestoreMinimizedWindow()` 可将其放回当前 Stage；关闭当前 Files Stage 的唯一窗口后，自动选择剩余的 Firefox Stage 并恢复 Firefox 窗口。
  - 真实 GNOME Shell 46 工作区测试已通过：workspace 0 保留 Firefox/Files 两个 Stage；切到 workspace 1 后打开 2 个 Terminal 窗口形成独立的 1 个 Stage；在 0 → 1 → 0 → 1 → 0 往返后两边 Stage 和当前选择均保留，窗口最小化状态按各自工作区恢复。
  - Quick Settings 真实 Shell 节点探测确认：`台前调度` 位于 `Dark Style` 后一位（`darkIndex=12`、`stageIndex=13`），与暗色模式卡片同父节点；标题为 `台前调度`，副标题为 `已开启`，`checked=true`，扩展已启用。Shell 截图已生成并检查；该临时无头容器 `fc-list :lang=zh` 为 0，因此截图中的中文显示为缺字方块，属于验证容器缺 CJK 字体，不是卡片文本 API 丢失。
  - 工作区原有 CodeBuddy/终端等未提交改动仍在；本轮只修改台前调度扩展、对应测试和本账本，未修改音频、终端、CodeBuddy、HuskWin、KDE、rootfs、`container-assets` 或 release APK，未操作手机，未提交、未推送。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：`_chooseStageForWindow()` 增加 `activate` 传递与 `isCurrent: createStage && activate`；`addWindow()` 把 `{activate}` 传给分组选择。`ALL_WINDOWS` 下同应用复用当前/已有 Stage，从未见过的新应用创建独立 Stage；`activate:false`（后台恢复/工作区 reconciliation）不再提前抢走 `currentStageID`。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：`windowAppId()` 先跳过 `Shell.WindowTracker` 的进程内 `window:N` ID，再依次尝试 `get_gtk_application_id()`、`get_wm_class()`，最后才回退到 tracker 的 `window:N`。
  - `app/src/test/js/stage-manager-core.test.mjs`：锁屏恢复测试更新为锁屏期间新应用创建独立 Stage、保留 Files 当前选择、关闭窗口被剪枝、更新后的窗口元数据生效；总数改为 3 个 Stage。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：增加 `window:N` tracker ID 过滤与 `get_gtk_application_id` 的静态契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R010`。
- 验证结果：
  - 扩展目录 6 个 JS 文件逐一执行 `node --check`：全部通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：28 tests / 28 pass / 0 fail（修正前为 27/28，失败点是锁屏恢复新应用提前改写当前 Stage，已由 `activate` 修复而不是放宽断言）。
  - 真实 GNOME Shell 46 无头集成（`/tmp` 内临时诊断方法，不进入仓库）：首次和扩展两轮均通过；最终结果为 `R010_FULL_INTEGRATION PASS`，覆盖动态分组、应用身份、后台最小化、最大化/取消最大化、用户最小化/恢复、Stage 切换、工作区隔离、关闭最后窗口后的当前 Stage 回退。
  - 真实 GNOME Shell 46 Quick Settings 探针：`adjacentToDarkMode=true`、`sameParentAsDarkMode=true`、`stageTitle=台前调度`、`stageSubtitle=已开启`、`stageChecked=true`、`extensionEnabled=true`；截图 `/tmp/lh-quick-settings-r010-latest.png`（本机临时副本，不入仓库）。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务 / 7 个实际执行；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors。
  - `app/build/outputs/apk/debug/app-debug.apk`：2026-12-19 03:50:45，1,953,964,681 bytes；解包确认包含 `activate = true`、`createStage && activate`、`trackerId.startsWith('window:')` 和 `get_gtk_application_id`。
- 决策/风险：
  - `ALL_WINDOWS` 的运行时规则固定为“同应用同一 Stage、未见应用新建 Stage、恢复时的后台新增不得抢当前选择”，以 `seed()` 和锁屏恢复的一致性为准；不能再用“全部塞进当前 Stage”作为临时简化。
  - `windowAppId()` 的 `window:` 回退保留为最后兜底，但不优先于 `get_gtk_application_id()` / `get_wm_class()`；这修的是测试与无 `.desktop` 应用的识别，不是替真实应用伪造分组。
  - 真实 Shell 46 也接受了最大化/取消最大化、用户最小化/恢复和工作区切换的当前状态机路径；仍不等于手机 GNOME 桌面、真实 GPU、真实指针/触摸和真实锁屏/解码器的验收。
  - 侧栏视觉与动画、拖拽 ghost/落点、完整快捷键循环、空 Stage/合并/移窗、全屏进入退出、锁屏解锁和跨 Shell 重启持久化仍未完成实机验收；本轮不把无头集成写成最终完成。
  - 临时无头容器没有 CJK 字体，截图只证明卡片节点与位置在真实 Shell 中存在；中文实际排版必须在 LinuxHub rootfs/真机字体环境复核。
- 未完成/阻塞：
  - 真实设备上的 Quick Settings 卡片点击开关、侧栏卡片真实鼠标/触摸、长按/拖拽合并与排序、Clutter clone 3D 透视/动画帧率、锁屏/解锁、全屏和工作区动态增删仍需验证。
  - 主规格余下的窗口生命周期边界（空 Stage 打开/复用、Stage 合并/移窗/重排、窗口循环和完整快捷键）需要用同一套真实 GNOME Shell 46 测试补齐。
  - 最终接入 `rootfs-gnome-arm64.bin`、`container-assets.*`、镜像完整性校验和 release 构建尚未做。
- 下一轮第一动作：先读本账本与 `README.md`；只做台前调度，优先在同一真实 GNOME Shell 46 无头环境补齐空 Stage、合并/移窗/重排、窗口循环与全屏边界，再根据结果推进侧栏/动画的真实 actor 验证；不提交、不推送、不操作手机。

## R011 — 2026-12-19

- 状态：DONE（真实 GNOME Shell 46 无头会话补齐窗口生命周期边界验证；生产代码无需修改；空 Stage 新开应用的精确语义仍为 UNKNOWN）
- 本轮目标：在同一真实 GNOME Shell 46 无头环境验证 `CycleWindow`、`ReorderStage`、空 Stage 创建/复用、`MoveWindowToStage`、`MergeStages`、全屏进入/退出和后台恢复，不扩大范围到侧栏视觉与镜像集成。
- 已核实事实（FACT）：
  - 在 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 中继续用真实 `gnome-shell 46.0` + `mutter 46.2` headless Wayland 会话；临时 D-Bus 诊断方法只在容器内，不进入仓库。
  - 3 个应用窗口组（2 个 Firefox、1 个 Files、1 个 Editor）在真实 Shell 中形成 3 个独立 Stage；`SwitchStage()` 可切到 Firefox Stage。
  - `CycleWindow(+1)` 在 Firefox Stage 的两个窗口间依次切换并回到原窗口；实际 `global.display.focus_window` 与返回的 `windowID` 一致，说明焦点交接不是仅改状态。
  - `ReorderStage(ff_stage, 2)` 只改变 Stage 顺序，所有 Stage 恰好保留一次，`currentStageID` 不变。
  - `ShowEmptyStage()` 首次创建并选中一个 `keepEmpty=true` 空 Stage，所有应用窗口被引擎最小化；第二次调用复用原空 Stage，不新增 Stage。
  - 当前空 Stage 为 active 时新开 1 个 Terminal，运行时会保留空 Stage，并为 Terminal 新建一个独立 Stage（`stage-5`）。这是当前实现的事实，不把它静默当成 Apple 已验证行为；主逆向资料只有 `EmptyStageOverride` / `windowProposalEmptyStage` / `windowProposalEmptyStage` 相关符号，未给出“新开应用是否应填入空 Stage”的确定规则。
  - `MoveWindowToStage(terminal_id, empty_stage)` 会把 Terminal 从新建的单窗口 Stage 移到空 Stage，删除旧 Stage，清掉 `keepEmpty`，并把移动后的 Stage 设为当前、恢复 Terminal 可见。
  - `MergeStages(empty_stage, ff_stage)` 可把 Terminal Stage 合并到 Firefox Stage，窗口不丢，当前 Stage 切到目标 Stage；背景 Editor Stage 合并进当前 Files Stage 时，Editor 窗口从引擎最小化状态恢复并进入当前 Stage。
  - `MoveWindowToStage(Firefox-1, files_stage)` 会保持 3 个 Stage，Firefox-1 加入 Files Stage，原 Firefox Stage 保留 Firefox-2 和 Terminal，当前 Stage 切到 Files Stage，后台窗口按 Meta 状态最小化。
  - `MakeFullscreenWindow(Files-1)` 后快照保持当前 Stage 和成员关系；切换到另一个 Stage 时 fullscreen 窗口可被引擎最小化，切回后恢复可见且 `fullscreen=true`；`UnmakeFullscreenWindow(Files-1)` 后 `fullscreen=false`，当前 Stage 不变。
  - 工作区原有未提交改动仍在；本轮只追加本账本，没有修改生产代码、镜像、`container-assets`、release APK 或手机，未提交、未推送。
- 本轮改动：
  - 无生产代码改动；`docs/stage-manager/LEDGER.md` 追加本账目 `R011`。真实 Shell 的验证探针仍全部留在 `/tmp` 和测试容器，不进入仓库。
- 验证结果：
  - 真实 GNOME Shell 46 无头集成脚本最终输出 `R011_INTEGRATION PASS`；覆盖 3 个初始 Stage、窗口循环与焦点回环、Stage 重排、空 Stage 创建/复用、空 Stage 新开 Terminal 行为、移窗入空 Stage、两次合并、全屏进入/切换/恢复/退出。
  - 本轮未改生产代码，未重复跑 Gradle；R010 已确认当前代码的 Node 28/28、`StageManagerAssetsTest` 11/11 与 Debug APK 构建通过，本轮只新增真实 Shell 证据和账本。
- 决策/风险：
  - 不趁本轮擅自修改“空 Stage 新开应用”行为；这是主逆向规格未确定的产品语义，先记录 FACT/UNKNOWN，后续要么从已有反汇编证据继续确认 `StageManagerWindowDestinationComponent` / `windowProposalEmptyStage` 的规则，要么在真实 macOS 对照后再改。
  - 全屏窗口被切到后台时，当前真实 GNOME Shell 路径会保留 `fullscreen` 窗口状态并在切回时恢复；这证明当前生命周期链路可运行，不等于 Apple 的全屏转场时序/侧栏隐藏细节已一致。
  - 以上仍是 headless/QEMU 软件渲染容器，同一环境没有 CJK 字体；真实 GPU、真实鼠标/触摸、侧栏 actor 视觉、拖拽/动画帧率、锁屏解锁和手机 GNOME 桌面仍未验证。
- 未完成/阻塞：
  - 侧栏 actor 是否真实挂载、卡片/缩略图布局和 `Clutter.Clone` 外观、长按/拖拽 ghost/落点、滚轮/自动隐藏、快捷键真实抓取、锁屏/解锁和跨 Shell 重启持久化仍需验证。
  - 空 Stage 新开应用语义未定；需要从逆向资料进一步确认或在真实 macOS 上对照，当前实现不得被当作最终兼容结论。
  - 最终接入 `rootfs-gnome-arm64.bin`、`container-assets.*`、镜像完整性校验和 release 构建尚未做。
- 下一轮第一动作：先读本账本与 `README.md`；只做台前调度，优先验证真实 GNOME Shell 46 中 `stage-sidebar.js` 的 panel/card/clone actor 是否真实创建、屏幕位置/尺寸和最小化卡片是否可见，再决定是否修真实 actor 层问题；不提交、不推送、不操作手机。

## R012 — 2026-12-19

- 状态：DONE（真实 GNOME Shell 46 无头侧栏 actor、缩略图、最小化卡片和恢复链路已验证；最终视觉与真实桌面输入仍未验收）
- 本轮目标：在真实 GNOME Shell 46 无头会话中验证 `stage-sidebar.js` 的 panel/card/clone/minimized actor 是否真实创建、定位、可见；发现真实运行时问题则只修台前调度代码并做回归。
- 已核实事实（FACT）：
  - 在 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 中继续使用真实 `gnome-shell 46.0` + `mutter 46.2`、`1024x768` 虚拟监视器、headless Wayland；测试探针和诊断 D-Bus 方法只在 `/tmp` 与容器内，未进入仓库。
  - 侧栏是真实的 `St_Widget` actor，style class 为 `linuxhub-stage-strip`，初始 `visible=true`、`mapped=true`、`opacity=255`，位于屏幕 `x=3, y=189, width=150, height=390`。
  - 3 张 Stage 卡片均为 mapped、visible、非零尺寸且位于侧栏 bounds 内；任意时刻恰好 1 张带 `linuxhub-stage-card-current`，`SwitchStage` 后当前卡片 class 与 `stageID` 正确跟随。
  - 真实 actor 树中存在 4 个 `Clutter.Clone`，其 source 为 `unknown_MetaWindowActorWayland`，source 尺寸约 `472x389`；另有 3 个 `imageContents` 预览内容，说明缩略图不是只存在于纯逻辑状态中。
  - 用户最小化 `Firefox-1` 后，侧栏出现真实的 `linuxhub-stage-minimized-card-strip`：`mapped=true`、`visible=true`、尺寸 `111x60`、绑定真实 window id，并带 `Firefox-1` 标签和实时预览 clone；侧栏高度从 `390` 增长到 `470`。`RestoreMinimizedWindow` 后卡片消失、高度恢复，3 张 Stage 卡片与当前选中保持不变。
  - 初次实跑暴露了一个生产 bug：`Firefox-1` 的 Mutter 状态已变为 `minimized=true`，但 runtime 快照的 `minimizedWindows` 仍为 `[]`。容器内只读诊断确认 `_expectMinimize` 中残留了已被引擎最小化并在切换后恢复的窗口；之后用户真正最小化时，`global.window_manager` 的 `minimize` 信号被误当成引擎动作吞掉。旧实现把 `_minimizedByEngine` 与两套易过期的 `_expectMinimize` / `_expectUnminimize` 并行维护，信号缺失或重排后会失配。
  - 修正后重新从仓库文件构建测试扩展，真实 R012 集成输出 `R012_INTEGRATION PASS`；同时回归 `R010_FULL_INTEGRATION PASS` 与 `R011_INTEGRATION PASS`。
  - 已把无头会话截图复制到本机 `/tmp/lh-r012-sidebar.png` 和 `/tmp/lh-r012-minimized.png` 并查看。截图证明 panel、3 张 Stage 卡片和出现最小化卡片后的第 4 个项目真实渲染；但无头容器有系统通知、空白测试窗口和软件渲染，不能作为最终视觉质量验收。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：删除 `_expectMinimize` 与 `_expectUnminimize` 两套过期预期集合；用 `_minimizedByEngine` 作为引擎最小化归属，并在 `_onWindowMinimize` / `_onWindowUnminimize` 里结合 `win.minimized` 实际状态区分引擎动作与用户动作；`restoreMinimizedWindow()`、`_minimizeByEngine()`、`_unminimizeByEngine()` 不再维护容易失配的预期标记。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R012`。
  - 未改动 rootfs、`container-assets.*`、release、手机、音频、终端、CodeBuddy、HuskWin 或其他现有未提交改动；未提交、未推送。
- 验证结果：
  - 真实 GNOME Shell 46 无头 R012：`R012_INTEGRATION PASS`，覆盖真实侧栏 panel、三张卡片几何与当前态跟踪、真实 `Clutter.Clone`、用户最小化卡片、窗口 id/标签/预览、恢复与高度回退。
  - 回归真实 GNOME Shell 46 无头 R010 full：`R010_FULL_INTEGRATION PASS`；R011：`R011_INTEGRATION PASS`。
  - 扩展目录 6 个 JS 文件全部通过 `node --check`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：28 tests / 28 pass / 0 fail。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest --rerun-tasks`：`BUILD SUCCESSFUL`，`StageManagerAssetsTest` 11/11 通过；`:app:assembleDebug` 构建成功（仅 Debug APK，未做 release）。
  - 本轮未做 release APK、rootfs 镜像和 `container-assets` 集成，镜像完整性校验仍未做。
- 决策/风险：
  - 不用预期信号集合判断“这是不是我刚才触发的动作”；只有实际 `Meta.Window.minimized` 与 `_minimizedByEngine` 同时成立才忽略最小化信号，避免引擎动作和用户动作互相吞事件。
  - 当前验证环境仍是 headless + 软件渲染容器；截图里的通知、空白测试窗口和视角/主题不代表最终桌面效果。
  - 侧栏最小化卡片已经真实创建，但不等于最终动画曲线、玻璃视觉层级、真实输入命中区域和所有边界场景已经与逆向规格一致。
- 未完成/阻塞：
  - 最终侧栏视觉（液态玻璃、光晕、圆角、缩略图比例、层叠透视）和真实 GPU 呈现需要在真实桌面环境验收。
  - 长按、拖拽 ghost/落点/取消、滚轮动量、自动隐藏、触摸/鼠标冲突、快捷键抓取、侧栏与 Dock/Tiling 的交互仍未完整真实输入验收。
  - 锁屏/解锁、跨 Shell 生命周期持久化、Quick Settings 卡片实机插入，以及 rootfs/`container-assets` 最终集成和 release 构建仍未做。
- 下一轮第一动作：先读本账本与 `README.md`；只做台前调度，优先在真实 GNOME Shell 46 中验证侧栏输入路径（点击切换、长按拖拽排序/合并/取消、滚轮、自动隐藏）和实际动画/命中几何，修真实行为后追加下一轮账目；不提交、不推送、不操作手机。

## R013 — 2026-12-19

- 状态：DONE（触摸输入链、真实 GNOME Shell 46 无头集成、R010-R013 回归、Node/Gradle 和 Debug APK 验证完成；真机/真实 GPU 与全部主规格边界仍未验收）
- 本轮目标：在真实 GNOME Shell 46 无头会话中验证侧栏点击切换、Shift 合并、拖拽排序/合并/取消、滚轮动量、自动隐藏、桌面空 Stage、快捷键/控制中心入口和触摸输入路径，发现真实生产缺口后只做台前调度范围内的最小修复。
- 已核实事实（FACT）：
  - 验证环境是 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 中的真实 `gnome-shell 46.0` + `mutter 46.2`，参数为 `--wayland --headless --no-x11 --virtual-monitor 1024x768`；测试使用临时系统 D-Bus、临时测试窗口、真实 GNOME Shell actor 树和容器内带诊断 hook 的测试扩展副本。测试 hook 与 D-Bus 探针没有写入仓库生产文件。
  - 旧侧栏只处理鼠标 `BUTTON_PRESS` / `BUTTON_RELEASE`，忽略 `TOUCH_BEGIN`、`TOUCH_UPDATE`、`TOUCH_END`、`TOUCH_CANCEL`，因此触摸点击和触摸拖拽不可用。本轮确认并补齐了触摸输入链。
  - 在真实 GNOME Shell 46 中已通过：按下不切换、松手才切换目标 Stage 并激活该 Stage 的真实窗口；Shift-click 合并背景 Stage 的全部窗口；拖拽超过阈值创建真实 ghost、解析目标卡片、松手进入 200ms landing settle 并完成重排；拖出面板松手合并进当前 Stage；Escape 取消拖拽且顺序不变；7 个 Stage 的真实滚动溢出与动量衰减/钳制；面板 hover 阻止自动隐藏、隐藏时淡到 0 并显示边缘唤出条、边缘进入恢复；真实桌面背景命中并创建 `keepEmpty=true` 的空 Stage；5 个 keybinding 已注册；Quick Settings 卡片已插入且标题/开启态正确。
  - 触摸路径已通过：触摸点击切换 Stage；触摸拖拽创建与鼠标相同的 ghost、解析最近卡片目标并完成重排；触摸取消不改变 Stage 顺序。触摸拖拽不会启动鼠标 `global.get_pointer()` 轮询。
  - R010/R011 回归最初因临时测试扩展缺少旧测试专用 D-Bus 方法（如 `MaximizeWindow`、`CycleWindow`）以及使用了 Mutter 46 不存在的 `win.close()` 而中止，不是生产回归。补齐测试 hook 并使用 `win.delete(timestamp)` 后，`R010_FULL_INTEGRATION PASS`、`R011_INTEGRATION PASS`、`R012_INTEGRATION PASS` 均重新通过；修正只存在于临时测试副本，没有进入仓库。
  - R013 第一次复跑暴露的是测试在侧栏自动滚动（`_scrollId`）和卡片 200ms 转场结束前采样几何，导致偶发“picking 未命中预期卡片/可见卡片不足两张”。测试改为等待滚动和卡片转场落定后，R013 连续两次输出 `R013_INTEGRATION PASS`；没有发现需要扩大生产改动的命中缺陷。
  - Debug 构建产物：`app/build/outputs/apk/debug/app-debug.apk`，2026-12-19 04:25:50，1,953,945,119 bytes，SHA-256 `432ef21884002337dc36a3d87db9b426915fb51193c2d1ec3af98901e3c45ccc`；APK 内含 `linuxhub-stage-manager@linuxhub` 的 `extension.js`、`stage-core.js`、`stage-layout.js`、`stage-runtime.js`、`stage-sidebar.js` 等扩展资源。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-sidebar.js`：增加 `_touchSequence`；增加 `_eventCoords`、`_pickActorAt`、`_isOnBackground`、`_cardIndexAtPoint`、`_touchMatchesSequence`、`_finishDesktopPress`；增加 `_onTouchEvent()` 处理触摸开始/更新/结束/取消；把卡片按下逻辑抽成共享 `_beginCardPress()` 供鼠标和触摸复用；触摸拖拽沿用同一 ghost、目标解析、落定和取消路径；`_endDrag()` 清理触摸序列。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：增加 `TOUCH_BEGIN`、`TOUCH_UPDATE`、`TOUCH_END`、`TOUCH_CANCEL`、`_onTouchEvent`、`_touchSequence` 资产契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R013`。
  - 未改动 rootfs、`container-assets.*`、release、手机、音频、终端、CodeBuddy、HuskWin、KDE 或其他现有未提交改动；未提交、未推送。
- 验证结果：
  - 扩展目录 6 个 JS 文件全部通过 `node --input-type=module --check`：`JS_SYNTAX_OK`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：28 tests / 28 pass / 0 fail。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug --rerun-tasks`：`BUILD SUCCESSFUL`，111 个任务执行，`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors；仅构建 Debug APK，未做 release。
  - 真实 GNOME Shell 46 无头回归：`R013_INTEGRATION PASS` 连续两次，`R012_INTEGRATION PASS`、`R011_INTEGRATION PASS`、`R010_FULL_INTEGRATION PASS` 全部通过。
- 决策/风险：
  - 触摸事件按 `event.get_event_sequence()` 绑定同一触摸序列，第二根手指在已有交互时被忽略；鼠标拖拽仍保留原有轮询，触摸拖拽不启动鼠标轮询，避免两条输入源互相覆盖。
  - 本轮的真实环境是 headless + 软件渲染，使用真实 GNOME Shell 46 actor 树和合成事件，不是硬件触摸屏/物理鼠标注入；合成事件不能证明真实设备的触摸/鼠标冲突、压力阈值或帧时间完全一致。
  - 自动隐藏通过直接调用 actor 方法配合真实 actor 状态和纯逻辑验证，未用真实物理指针做完整边缘悬停验收；侧栏最终液态玻璃、光晕、圆角和 GPU 呈现也未在真实桌面环境验收。
  - 当前仍没有证据证明主规格中所有锁屏/解锁、真实窗口生命周期和动画参数都已完全一致，不能把 R013 的无头集成结果当作最终视觉/真机验收。
- 未完成/阻塞：
  - 真实桌面环境的视觉验收：侧栏液态玻璃、光晕、透视/层叠比例、实时重采样、字体和 GPU 帧时间。
  - 真实硬件输入与冲突处理：物理鼠标/触摸、长按时序、拖拽阈值、触摸与鼠标互斥，以及与 Dock/Tiling/系统手势的交互。
  - 主规格剩余边界的完整验收：真实锁屏/解锁、跨 Shell 生命周期持久化、Quick Settings 卡片真实点击联动、最大化/全屏/工作区切换的动画与视觉一致性，以及 rootfs/`container-assets` 最终集成、镜像完整性校验和 release 构建。
  - 按当前约束没有操作手机，也没有提交或推送。
- 下一轮第一动作：先读本账本与 `README.md`，对照 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md` 建立剩余缺口矩阵；只做台前调度，优先在可用的真实 GNOME Shell 46 输入/显示环境中验证 Quick Settings 卡片真实联动、长按与真实鼠标/触摸冲突，再按证据决定下一处最小生产修复并追加账目。

## R014 — 2026-12-19

- 状态：DONE（真实 GNOME Shell 46 无头会话中的 Quick Settings 入口、点击联动、持久化、D-Bus 和扩展禁用/启用恢复验证完成；真实物理输入、GPU/视觉和剩余主规格边界仍未验收）
- 本轮目标：验证最终入口“右上角状态栏 → 控制中心 → 台前调度卡片”在真实 GNOME Shell 46 中的卡片位置、真实几何、点击切换、运行时副作用、配置持久化、D-Bus 同步、外部配置反向同步，以及 GNOME Shell 扩展 `DisableExtension` / `EnableExtension` 生命周期恢复；只在发现生产缺陷时做台前调度范围内的最小修复。
- 已核实事实（FACT）：
  - 验证环境为 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 内的真实 `gnome-shell 46.0` + `mutter 46.2`，Wayland headless、`1024x768` 虚拟显示器、软件渲染；使用真实 GNOME Shell actor 树和容器内临时测试扩展副本。测试 hook、脚本和日志都只存在于 `/tmp` 与容器测试目录，没有写入仓库生产文件。
  - 扩展启动后 controller 和 runtime 均为 enabled；`StageManagerToggle` 继承 `QuickToggle`，标题为“台前调度”，初始 checked 为 true、副标题为“已开启”。打开 Quick Settings 后卡片 mapped、visible、reactive、can-focus；与暗色模式卡片处于同一个父容器，`darkIndex=12`、`toggleIndex=13`，确实紧邻暗色模式卡片之后；真实几何约 `x=823, y=107, width=176, height=48`，菜单箱体约 `x=616, y=38, width=402, height=136`。
  - 三个测试应用启动后，真实 GNOME Shell 中建立三个 Stage；打开控制中心前侧栏 panel 已存在并映射。
  - 通过真实 `QuickToggle` 的 `clicked` 信号路径点击：controller 和 runtime 变为 disabled，toggle checked 变为 false、副标题变为“已关闭”，侧栏 panel 被销毁，配置文件写入 `"enabled": false`，D-Bus `Enabled` 属性变为 false，所有被引擎最小化的窗口恢复可见。
  - 外部把配置文件改为 `enabled: true` 后，文件监视器触发 controller/runtime 重新启用，toggle、副标题和 D-Bus 属性同步回 true，侧栏 panel 重建并映射，三个 Stage 重建；控制中心关闭后重新打开链路正常。
  - 通过 GNOME Shell 扩展管理器执行 `DisableExtension` 成功移除 Stage Manager D-Bus 服务；`EnableExtension` 成功恢复服务和持久化的 enabled 状态，生命周期计数从 `enableCount=1, disableCount=0` 变为 `enableCount=2, disableCount=1`，toggle 重新插入到暗色模式卡片之后；重新启用后的点击循环再次写入 `enabled=false`、`enabled=true` 并重建三个 Stage，最终菜单正常关闭。
  - 当前 GNOME 46 的 `org.gnome.Shell.Extensions` 未实现 `ReloadExtension`（调用返回 `UnknownMethod: Method ReloadExtension is not implemented`），因此改用真实的 `DisableExtension` + `EnableExtension` 生命周期验证；这是当前平台组件行为，不是本扩展故障。
  - 测试诊断字段 `extensionErrors` 实际读取的是 `Main.extensionManager.lookup(...).state`，值为 `1` 表示 GNOME 扩展 `ACTIVE` 状态，不是错误；测试环境还修正了三处测试脚本问题：GNOME 46 的 `clicked` 信号需要一个参数（改为 `emit('clicked', toggle)`）、侧栏为 idle 重建所以断言前需等待、`XDG_RUNTIME_DIR`/`WAYLAND_DISPLAY` 需在 `dbus-run-session` 之前设置。这些修正均未进入仓库生产代码。
  - R014 没有修改生产代码，因此没有重复构建 APK，也没有把 R014 当作完整视觉/真机验收；上一次生产验证仍是 R013 的 Node 28/28、Gradle 11/11 和 Debug APK。
- 本轮改动：
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R014`。
  - 未改动台前调度生产 JS/Kotlin 文件、rootfs、`container-assets.*`、release、手机、音频、终端、CodeBuddy、HuskWin、KDE 或其他现有未提交改动；未提交、未推送。
- 验证结果：
  - 真实 GNOME Shell 46 无头集成日志 `/tmp/r014-integration.log` 输出 `R014_INTEGRATION PASS`。
  - 已通过 Quick Settings 卡片锁定相邻、真实非零几何和可交互性；点击关闭并持久化；D-Bus 属性同步；外部配置重新启用并重建三个 Stage；菜单关闭/重开；扩展禁用/启用恢复与再次点击循环。
- 决策/风险：
  - Quick Settings 点击是通过真实 `QuickToggle.clicked` 信号路径触发，不是物理鼠标或触摸屏注入；headless + 软件渲染也不能证明真实 GPU 画面、动画帧时间或最终液态玻璃视觉。
  - `EnableExtension` 后的即时诊断中侧栏 panel 可能暂时为 false，因为侧栏是 idle 重建；后续 Stage 恢复和点击循环已经通过，不能把即时 false 写成生产回归。
- 未完成/阻塞：
  - 真实物理鼠标/触摸输入、长按时序、拖拽阈值和系统手势冲突验收。
  - 完整动画参数、液态玻璃视觉、GPU 渲染、最大化/全屏/工作区切换、真实锁屏/解锁和跨 Shell 生命周期持久化验收。
  - 最终 rootfs/`container-assets` 集成、镜像完整性校验和 release 构建仍未做。
  - 按当前约束没有操作手机，也没有提交或推送。
- 下一轮第一动作：先读本账本与 `README.md`，对照 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md` 建立截止当前实现的剩余缺口矩阵；不要重复验证已通过的 Quick Settings 基础点击/持久化链路，优先选择主规格中尚未覆盖且能在当前 GNOME Shell 46 环境验证的最高优先级边界，做最小生产修复或只读验证后追加 R015 账目。

## R015 — 2026-12-19

- 状态：DONE（跨扩展生命周期和全新 GNOME Shell 进程的 Stage 持久化、窗口身份重映射、Node/Gradle、Debug APK 和无头集成验证完成；真机/真实 GPU、完整主规格与最终镜像集成仍未验收）
- 本轮目标：把每个工作区的 Stage 分组、当前 Stage、合并/排序结果和空 Stage 持久化到 `stage-manager.json`，使扩展禁用/启用、配置重载和新 GNOME Shell 进程能够按稳定窗口身份恢复用户布局，而不是按存活窗口重新种子生成。
- 已核实事实（FACT）：
  - 验证环境仍是 Ubuntu 24.04 容器 `linuxhub-stage-r009-gi` 中的真实 `gnome-shell 46.0` + `mutter 46.2`，Wayland headless、`1024x768` 虚拟显示器、软件渲染；测试探针、临时 hook 和日志均只放在容器 `/tmp` 与临时扩展副本，没有进入仓库。
  - 持久化前，运行时只有窗口存活期间的状态；扩展禁用/锁屏启用新实例后只能从当前窗口重建 Stage。本轮新增 session 配置后，扩展禁用/重新启用、外部 config 文件和 Quick Settings 开关均能保留分组、顺序、当前 Stage 与空 Stage。
  - 真实完整 Shell 重启测试首次暴露了生产缺陷：`Meta.Window.get_stable_sequence()` 在新 GNOME Shell 进程中会重新计数，旧快照的 sequence 1/2 可能和新进程的无关窗口撞号。旧匹配逻辑只按 `stableSequence` 选窗口，导致 Firefox 与 Files/Editor 跨 Stage 错配。
  - 修正后，`stableSequence` 只有在同时匹配 `pid + appId` 时才作为替换窗口身份；否则回退 `pid + appId + wmClass + title` 的唯一匹配，再回退 `appId + title` 的唯一匹配。两进程窗口 ID 全部不同（旧 `2240572550..53`，新 `1821173417..18` 等）时仍能恢复正确 Stage。
  - 全新 `gnome-shell` 进程验证采用“第一个 Shell 退出、Wayland 客户端退出、第二个 Shell 用同一 `stage-manager.json` 启动、按相同 appId/title 重建四个窗口、窗口映射后再启用扩展”的路径；验证了完整新进程读取同一持久化文件和新 ID 重映射。Wayland headless 下 Shell 退出会断开客户端，因此不是“窗口跨越进程存活”的测试；扩展在 Shell 启动早期先自动启用、窗口随后才出现的顺序也尚未单独验收。
  - 测试中 `org.gnome.Shell.Extensions` D-Bus 助手在 Shell 启动时没有任何启用扩展的配置下未被成功拉起，因此第二个 Shell 改用标准 `org.gnome.Shell` GSettings `enabled-extensions` 在窗口映射后启用扩展；这属于验证环境触发方式，不是仓库生产改动。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：窗口记录保留 `stableSequence`、`pid`、`wmClass`；新增 `findUniqueUnusedWindow()`、`buildWindowIDRemap()`、`remapWindowIDsInState()`；`restoreStageManagerCore()` 按稳定身份映射新窗口 ID、修剪已关闭窗口、保留分组/顺序/当前选择/空 Stage 并刷新存活窗口元数据；修正新 Shell sequence 撞号时只按 sequence 错配的问题。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-store.js`：新增 `normalizeSessionState()`，配置新增版本化 `session` 字段，旧版只有 `enabled` 的配置仍兼容解析。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：`windowRecord()` 读取 `get_stable_sequence()`、`get_pid()`、`get_wm_class()`；新增 session 导出、防抖持久化、停止前保存、外部文件重载和启用时恢复；Quick Settings、外部配置和 controller 生命周期共用同一份 session。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增 session 配置归一化、跨 Shell ID 重映射与 sequence 撞号回归测试，总数由 28 增至 31。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：补充 session、稳定身份、重映射、运行时导出和 `sequencePid`/`sequenceAppId` 合同断言；测试套件仍为 11 个测试方法。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R015`。
- 验证结果：
  - 扩展目录 6 个 JS 文件与 `app/src/test/js/stage-manager-core.test.mjs` 逐一执行 `node --input-type=module --check`：`JS_SYNTAX_OK`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：31 tests / 31 pass / 0 fail。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug --rerun-tasks`：`BUILD SUCCESSFUL`，111 个任务全部执行；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors；仅有既有 Java/Kotlin 弃用和 AGP 警告，没有构建错误。
  - 真实 GNOME Shell 46 无头集成：`R015_INTEGRATION PASS`（扩展禁用/启用、外部 config 开关、Quick Settings 开关、新 controller/runtime 实例恢复）。
  - 真实全新 GNOME Shell 进程持久化测试：`R015_FULL_SHELL_RESTART_INTEGRATION PASS`，覆盖第一个进程保存跨应用 Files+Editor Stage、空 Stage、Stage 顺序和当前选择，第二个进程用新窗口 ID 恢复相同布局与当前 Stage 可见性。
  - 修复稳定身份后重新回归真实 GNOME Shell 46：`R010_FULL_INTEGRATION PASS`、R010 window 脚本无错误退出、`R011_INTEGRATION PASS`、`R012_INTEGRATION PASS`、`R013_INTEGRATION PASS`、`R014_INTEGRATION PASS`、`R015_INTEGRATION PASS`。
  - Debug 构建产物：`app/build/outputs/apk/debug/app-debug.apk`，2026-12-19 04:47:54，1,953,947,907 bytes，SHA-256 `fd47ce03a394ea9bd263d2507b398e0e956e719452eaa9bc4bf088b3c96c810f`；APK 内含 10 个 `linuxhub-stage-manager@linuxhub` 扩展文件，且 `stage-core.js` 含 `sequencePid` 修正。
  - 本轮未构建 release、未更新 rootfs 镜像、未更新 `container-assets.*`、未操作手机、未提交、未推送；工作区原有其他模块未提交改动保持原样。
- 决策/风险：
  - `stableSequence` 不能单独代表跨 Shell 进程身份；必须以 `pid + appId` 约束，避免新进程 sequence 重新计数造成跨窗口误配。该结论来自真实 GNOME Shell 46 故障复现，不是推测。
  - 当前验证仍是 headless + 软件渲染和临时测试探针；真实 GPU 画面、物理鼠标/触摸输入、最终液态玻璃视觉、锁屏/解锁后的真实 Shell 生命周期仍不能以本轮结果替代。
  - 当前完整 Shell 重启验证在第二个 Shell 中先重建窗口再启用扩展。若生产环境选择 Shell 启动早期就自动启用扩展、窗口稍后才重新出现，`restoreStageManagerCore()` 当前会先按“没有存活窗口”修剪非空 Stage；是否需要引入待认领的持久化 Stage/tombstone 必须按主规格和真实启动顺序单独决定，不能直接假设本轮已验证。
  - `gnome-stage-manager` 仍只作 GNOME 46 接入参考，主体验标准仍是 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`。
- 未完成/阻塞：
  - 真实物理输入、GPU/帧时间、完整动画视觉、最大化/全屏/工作区/锁屏边界以及最终主规格逐项验收仍未完成。
  - 最终 rootfs/`container-assets` 集成、镜像完整性校验和 release 构建仍未做。
  - 按当前约束未操作手机，未提交或推送。
- 下一轮第一动作：先读本账本、`docs/stage-manager/README.md` 和逆向主规格，建立截止 R015 的剩余缺口矩阵；优先确认“Shell 启动早于窗口重连”的持久化策略是否需要保留非空 Stage，再按主规格选择下一项尚未验证的窗口生命周期或输入边界，不重复本轮已通过的 session/重映射回归。


## R016 — 2026-12-19

- 状态：DONE（真实 GNOME Shell 46 无头环境中已通过“扩展先启用、旧窗口分批重连”的延迟模板恢复；真机 GPUn/物理输入仍不属于本轮验收）
- 本轮目标：补齐 R015 留下的启动顺序缺口。GNOME Shell 重启后扩展可能先于应用窗口自动启用；在旧窗口尚未全部重新匹配前，必须保留完整持久化 Stage 模板，不得把非空 Stage 修剪为空；待全部旧窗口匹配后，再释放延迟模板并恢复分组、顺序、当前 Stage、空 Stage 和窗口可见性。
- 已核实事实（FACT）：
  - R015 的完整 Shell 重启测试先重建窗口再启用扩展，没有覆盖“扩展先启用、窗口后到”的真实启动顺序。
  - 第一轮真实 R016 测试证明：没有替换窗口时，旧逻辑会立即恢复空 live core，导致持久化 Stage 被修剪；新增 `remainingRestoredWindowCount()` 与 `_pendingRestore` 保留后，空窗口启动阶段已能保持完整模板。
  - 第一轮延迟恢复实跑又暴露竞态：`window-manager::map` 回调到达时，新窗口尚未出现在 `workspace.list_windows()`，只按工作区列表取窗口会漏掉首个替换窗口。
  - 第二轮实跑继续暴露可见性竞态：Firefox 先在分批重连中到达，partial live core 因原当前 Stage 的 Files/Editor 尚未出现而临时选中空 Stage，并提前把 Firefox 最小化；下一次从持久化模板重建时，Mesa/Mutter 的引擎最小化状态被读成核心记录里的用户最小化，导致恢复结果错误。
  - 修正后，第二个全新 GNOME Shell 进程在四个替换窗口分批重连下保持完整模板；Firefox 与 Files 到达时没有覆盖模板，Editor 最后到达后一次性恢复为 `stage-3`（Files+Editor，当前）、`stage-4`（空 Stage）、`stage-2`（Firefox），并释放延迟模板，配置写入新窗口 ID。
  - 本轮测试探针只放在 `/tmp` 与容器内，没有写入仓库。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：新增 `collectLiveWindowRecords()`、`remainingRestoredWindowCount()`；`restoreStageManagerCore()` 复用实时记录收集逻辑，用于判断持久化窗口还有多少尚未匹配。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：新增 `_deferredRestore`；`exportState()` 在延迟恢复期间优先导出完整保存模板；`_workspaceWindows()`/`_ensureWorkspace()` 显式并入 `window-manager::map` 信号窗口；零 live 窗口时不删除 `_pendingRestore`；新增 `_rebuildDeferredWorkspace()`、`_clearDeferredRestore()`；`_adoptWindow()` 与 `_onFocusChanged()` 在部分恢复时只重建模板、不切页；`_syncWorkspaceVisibility()` 与 `_switchToStage()` 在延迟模板存在时冻结可见性变更，直到全部保存窗口匹配后才一次性应用；用户显式操作会清除延迟模板。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增 `deferred restore keeps pending stages until replacement windows reconnect`，Node 测试从 31 增至 32。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：补充 `remainingRestoredWindowCount`、`_deferredRestore`、`_rebuildDeferredWorkspace`、`_clearDeferredRestore` 等资源契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R016`。
- 验证结果：
  - 扩展目录 6 个 JS 文件及 `app/src/test/js/stage-manager-core.test.mjs` 逐一执行 `node --input-type=module --check < file`：全部 `JS_SYNTAX_OK`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：32 tests / 32 pass / 0 fail。
  - 真实 GNOME Shell 46 / Mutter 46.2 无头集成：`R016_SHELL_START_BEFORE_WINDOWS_INTEGRATION PASS`。通过项包括：第二个 Shell 在无替换窗口时自动启用扩展、启动阶段不伪造 live Stage、完整保存模板保留、Firefox 分批重连后模板不被覆盖、Files 到达后 Editor 分组仍保留、Editor 到达后恢复最终分组/顺序/当前 Stage/空 Stage、新窗口 ID 全部替换、最后才释放延迟模板、当前 Stage 窗口可见性恢复、`stage-manager.json` 保持权威。
  - 真实 GNOME Shell 46 顺序回归：`R010_FULL_INTEGRATION PASS`、R010 window 脚本无错误退出、`R011_INTEGRATION PASS`、`R012_INTEGRATION PASS`、`R013_INTEGRATION PASS`、`R014_INTEGRATION PASS`、`R015_INTEGRATION PASS`。没有回退既有窗口生命周期、侧栏、Quick Settings、禁用/启用和持久化行为。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug --rerun-tasks`：`BUILD SUCCESSFUL`，111 个任务全部执行；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors。
  - Debug APK：`app/build/outputs/apk/debug/app-debug.apk`，2026-12-19 04:57:33，1,953,949,427 bytes，SHA-256 `d9339fac1eab29920bcbb92018f67e54b521c21021fbaa2c4e8f70835d4f5c1d`；内含 10 个 `linuxhub-stage-manager@linuxhub` 扩展文件，已确认 `stage-core.js` 含 `remainingRestoredWindowCount`/`collectLiveWindowRecords`，`stage-runtime.js` 含延迟恢复与可见性冻结标记。
  - 本轮未构建 release、未更新 `rootfs-gnome-arm64.bin`、未更新 `container-assets.*`、未操作手机、未提交、未推送；工作区原有非台前调度未提交改动保持原样。
- 决策/风险：
  - 延迟模板在没有替换窗口时不能直接修剪；必须区分“真实空 Stage/空会话”和“窗口尚未重连”。当前实现用保存窗口数与已匹配窗口数判断，并保留根因记录。
  - 部分恢复阶段不能应用 live Stage 可见性或当前 Stage 切换，否则会把暂时缺失的 Stage 修剪掉，并把引擎最小化误写成用户最小化；恢复完整后再一次性应用。
  - 本轮仍是 headless Wayland + 软件渲染 + 临时诊断扩展；不能替代真机 GPU、真实物理鼠标/触摸、最终液态玻璃视觉和锁屏/解锁生命周期验收。
- 未完成/阻塞：
  - 按主逆向规格剩余的窗口生命周期边界和真机体验尚未逐项验收；当前只解决了 R015 留下的启动顺序缺口。
  - 最终 rootfs/`container-assets` 集成、镜像完整性校验、release 构建和真机验收仍未做。
  - 按当前约束未操作手机、未提交、未推送。
- 下一轮第一动作：先读本账本、`docs/stage-manager/README.md` 和 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`，从主规格中整理并选择下一个尚未验证的窗口生命周期/输入边界，继续只改台前调度相关代码并追加 R017 账目。

## R017 — 2026-12-19：窗口跨工作区迁移与延迟恢复模板同步

- 本轮目标：补齐 `Meta.Window` 在工作区之间迁移时的 Stage 状态迁移，确保旧工作区清理、新工作区加入/同应用合并、当前 Stage 可见性、引擎最小化语义和持久化配置保持一致，同时不破坏 R016 延迟恢复。
- 本轮事实：
  - Mutter 46 源码 `set_workspace_state()` 先把窗口从旧 workspace 列表移除并加入新 workspace，随后发出 `Meta.Window::workspace-changed`（`/tmp/mutter46-window.c:606` 注册，实际发射在同一函数末尾）；窗口变 sticky/un-sticky 也走该信号。
  - 旧 `stage-runtime.js` 只监听 `window-manager`、`display` 和 `workspace-manager` 信号，没有监听单个 `Meta.Window::workspace-changed`。因此窗口跨工作区后，旧 workspace core 仍可能保留成员，新 workspace core 也没有加入窗口，配置继续写入旧归属。
  - 真实 GNOME Shell 46 / Mutter 46.2 无头集成已复现并验证修复：Files 从 workspace 0 移到 workspace 1 后只在新工作区出现一次；进入新工作区时原先由引擎最小化的 Files 正确恢复可见；把 workspace 0 的原 Editor 移到已激活的 workspace 1 时，它与同应用窗口合并进现有 Editor Stage；`stage-manager.json` 同步写入新归属且没有重复窗口成员。
  - 延迟恢复期间若窗口移出旧工作区，旧模板不能一直等待该窗口重连。本轮记录旧窗口 ID 到新 live ID 的映射，并从延迟模板中移除精确匹配的已迁移窗口，避免 R016 恢复永久卡住。
  - 引擎为了隐藏后台 Stage 而执行的最小化不迁移成用户的“最小化到侧栏”记录；窗口在新工作区进入当前 Stage 后仍由 `_minimizedByEngine` 恢复。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js`：新增 `buildRestoreWindowIDMap()` 与 `detachSavedWindow()`，用于复用恢复匹配映射并删除延迟模板中的精确窗口记录、同步清理空 Stage 和当前 Stage。
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：为每个受管窗口连接 `workspace-changed` 信号并跟踪连接 ID，destroy/disable 时断开；新增 `_migrateWindowWorkspace()`、`_onWindowWorkspaceChanged()`、`_detachDeferredWindow()`、`_watchWindowWorkspace()`、`_windowRecordForWorkspace()`、`_pendingWorkspaceMoves` 与延迟 flush；窗口迁移时从旧 workspace core 移除、在目标 workspace core 加入或按同应用 Stage 规则合并，并同步当前工作区可见性。
  - `app/src/test/js/stage-manager-core.test.mjs`：新增“移出延迟工作区的窗口只从精确保存记录中移除”的纯逻辑回归，Node 测试从 32 增至 33。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：补充 `buildRestoreWindowIDMap`、`detachSavedWindow`、`workspace-changed`、`_migrateWindowWorkspace`、`_detachDeferredWindow`、`_pendingWorkspaceMoves` 等资源契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R017`。
- 验证结果：
  - 扩展目录 6 个 JS 文件及 `app/src/test/js/stage-manager-core.test.mjs` 逐一执行 `node --input-type=module --check < file`：全部 `JS_SYNTAX_ALL_OK`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：33 tests / 33 pass / 0 fail。
  - 真实 GNOME Shell 46 / Mutter 46.2 无头集成：`R017_WORKSPACE_CHANGE_INTEGRATION PASS`。通过项包括：workspace 0 三个 Stage 初始分组、Files 引擎最小化、创建并进入 workspace 1、Files 从 workspace 0 精确移除并加入 workspace 1、`GetWindowStates` 工作区一致、配置持久化新归属、进入 workspace 1 后 Files 恢复可见、新 Editor 窗口在目标工作区创建 Stage、原 Editor 跨区后与同应用窗口合并、源工作区只保留 Firefox Stage、目标当前 Stage 两个 Editor 均可见、配置无重复成员。
  - 真实 GNOME Shell 46 顺序回归：`R010_FULL_INTEGRATION PASS`、R010 窗口脚本无错误退出、`R011_INTEGRATION PASS`、`R012_INTEGRATION PASS`、`R013_INTEGRATION PASS`、`R014_INTEGRATION PASS`、`R015_INTEGRATION PASS`、`R016_SHELL_START_BEFORE_WINDOWS_INTEGRATION PASS`。没有回退既有窗口生命周期、侧栏拖拽/触摸、Quick Settings、禁用/启用、持久化和延迟恢复。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务（7 executed，104 up-to-date）；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors。
  - Debug APK：`app/build/outputs/apk/debug/app-debug.apk`，2026-12-19 06:59:13，1,953,976,303 bytes，SHA-256 `76004e291277cd22e3e004368ac499f5fb615c9a08d036f078fb2348715286b8`；内含 10 个 `linuxhub-stage-manager@linuxhub` 扩展文件，已确认 `stage-core.js` 含 `buildRestoreWindowIDMap`/`detachSavedWindow`，`stage-runtime.js` 含 `workspace-changed`/`_migrateWindowWorkspace`/`_detachDeferredWindow`/`_pendingWorkspaceMoves`。
  - 本轮未构建 release、未更新 `rootfs-gnome-arm64.bin`、未更新 `container-assets.*`、未操作手机、未提交、未推送；工作区原有非台前调度未提交改动保持原样。
- 决策/风险：
  - 迁移不是把旧 Stage ID 生搬到新工作区：目标工作区若已有同应用 Stage，窗口加入该 Stage；否则按当前分组策略创建新 Stage，并保留目标工作区当前 Stage，不因后台迁移强行切页。
  - 延迟恢复中的 workspace-changed 必须修改旧模板而不是只改 live partial core，否则 `remainingRestoredWindowCount()` 永远等不到已经移走的窗口。当前用恢复阶段建立的 old-id→live-id 映射精确删除；映射无法唯一定位时把窗口放入 `_pendingWorkspaceMoves`，等延迟模板释放后再重试。
  - 本轮仍是 headless Wayland + 软件渲染 + 临时诊断扩展；没有验证真实物理工作区手势、Shell 锁屏/解锁期间跨区迁移、GPU 帧时间或最终液态玻璃视觉。
- 未完成/阻塞：
  - 主逆向规格剩余的窗口生命周期边界和真机交互验收仍未完成；本轮只补齐跨工作区迁移。
  - 最终 rootfs/`container-assets` 集成、镜像完整性校验、release 构建和真机验收未做。
  - 按当前约束未操作手机、未提交、未推送。
- 下一轮第一动作：先读本账本、`docs/stage-manager/README.md` 和 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`，继续从主规格选择下一个尚未验证的窗口生命周期/输入边界，只改台前调度相关代码并追加 R018 账目。


## R018 — 2026-12-19：延迟恢复期间关闭重连窗口保留剩余 Stage 模板

- 状态：DONE（真实 GNOME Shell 46 无头环境下已验证；真实 GPU/物理输入和手机验收仍不属于本轮）
- 本轮目标：补齐 Shell 启动后分批重连时的窗口关闭边界。延迟恢复模板尚未释放期间，如果某个已经重连的窗口被关闭，只移除该窗口对应的精确保存记录，保留其他尚未回来的 Stage、Stage 顺序、当前 Stage 和 intentional 空 Stage。
- 已核实事实（FACT）：
  - 修复前真实 GNOME Shell 46 复现失败：第二轮 Shell 先在扩展启动时保留模板，Firefox 两窗先重连，Files 后重连，此时 Editor 尚未回来；关闭 Files 重连窗口后，原 `_onWindowDestroy()` 调用 `_clearDeferredRestore(workspace)` 清空整份延迟模板，导致 Editor 的跨应用 Stage、Stage 顺序、当前选择和空 Stage 丢失。
  - 复现实验中，修复前失败项包括：关闭重连窗口后配置不再保留其余延迟模板；Editor 重连后无法恢复原 Files+Editor Stage；最终配置与预期布局不一致。
  - `window-manager::destroy` 到达时，不能依赖 `workspace.list_windows()` 已立即排除刚销毁的窗口；重建延迟工作区需要显式排除该 live window ID。
- 本轮改动：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`：`_workspaceWindows()` 与 `_rebuildDeferredWorkspace()` 增加 `excludedWindowID`；新增 `_deferredSavedID()` 与 `_removeDeferredDestroyedWindow()`；`_onWindowDestroy()` 在延迟工作区分支只删除精确匹配的 saved 记录并重建 live partial core，不调用 `_clearDeferredRestore()`；新建但尚未进入模板的窗口在延迟恢复期间关闭时也保持模板不变，只移除该 live 窗口；延迟模板在关闭事件后释放时补充可见性同步。
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`：补充 `_deferredSavedID`、`_removeDeferredDestroyedWindow`、`excludedWindowID` 资源契约断言。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R018`。
- 验证结果：
  - 扩展目录 6 个 JS 文件及 `app/src/test/js/stage-manager-core.test.mjs` 逐一执行 `node --input-type=module --check < file`：全部 `JS_SYNTAX_ALL_OK`。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：33 tests / 33 pass / 0 fail。
  - 真实 GNOME Shell 46 / Mutter 46.2 无头集成：`R018_DEFERRED_CLOSE_INTEGRATION PASS`。通过项包括：两个 Shell 进程、真实 `Meta.Window` 分批重连；第一轮建立 Files+Editor 跨应用 Stage、空 Stage、重排顺序和当前 Stage 并持久化；第二轮 Shell 在窗口不存在时启动；Firefox 两窗与 Files 先重连；在 Editor 尚未回来时关闭 Files 进程；持久化仍保留 Editor Stage、顺序、当前 Stage 和空 Stage；Editor 最后重连后恢复为剩余三窗布局（Firefox 两窗、Editor 一窗、空 Stage），窗口可见/引擎最小化状态正确，配置最终写入剩余 live IDs 且无 Files 残留。
  - 真实 GNOME Shell 46 顺序回归脚本均返回 rc=0：`R010_FULL_INTEGRATION PASS`、R010 integration、R011–R015、`R016_SHELL_START_BEFORE_WINDOWS_INTEGRATION PASS`、`R017_WORKSPACE_CHANGE_INTEGRATION PASS`、`R018_DEFERRED_CLOSE_INTEGRATION PASS`；没有回退 R010–R017 的侧栏、拖拽、工作区迁移、延迟恢复和配置持久化。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：`BUILD SUCCESSFUL`，111 个任务（7 executed，104 up-to-date）；`StageManagerAssetsTest` 11 tests / 0 failures / 0 errors。
  - Debug APK：`app/build/outputs/apk/debug/app-debug.apk`，2026-12-19 07:23:46，1,953,976,821 bytes，SHA-256 `b928ff4cf3ec6ce1385440c9b6e4272b83da0012dc7a967d3c9b756795772e4e`；内含 10 个 `linuxhub-stage-manager@linuxhub` 扩展文件，已确认 `stage-runtime.js` 含 `excludedWindowID`、`_deferredSavedID`、`_removeDeferredDestroyedWindow`。
  - 本轮未构建 release、未更新 `rootfs-gnome-arm64.bin`、未更新 `container-assets.*`、未操作手机、未提交、未推送；工作区原有非台前调度未提交改动保持原样。
- 决策/风险：
  - 延迟恢复期间关闭窗口不能清空整份模板；模板代表其他尚未回来的窗口和用户布局，关闭只能移除当前已匹配的精确记录。没有匹配到模板记录的新窗口关闭时不得修改用户保存布局。
  - 重建 partial core 时显式排除销毁窗口，避免 Mutter 在 destroy 信号时序下仍把窗口留在 `workspace.list_windows()` 中而把已关闭窗口复活。
  - 本轮仍是 headless Wayland + 软件渲染 + 临时诊断扩展；没有验证真实物理输入、GPU 帧时间、锁屏/解锁后真实 Shell 生命周期或最终液态玻璃视觉。
- 未完成/阻塞：
  - 主逆向规格剩余的生命周期/输入边界和真机交互验收仍未完成；本轮只补齐延迟恢复期间窗口关闭的模板一致性。
  - 最终 rootfs/`container-assets` 集成、镜像完整性校验、release 构建和真机验收未做。
  - 按当前约束未操作手机、未提交、未推送。
- 下一轮第一动作：先读本账本、`docs/stage-manager/README.md` 和 `/Users/l/Desktop/stage-manager-reverse/stage-manager-full.md`，从主规格继续选择下一个尚未验证的窗口生命周期/输入边界（优先核对用户最小化/恢复与最大化/全屏退出对当前 Stage 的影响），只改台前调度相关代码并追加 R019 账目。

## R019 — 2026-12-19：真机反馈 6 项修复 + 苹果操作逻辑文档

- 状态：DONE（代码、单测、APK 构建完成；真机只做了安装，本轮按用户要求停止真机点按试验）
- 本轮目标：按用户真机反馈修掉：条被裁一半/图标缺角、悬停无放大、点桌面空白不生效且点 Dock 误触发、控制中心卡片多出「已开启/已关闭」；并把 Apple 台前调度操作逻辑写成唯一基线文档。
- 已核实事实（FACT，来自真机截图 + 代码）：
  - 08:27 截图：条卡片左缘被面板裁剪（只显示右半），底部 app 图标只剩右半；thumbnail 宽 159（=itemWidth*0.938）而不是 143（thumbWidth），说明 `St.BoxLayout` 的 CSS `padding` 没有把卡片居中，卡片直接贴在 panel 左边缘被 ScrollView 裁掉。
  - `resolveStripLayout`：workArea 2400x1080−Dock94−顶栏32 → scale 0.938，itemWidth 159.5，itemHeight 150.1，edgeInset 28.1，panelWidth 215.8；`resolveStageCardMetrics`：thumbWidth 143，thumbHeight 92，iconSize 38。
  - `_buildAppIcons` 里 `iconRow.set_width(iconSize * count)` 可能裁到图标（去掉）。
  - 旧 `_isOnBackground` 只认 `_backgroundGroup` / DING 桌面窗口 actor；新改的一版把「`_windowAt` 查不到 Meta.Window」当作桌面 → 点 Dock/顶栏（Shell UI，无 Meta.Window）也会触发 `toggleEmptyStage()`，这就是「点 Dock 栏也能触发台前调度 / 点显示应用被改回去」的原因；同时 `_windowAt` 用 `list_all_windows` 时把 sticky 的 DING 窗口按 workspace 过滤掉，桌面点击反而不生效。
  - `_buildMinimizedCard` 已改为复用 `_buildCard`（同一外观），`_clearCards` 先清数组再 dispose 修掉 `already disposed` 崩溃，`_workArea` 用 `monitor.index ?? indexOf` 修掉 index 未定义，`_applyWindowAnchor` 用 `set_icon_geometry` 把 minimize 动画锚到条卡片。
- 本轮改动（均在 `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/`）：
  - `stage-sidebar.js`：
    - `_buildCard` 给卡片 `x_align = CENTER`，`_box` 去掉 CSS padding（`padding` 不生效导致贴左裁切），panel 高度改为纯内容高度（`resolveStripPanelHeight − 2*paddingY`），保留 panel 宽度给 hover 放大留边。
    - `_buildAppIcons` 加 `appIconHoverScale` 悬停放大（`iconRow` reactive + `notify::hover`，pivot 0.5），去掉 `iconRow.set_width` 裁切；import `appIconHoverScale` + `Meta`。
    - 重写 `_isOnBackground` 三判：①`_backgroundGroup` 及其子树 → 桌面；②`_windowAt(x,y)` 顶层含点窗口是 DING 桌面窗口 → 判断图标格（图标格内 false，空白 true）；③其余（顶栏/Dock/菜单/条）一律 false。`_windowAt` 改为 `global.workspace_manager.get_active_workspace().list_windows()` + `sort_windows_by_stacking(...).reverse()`，sticky 窗口（`get_workspace()==null`）不再被过滤，且跳过 `showing_on_its_workspace()==false` 的窗口。新增 `_isDesktopWindow(win)`（`Meta.WindowType.DESKTOP` 或 DING 标题 `Desktop Icons ` / `@!…BDHF`），`_isDesktopWindowActor` 复用。
  - `extension.js`：去掉 `CARD_ON_SUBTITLE`/`CARD_OFF_SUBTITLE`，`_syncFromController()` 只 `set({checked})` 并清空 subtitle（与暗色模式卡片对齐）。
  - `docs/stage-manager/APPLE-OPERATION-LOGIC.md`：新增 Apple 台前调度操作逻辑基线（对象模型、开关、点击/悬停/最小化/关闭/新窗口/拖拽/自动隐藏/全屏/键盘/点击优先级、逆向常量表、UNKNOWN 边界、当前实现偏差表）。
  - `docs/stage-manager/LEDGER.md`：追加本账目 `R019`。
- 验证结果：
  - 扩展 JS `node --input-type=module --check`：通过（stage-sidebar.js / extension.js）。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：34/34 通过。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest :app:assembleDebug`：BUILD SUCCESSFUL。
  - `adb install -r app/build/outputs/apk/debug/app-debug.apk`：Success（08:35 与 08:50 两次）。
  - 真机验证：08:27 截图确认条左半被裁；修复后按用户要求**停止真机点按试验**，未再截图确认居中/悬停/桌面点击。
- 决策/风险：
  - 不再用 `_windowAt == null` 判定桌面；桌面只由 DING 桌面窗口空白区或背景组确认。
  - 条内卡片居中不能用 CSS padding（GNOME 46 St.BoxLayout 在 ScrollView 下实测未生效），用子项 `x_align=CENTER`。
  -「点击空白才最小化全部」= 只有 DING 桌面空白区；Dock/顶栏/菜单/条一律不触发。
- 未完成/阻塞：
  - 未在真机上确认：条居中后是否还裁、hover 放大是否生效、桌面空白点击是否 toggle、Dock 是否不再误触发、app 图标是否还缺角。
  - 苹果逻辑偏差表里 §3.8 拖拽（180/140 几何、拖入条合并、拖出成台）和 §3.4 桌面 peek 动画、§3.12 点击优先级后的整套状态机仍是手工简化实现，未按规格逐条实装。
  - 未跑 GNOME 46 无头集成回归；未更新 rootfs / container-assets；未提交、未推送。
- 下一轮第一动作：按 `APPLE-OPERATION-LOGIC.md` §3 逐项对照现有 `stage-sidebar.js` / `stage-runtime.js`，先做 §3.8 拖拽（用 180/140 逆向数值）与 §3.4 桌面 peek 的状态机对齐，再重编、真机验收。

## R020 — 2026-12-19：原生最小化结果、真实窗口边缘拖拽、恢复侧栏

- 状态：进行中（尚未真机验收）
- 用户约束：仍使用 GNOME Shell 扩展绘制、分组以及接收结果；不创建全屏捕获层、不以控制焦点或主动调用其他窗口最小化/恢复来冒充台前调度。
- 已完成代码，未声称真机通过：
  - 恢复误删的侧栏卡片、悬停、Clone、弧线几何和最小化卡片；保留非捕获桌面输入。
  - ShellWM `minimize` 发生在 400 ms 缓动开始以前。现在只有原生效果结束、真实 actor 已隐藏才提交侧栏变化；最小化途中不改写状态、重绘或激活别的 Stage。
  - 恢复由卡片点击进入，沿用原生 `unminimize`，快照中排除恢复中的半透明窗口；不增加第二套窗口代理。
  - `global.display` 只订阅 `grab-op-begin/end`，用 Mutter 原生移动后的实际窗口矩形派生左/右边缘落点，对当前 Stage 最多三个真实可见窗口做等宽列；不再从其他后台 Stage 拉取窗口。
  - 已删旧的模拟拖动端点、引擎最小化标记、与后台窗口配对的旁路。
- 测试：Node 核心 37/37，扩展语法检查通过。上次 StageManagerAssetsTest 有一项仍检查已删除的旧拖拽日志，已更新为原生抓取结果和几何契约；最终构建与安装记录待补。
- 未完成/未验证：真机点标题栏最小化是否彻底没有白色/透明残余；触摸拖窗后双窗或三窗是否成功；原生桌面空白单点入口没有完成；不得据此称为全部完成。
- 下一轮第一动作：先验收正常点最小化（不动手指、不切台）的真实窗口可见性与侧栏卡片，再验收沿左右框真实移动窗口的结果；失败时先看 `LH_STAGE_MINIMIZE_COMMIT` / `LH_STAGE_DRAG end` 与原生 actor 的显示结果。

<!-- R032_SESSION_RECEIPT -->
## R032 — 2026-12-19：收回窗口接管，恢复单一扩展状态

- **范围**：只修 `stage-runtime.js` 的窗口生命周期和真实窗口边缘拖动，不改 `stage-sidebar.js`、`stage-layout.js`、`stage-core.js`、`stylesheet.css`、rootfs、容器资产或手机系统设置。不调用其它扩展/调整 GNOME 的 edge-tiling 设置；不提交、不推送。
- **为什么出现透明残留**：先前运行时把普通按钮最小化称为“用户最小化”，与引擎为了切台而调用的最小化共用同一核心字段；在动画尚未结束时，焦点、恢复回调或可见性同步又能立刻调用恢复/改写记录。现在按真实窗口分别记录“由引擎临时隐藏”与“用户点最小化”，普通用户最小化保留一个卡片；引擎临时隐藏不写卡片，也不因切台之外的信号改变。
- **回收主路径**：只保留显式切台、桌面舞台切换、卡片恢复三条发起点；移除聚焦→切台以及窗口完成后回调→再切台。正常最小化和恢复不调用独立的全局抓取代理。边缘拖窗由扩展从真实标题栏拖动结束位置判断，调用真实窗口 `move_resize_frame()` 排成当前舞台的等宽列，不拖侧栏卡片；不把其它舞台里用户最小化的窗口拉过来。
- **包状态**：本轮 `assembleRelease` 已返回 `BUILD SUCCESSFUL`，`app/build/outputs/apk/release/app-release.apk` 为 19:46:20 的新包（1,942,754,218 字节（核对了“构建成功”日志、APK 路径和时间，但最终构建未完成 ZIP 解包核对））。哈希、桌面覆盖和 `adb install -r` 的完成结果见后续账本；到构建成功时尚未宣称真机验收。真机透明残留是否消失、最小化按钮/卡片恢复、拖窗 2–3 列仍需验证；原生回调时机与 Wayland/Mutter 的实际结果不能由结构检查代替。
- **本轮产物事实**：新 APK SHA-256 `da1494adbe8b4d016e28feb59e12a5b088bac092cfb1049f9eb91c5e1f4c91c5`；原桌面候选移至 `.work/stage-r032-replaced-desktop.apk`，桌面唯一同名 APK 已覆盖；`cmp` 返回 0，确认与同次 `app-release.apk` 逐字节一致。
- **本轮验证**：实际文件 `node --check` 通过；这一版没有完成运行时测试，之前的模拟失败不作为通过记录。保留检查场景：A→B→A 期间逐窗最小化，不出现按卡片个数叠的透明占位；点卡片只恢复对应窗口；标题栏拖到左/右边缘，同舞台两扇正常窗口并排；不点拖侧栏卡片来代替拖真实窗口。
- **待放行项**：APK 内 `stage-runtime.js` 还含未重新打包的两行源码差异（`_pendingWorkspaceFlushId` 初始化及 Stage 预览最小化标记）。这里保留为未完成项，不用当前已经装上去的结果冒充最终源码验收；后续须重新构建并重新核对包内文件。
- **安装事实**：`.work/stage-r032-install.log` 为 `Performing Streamed Install` / `Success`；`adb -s UKHMMB8PYTGECMNV shell dumpsys package com.linuxhub.myth` 返回 `versionName=Myth-Hades`、`lastUpdateTime=2026-12-19 19:48:04`。这是覆盖安装成功，不是对透明残影、窗口按钮、点卡片与拖窗并排的真机验收。


## R033 — 按用户要求，从已保留的完整旧副本恢复并覆盖

- 范围：只恢复旧台前调度副本并交付；不继续调窗口状态、不做新的拖拽或桌面点击路径、不用之前失败的拼接脚本。未修改 rootfs、终端、release 或其它应用。
- 起点：已交付但不被接受的 R032（19:46 构建，19:48 安装）完整保存到 `.work/stage-r033-copy-restore/`。
- 副本证据：`/private/tmp/r020-r020-runtime-before.js` 不存在，选用 `/private/tmp/r020-r020-runtime.js` 亦不存在；实际选用 `/private/tmp/r020-runtime-before.js`（18:25:34；SHA-256 `cf0dfccf517db9ff764c6b27416c1e2730c230755a01ff7a3a8041d145367930`）。`stage-runtime.js` 与之逐字节一致。侧栏用 `/private/tmp/linuxhub-stage-sidebar-before-desktop-cleanup.js`（18:20:05）仅摘除空壳桌面捕获器、它的信号连接以及桌面命中辅助函数，避免重新截桌面的右键/长按；没有改卡片、悬停、动画及窗口状态机。原核心、布局、样式、Shell 桥与旧副本一起装配。可复核 `.work/stage-r033-copy-restore/restore_sidebar.py`（按截图前同目录原始字节恢复逻辑）。该副本是恢复基线，**不冒充找到精确 17:00 的完整包**。
- 验证：恢复的 6 个 JS 在临时 `.mjs` 副本逐项 `node --check` 通过；清除了会被 Gradle 误打入扩展的实验 JS；`assembleRelease` 成功（见 `.work/stage-r033-delivery-build.log`）。没有把静态检查当作真机窗口验收。
- 交付：`app-release.apk` 与 `/Users/l/Desktop/LinuxHub-Myth-Hades.apk` 为同次正式版（2026-12-19 19:54:13，1,942,740,635 字节；SHA-256 `87e70aec0bc4ceeecd1cfd6b9227e9ab3290468a1aff0b1ed7e37260b4e99c89`），`cmp` 相同后再执行 `adb -s UKHMMB8PYTGECMNV install -r`；安装结果与目标更新时刻见下条。未提交、未推送。


## R034–R035 — 2026-12-19：窗口最小化/恢复回到扩展单一状态机

- 范围：只改 `stage-runtime.js` 与 `stage-sidebar.js`，不动终端、rootfs、容器资产和其它应用。
- R034：由扩展自己持有窗口最小化/恢复的过渡状态 `_minimizedByEngine` / `_engineBusy`，切台只能由显式 Stage 操作驱动，不允许“焦点改变 + 完成回调 + 可见性同步”同时收放同一个窗口；用户手动最小化与后台 Stage 临时隐藏分开记录。
- R035：为 `Meta.Window` 增加 `notify::minimized` 监听，在 ShellWM 读取 `icon_geometry` 之前写入左侧 ARC 槽位，避免首次最小化改走 Ubuntu Dock；用户恢复从自己的最小化卡片出发；`disable()` 时恢复非 Stage 锚点。
- 验证：R035 运行时锚点顺序测试通过；R034 运行时状态测试的旧断言（锚点应清空）已按 R035 的持久锚点设计更新并通过；核心 Node 测试 37/37。正式包为 20:58 安装的 R035 版本，真机交互仍由用户复现反馈。

## R036 — 2026-12-19：修复新窗口先收到焦点后被当成后台 Stage，导致主窗口与左侧卡片同时出现/窗口重叠

- 根因：新窗口 `map` 后先排队 `_adoptWindow`；如果 `notify::focus-window` 先到，`_onFocusChanged` 会先调用 `_reconcileWorkspace`，把新窗口以 `addWindow(..., {activate:false})` 加进一个非当前 Stage。随后 `_adoptWindow` 看到窗口已有 Stage 就直接返回，新窗口因此留在后台 Stage：真实主窗口仍可见，同时左侧条渲染该 Stage 的卡片，多个应用看起来重叠；点击卡片触发切台后才恢复。已用 Node 时序复现（修复前新窗口 `stage-2` 非当前且出现在 `stripStages`，旧窗口未最小化；修复后新窗口成为当前 Stage，旧窗口立即进入后台并被最小化）。
- 修复（统一路径，无补丁层/无 intercept）：
  - `_onFocusChanged` 和 `_onActiveWorkspaceChanged` 在 `_reconcileWorkspace(entry)` 后统一调用 `_activateStageForFocusedWindow(entry)`；若焦点窗口属于非当前 Stage，则走 `core.activateWindow` + `_switchToStage`，否则走 `_syncWorkspaceVisibility`。
  - `_adoptWindow` 遇到“已被焦点/工作区 reconcile 提前加入”的窗口时，如果它是当前焦点且可见，也走同一个 `activateWindow`/`_switchToStage`/`_syncWorkspaceVisibility` 链路，不再直接 return。
- 修改文件：
  - `app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-runtime.js`
  - `app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`
- 验证：
  - 扩展 JS `node --check` 通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：37/37 通过。
  - R034/R035 运行时回归通过；新增“焦点先于 adopt 到达”时序复现测试修复后通过。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest`：BUILD SUCCESSFUL。
  - `./gradlew :app:assembleRelease`：BUILD SUCCESSFUL（34s，116 tasks）。
- 交付与核对：
  - 正式 APK：`app/build/outputs/apk/release/app-release.apk` = `/Users/l/Desktop/LinuxHub-Myth-Hades.apk`，1,942,748,851 字节，构建于 2026-12-19 21:08:39；SHA-256 `682d1daab58e425410189b04f75d3373182d7eb1f0f2e471208335fa84842cdb`，`cmp` 相同。
  - APK 内核对的是 `stage-runtime.js`，包内文件与源码 SHA-256 均为 `14f64cf5c905be2bba4f2ee7608e375f7d556a6be276eb19054b07bfd9d0aecc`，含 `_activateStageForFocusedWindow`、`_windowMinimizeSignals`、`_setPersistentWindowAnchor`。
  - `adb -s UKHMMB8PYTGECMNV install -r /Users/l/Desktop/LinuxHub-Myth-Hades.apk`：`Performing Streamed Install` / `Success`；手机确认 `versionName=Myth-Hades`、`lastUpdateTime=2026-12-19 21:10:45`。安装后停止，未做真机交互验收。
- 未完成/未验证：用户真机打开第一个/后续新应用时是否不再短暂出现“主窗口 + 左侧卡片”；多窗口切换、拖窗外、最小化卡片恢复的真机最终体验交由用户验证。未提交、未推送。

## R037 — 2026-12-19：修复打开新应用后旧窗口最小化卡片退成第二个应用图标

- 根因：R036 让焦点事件在信号回调内同步切台并调用 `win.minimize()`；侧栏第一次重建在焦点栈内发生，窗口已标记 minimized、`paint_to_content()` 不可用或尚未落缓存，`Clutter.Clone` 又按 `!win.minimized` 跳过，预览区就进入 `_addIconFallback`，与卡片角标的应用图标形成“两个图标”。点击卡片会切台重建，因此看起来恢复正常。
- 修复（复用现有 `_captureSnapshot`，没有新增拦截层/补丁）：
  - `stage-sidebar.js`：`_rebuild()` 在隐藏面板/重建卡片前调用 `_prewarmCurrentStageSnapshots(snapshot)`，在当前 Stage 仍可见时缓存其完整窗口快照；新应用打开时旧窗口至少有可用画面，不再直接退成图标。
  - `stage-runtime.js`：`StageManagerController`/`StageManagerRuntime` 增加 `windowSnapshot` 回调，`_minimizeByEngine` 在 `win.minimize()` 之前抓最新帧；`_onWindowMinimizedChanged` 在用户最小化动画之前抓帧（引擎最小化不重复抓）。
- 修改文件：`stage-runtime.js`、`stage-sidebar.js`、`StageManagerAssetsTest.kt`。
- 验证：
  - 扩展 JS `node --check` 通过。
  - 核心 Node 测试 37/37 通过。
  - R034/R035/R036 时序回归均通过。
  - 新增 R037 快照顺序测试：引擎最小化在 `win.minimize()` 之前调用快照回调一次；用户最小化在 ShellWM 动画前调用一次。
  - `StageManagerAssetsTest`：BUILD SUCCESSFUL；`assembleRelease`：BUILD SUCCESSFUL（28s，116 tasks）。
- 交付：`app-release.apk` = `/Users/l/Desktop/LinuxHub-Myth-Hades.apk`，2026-12-19 21:15:58，1,942,749,483 字节，SHA-256 `57098b626006eb372427501742477ede9096721be43d5d3c058d34678c7fb0f2`；APK 内 `stage-runtime.js`、`stage-sidebar.js` 与源码逐字节一致，并含 `_prewarmCurrentStageSnapshots`、`setWindowSnapshotProvider`、`_captureWindowSnapshot`。
- 安装：`adb -s UKHMMB8PYTGECMNV install -r /Users/l/Desktop/LinuxHub-Myth-Hades.apk` 成功；`versionName=Myth-Hades`，`lastUpdateTime=2026-12-19 21:17:56`。安装后停止，真机打开新应用的最终预览效果由用户验证。未提交、未推送。

## R038 — 2026-12-19：最小化卡片拖出统一为放大恢复，并恢复长按拖动马达反馈

- 目标：把“最小化卡片拖拽”收回现有扩展的单一手势链路，不引入 Mutter 原生抓取/第二套状态；卡片移动即连续放大为窗口预览，拖回左侧条恢复最小化；点击最小化或桌面空白继续走现有收回链路。
- 实现：
  - `stage-layout.js`：新增纯函数 `resolveMinimizedDragPreview()` 与 `MINIMIZED_DRAG_GEOMETRY`，从卡片缩略图矩形连续插值到正常大窗口尺寸；预览跟随原始抓取点并限制在工作区内，只有移出侧栏并超过提交进度才允许恢复。
  - `stage-sidebar.js`：最小化卡片与普通卡片共用 `_beginCardPress` / `_updateDragVisuals` / `_settleDrag` 生命周期；移除最小化卡片跳过 `_attachDragMotion` / `_armDragPoll` / 拖动视觉的旧分支。拖动时以缩略图快照作为窗口预览并随指针放大；松手在桌面调用 `restoreMinimizedWindow(id, rect)`，拖回侧栏动画弹回并保持最小化；`_startDragSettle` 支持窗口预览矩形的缩放落位，取消拖动时回弹到原缩略图。
  - `stage-runtime.js`：`restoreMinimizedWindow(windowID, rect = null)` 支持拖出恢复矩形；在 `unminimize()` 前把窗口移到/调整到预览矩形，并让 `_pendingRestoreAnchors` 把同一矩形作为原生恢复锚点，避免先飞回侧栏；`_afterEngineTransition` 清理恢复锚点并把焦点交给被拖出的窗口。普通点击恢复仍走无 rect 的原有路径。
  - `WdTouchInput.kt`：长按识别与“长按后开始拖动”共用一个 `fireLongPressHaptic()`，每个手势只触发一次 `HapticFeedbackConstants.LONG_PRESS`，显式启用 `view.isHapticFeedbackEnabled = true`；长按出右键与长按拖拽使用同一手感，不再出现无反馈或重复震动。
  - 测试契约：`StageManagerAssetsTest.kt` 增加拖动辅助函数、恢复锚点、焦点交接和长按马达契约断言；`stage-manager-core.test.mjs` 新增 1 个拖拽几何测试。
- 验证：
  - 扩展目录全部 JS `node --input-type=module --check`：通过。
  - `node --test app/src/test/js/stage-manager-core.test.mjs`：38/38 通过。
  - R034、R035、R037 运行时回归：全部 PASS。
  - 新增 R038 运行时拖出恢复测试：恢复前 `move_resize_frame` 到预览矩形、`icon_geometry` 与 `unminimizeTarget` 均为预览矩形、460ms 后清空恢复锚点/焦点交接并聚焦窗口：PASS。
  - `./gradlew :app:testDebugUnitTest --tests com.doro.terminal.shell.linux.StageManagerAssetsTest`：BUILD SUCCESSFUL。
  - `./gradlew :app:assembleRelease`：BUILD SUCCESSFUL（1m2s，116 tasks）。
- 交付与安装：
  - 正式包 `app/build/outputs/apk/release/app-release.apk` = `/Users/l/Desktop/LinuxHub-Myth-Hades.apk`，1,942,753,563 字节，构建于 2026-12-19 21:30:20，`cmp` 相同；SHA-256 `99a4b631b10470be7695d7c9c914c79e8a4234283a498f9681665951bd694b91`。
  - APK 内核验：`stage-sidebar.js` 源码/包内 SHA-256 均为 `93cb33d3da28b42e299bb3f96f696fc717c349af129890232e7d0be3f00e5a7e`；`stage-runtime.js` 均为 `f9b67246cdabbf56732f96c0c48b8b0d2e974d29c24894b85ebcd6c6faa1800b`；`stage-layout.js` 均为 `febb98046089c960be0bbf382c7b879c313f106716c715f5922e142a0caaade3`。
  - `adb -s UKHMMB8PYTGECMNV install -r /Users/l/Desktop/LinuxHub-Myth-Hades.apk`：`Performing Streamed Install` / `Success`；手机确认 `versionName=Myth-Hades`、`lastUpdateTime=2026-12-19 21:32:25`。
- 未验证/下一步：真机拖出放大与松手恢复、拖回不恢复、点最小化/桌面空白收回、长按拖动马达手感的最终体感仍由用户验证；未提交、未推送。

## R039 — 2026-12-19：把后台 Stage 卡片也并入同一条拖出放大恢复链路

- 现场证据：R038 安装后用户拖拽仍不放大；截图显示左侧源卡片与中间浮动 ghost 均为约 150×100 的缩略图尺寸，ghost 随指针移动但尺寸不变。按源码分支核对，R038 只对带 `minimizedWindowID` 的用户最小化卡片启用了 `resolveMinimizedDragPreview`；从“打开第二个应用后旧窗口进入后台 Stage”产生的左侧卡片属于普通 `stripStages` 卡片，`minimizedWindowID` 为空，仍走旧的 `_createDragGhost` 排序路径。因此不是马达/输入没到，而是两张卡片类型没有真正统一。
- 修复：
  - `stage-sidebar.js`：`_beginCardPress` 为所有带窗口的卡片计算统一 `windowDragID` / `windowDragKind`（`minimized` 或 `stage`），`_updateDragVisuals`、`_cancelDragAnimated`、`_settleDrag` 全部按同一窗口预览链路处理；拖动任何左侧卡片都连续放大。松手在桌面时，`minimized` 调用 `restoreMinimizedWindow(id, rect)`，`stage` 调用新增的 `restoreStageAt(stageID, windowID, rect)`；松手仍在左侧栏时，后台 Stage 卡片保留原排序手势，用户最小化卡片弹回原位。
  - `stage-runtime.js`：新增 `restoreStageAt(stageID, windowID, rect)`，把目标 Stage 置为当前、将 front window 先 `move_resize_frame` 到拖出矩形、把同一矩形写入 `_pendingRestoreAnchors` 作为原生恢复锚点，并在恢复完成后把焦点交给该窗口；清除延迟恢复锚点和焦点交接。
  - 测试契约：`StageManagerAssetsTest.kt` 增加 `windowDragKind`、`restoreStageAt` 断言。
- 验证：
  - 6 个扩展 JS `node --check`：通过；`stage-manager-core.test.mjs` 38/38 通过。
  - R034、R035、R037、R038 运行时回归全部 PASS。
  - 新增 R039 后台 Stage 卡片运行时回归：目标 Stage 变成当前、front window 在恢复前移动到预览矩形、`icon_geometry`/`unminimizeTarget` 使用预览矩形、460ms 后清空锚点并聚焦：PASS。
  - `StageManagerAssetsTest`：BUILD SUCCESSFUL；`:app:assembleRelease`：BUILD SUCCESSFUL（33s，116 tasks）。
- 交付与安装：
  - `app/build/outputs/apk/release/app-release.apk` = `/Users/l/Desktop/LinuxHub-Myth-Hades.apk`，1,942,754,175 字节，构建于 2026-12-19 21:35:35，`cmp` 相同；SHA-256 `15bbc618bb151a3545cc13c4098b83a1a6cad7f5937458bf6ef424c55f6368e5`。
  - APK 内核对：`stage-sidebar.js` 源码/包内均为 `475dfc16b025c3b220076efda2b77c081f92e16e7a3b055475c94f924b4414ef`；`stage-runtime.js` 均为 `a49be689ab3175e6a6a13b8a4eaaea01fdaa121ab1501b9ceaebabe0a626e318`。
  - `adb -s UKHMMB8PYTGECMNV install -r /Users/l/Desktop/LinuxHub-Myth-Hades.apk`：`Success`；手机确认 `versionName=Myth-Hades`、`lastUpdateTime=2026-12-19 21:37:41`。
- 未验证：用户真机拖出放大、松手恢复、拖回不恢复及长按手感的最终体感待验收；未提交、未推送。

## R040 — 2026-12-19：拖出恢复落点收尾与用户验收

- 修复（仍是一套扩展链路，无新增拦截层）：
  - `stage-layout.js`：`resolveMinimizedDragPreview` 移除上/左边缘 clamp；预览的抓取点始终跟住指针，松手在哪窗口就恢复在哪，不再被强行吸到顶边/左边或贴合其他边。
  - `stage-sidebar.js`：拖拽轮询 50ms → 16ms，跟手连续放大；松手时用释放事件的最终坐标重算一次预览，快速甩动也不会用旧帧；拖拽 ghost 优先使用预热的真实窗口快照，不再拉伸 158×89 缩略图位图，画质与卡顿改善。
  - `stage-runtime.js`：拖出后台 Stage 卡片改为“把窗口并入当前 Stage”，不再切台，另一个可见窗口不再被最小化；拖出最小化卡片同样并入当前 Stage。点击卡片（无 rect）保持原切台行为。恢复前按 Mutter/Wayland 真实流程处理几何：先处理最大化窗口的 unmaximize configure，再发落点 configure，等到帧矩形真正生效（或超时兜底）才 `unminimize`，动画与最终位置一致，不再回跳到旧位置；恢复完成后兜底校正帧矩形并聚焦。
- 验证：
  - 6 个扩展 JS `node --check`：通过；`stage-manager-core.test.mjs`：38/38。
  - 运行时回归 R034/R035/R037/R038：PASS；新增 R040：后台 Stage 拖出并入当前 Stage 不最小化另一窗口、Wayland 异步 configure ack 等待、用户最小化卡片拖出并排恢复、普通点击仍切台、最大化 Wayland 双段 ack 等待：全部 PASS。
  - `StageManagerAssetsTest`：BUILD SUCCESSFUL；`:app:assembleRelease`：BUILD SUCCESSFUL（35s）。
- 交付与安装：
  - 正式包 `app/build/outputs/apk/release/app-release.apk` = `/Users/l/Desktop/LinuxHub-Myth-Hades.apk`，1,942,756,347 字节，构建于 2026-12-19 21:52:47，`cmp` 相同；SHA-256 `ff1f43a8b446ff46a5220f111dea9bcb4761412950a647f234bd7ca7cab640be`。
  - `adb -s UKHMMB8PYTGECMNV install -r`：`Success`；用户真机验收通过。
- 备份：`.work/stage-r040-drop-adopt/`；未提交、未推送。
