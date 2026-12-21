# Apple Stage Manager 操作逻辑（唯一体验基线）

- 来源：Apple Stage Manager 的公开行为与社区逆向资料（下称「逆向文档」）+ macOS 实际行为。
- 标签：`FACT(逆向)` = 逆向文档有字段/常量/反编译证据；`OBS(macOS)` = macOS 上的可观察行为；
  `UNKNOWN` = 两边都没定论，实现时明确标注假设。
- 本文只写「用户操作 → 系统响应」的操作逻辑，不写 GNOME 接入细节。任何实现（含 GNOME Shell 46 桥）
  都必须按本文行为对齐；GNOME 扩展只是承载，不得反过来决定逻辑。

## 1. 对象模型（FACT(逆向)）

| 对象 | 含义 | 逆向证据 |
|---|---|---|
| UserWindowSet / Stage | 用户看到的一个「台」：一组同屏显示的窗口 | `StageManagerUserWindowSet`、`windowSetIdentifierToWindowIdentifiers` |
| GroupWindowSet | 按 app 自动分组的窗口集合（同 app 的窗口自然成群） | `StageManagerGroupWindowSet`、`AppWindowGroupingBehavior` |
| Stage（中央区） | 当前台：这些窗口在屏幕中间可见 | `stageOutputModel`、`currentStage` |
| Strip（左侧条） | 其它最近台的缩略图列，竖向排列 | `stripOutputModel`、`leftStrip*` 112 个偏好 |
| Pile | 一个台里最多 3 个窗口的堆叠缩略 | `leftStripPileMaximumWindowCount=3`、`resolvePileStackLayout` |
| Minimized window | 用户按最小化后进入条里的窗口（与台并排，不再单独成台） | `StageManagerMinimizationBehavior` 默认 `strip` |
| EmptyStage | 「点桌面」产生的空台（桌面窥视） | `enableStageManagerClickToEmptyStage`（默认 true）、`EmptyStageOverride` |

- 默认 `appWindowGroupingBehavior = allWindows`（本机 UserDefaults 实测 1）：一个 app 的窗口归到同一个台。
- 默认 `stageManagerMinimizationBehavior = strip`：最小化进条，不进 Dock。
- 默认 `leftStripReplacementOrder = leastRecentUsed`（条里最近使用顺序）。`shouldPersistLeftStripOrdering = true`（默认 true）。

## 2. 开关（FACT(逆向)）

- 总开关键：`GloballyEnabled`（= `enableStageManagerGlobally`，默认 false），
  `stageManagerEverEnabled`（只记录曾开启）。
- 触发：`stageManagerEnablementChanged` → `enterStageManager` / `exitStageManager` 两个 transition。
- 入口：macOS 是控制中心卡片（我们：右上角状态栏 → 控制中心 → 与「暗色模式」并排的「台前调度」卡片）。
- 进入时：`activeStageManagerSpaces` → 按 space 建 Stage/Strip/Pile，`fromStageOutput → toStageOutput`。
- 退出时：窗口回到普通桌面布局（不丢窗口、不改变最小化语义）。

## 3. 一次「开启之后」的完整行为

### 3.1 进入台前调度（OBS(macOS) + FACT(逆向)）
1. 当前已打开的窗口按 app 分成台；最近的台在中央，其余在左侧条（最多 `leftStripMaximumRowCount=6` 行，
   最少 `leftStripMinimumRowCount=4` 行的容量；实际项数由「最近台数」决定）。
2. 中央台的所有窗口保留可见（不是只显示最上面那个；同台多窗口是并排/重叠可见的）。
3. 左侧条每个缩略图 = 一个台的 pile：最多 3 个窗口缩略，堆叠步进 `leftStripStackDepthStepValue=0.1`。

### 3.2 点击中央窗口（OBS(macOS)）
- 聚焦该窗口；同一台其它窗口保留在原位（不最小化、不回条）。
- 焦点切换不改变台归属。

### 3.3 点击左侧条缩略图（切换台）（OBS(macOS) + FACT(逆向)）
- 被点的台成为当前台：它的窗口进中央，原当前台整体缩回左侧条成为缩略图。
- 原台窗口不是「用户最小化」：它们进条但保持窗口状态，切回来即恢复。
- 点击缩略图有按压缩放：`stripClickDownScaleDistance=16` → 按压缩放 `(s-16)/s`，
  `stripClickSessionTimeout=1.25s`（一次点击会话的超时）。
- 悬停放大：`stripHoverScaleDistance=16` → 悬停缩放 `(s+16)/s`；悬停 app 图标另算：
  `appIconHoverScaleDistance=5` → `(40+5)/40 = 1.125`。
  「选中内容放大点内容」= 悬停缩略图内容放大；「到图标放大点图标」= 悬停 app 图标只放大图标。

### 3.4 点击桌面空白（OBS(macOS)；逆向：`enableStageManagerClickToEmptyStage=true`）
- **只点桌面空白才触发**：当前台全部窗口缩回左侧条（全部成为台前调度条的一部分），
  中央留空桌面；再点一次空白 → 原来那一台回到中央（还原）。
- 逆向里这是一个 `desktopClick` 事件（`FUN_100243308` 的 23 个事件类型之一），
  对应 `EmptyStage` + `desktopPeek`。
- **点 Dock / 顶栏 / 菜单 / 自己的条 不属于桌面空白**，绝不能触发任何台前调度操作。
- 点 DING 桌面图标（主目录/回收站）不触发：只有图标格以外的空白才算。
- 状态：`emptyStagePeek` 只保留一个；再点恢复用的是 `_emptyReturnStageID`。

### 3.5 最小化（OBS(macOS) + FACT(逆向)）
- 黄色按钮 → `minimization` 事件；默认行为 `strip`：窗口进入左侧条（底部）成为卡片。
- 最小化卡片要和普通台缩略图**同一外观**（同尺寸、同圆角、同 app 图标位置），不是缩小版。
- 点击最小化卡片 → 该窗口恢复到当前台并聚焦（不改变台归属）。
- `stripBottom` / `dock` 枚举存在但默认不用。

### 3.6 关闭窗口 / 最后一个窗口（OBS(macOS)）
- 关闭窗口：从台里移除；台空 → 台消失，条里对应缩略图消失。
- 关闭的是当前台最后一个窗口 → 当前台变为空；最近的其它台成为当前台。

### 3.7 新窗口 / 打开应用（OBS(macOS) + FACT(逆向)）
- 同一 app 在当前台已有窗口 → 新窗口加入当前台（`AppWindowGroupingBehavior=allWindows`）。
- 打开一个不在当前台的 app → 该 app 的台成为当前台（其余台进条）；
  同一 app 在别的台已有窗口 → 激活那个台（不新建台）。
- `enableAutomaticNewWindowAddToWindowSet`：是否自动加入当前 window set。

### 3.8 拖拽（FACT(逆向) 数值 + OBS(macOS)）
- 把窗口拖向左侧条：越过阈值即视为「进入条」：
  - 触发阈值 `180pt`（`1004b90e8/f0`：条边界 ±180）。
  - 进度 `progress = clamp(1 - 距离/140, 0, 1)`（`1004b90e0 = -140`）。
  - 拖拽落点：`x = rectA.x`，`y = centerY(A) - halfHeight(B)`（`0x1004055ed`，`dragDropPosition`）。
  - 拖到某缩略图上 → 窗口并入该台（`StageManagerStripStageWindowDragModifierComponent`）。
  - 拖到条空白/新位置 → 从当前台脱离为新台。
- 条内拖拽排序：`shouldPersistLeftStripOrdering`（默认 true），顺序持久化。
- 拖拽落定：`StageManagerWindowDragSettleTransitionModifierComponent` 做落定转场。
- 边缘热区：左右边缘 `300pt` 进入平铺热区（`1004b9108/110`，`enableTilingByEdgeDrag` 默认 true），
  与台前调度拖拽共用热区机制。

### 3.9 桌面向左滑动 / 边缘出现条（OBS(macOS) + FACT(逆向)）
- `autoHide` 默认 false（条常显）；`autoHideWhenOccluded=true`（被窗口遮挡时隐藏）；
  `autoHideDelay=0.15s`、`autoHideOverlapThreshold=30pt`、`hiddenStripPeekWidth=0`。
- 选中/点击窗口时条会被遮挡 → 走 `prefersHiddenWhenOccluded` 路径（overlap > 30pt 时隐藏）。
- 鼠标贴左边缘 → `edgeEnterDetectComponent` 显示条（`prolongedMouseEdgeEnterDelayInterval` 延时）。

### 3.10 全屏 / 最大化 / 工作区 / 锁屏（OBS(macOS)）
- 全屏窗口占满屏幕时条隐藏（`fullscreen → visible=false`）。
- 退出全屏 → 回到进入前的台。
- 最大化是窗口自身状态，不切台。
- 切工作区：每个工作区独立一套台/条。
- 锁屏/解锁：状态保存并恢复（`StageManagerScreenLockScalePhasedTransitionInternalModifier`）。

### 3.11 键盘（FACT(逆向) 命令名）
- `StageManagerGlobalCycleForward` / `Backward`（全局上台/下台循环）。
- `StageManagerFrontmostAppCycleForward` / `Backward`（前台 app 的窗口循环）。
- `ToggleStageManager`、`toggleStageManagerSingleWindowForApp`。
- `stageManagerWindowCycle` / `windowCycle` 事件类型。

### 3.12 点击桌面/图标/条 的判定优先级（实现必须遵守）
1. 点在条卡片上 → 条操作（点击/拖拽/悬停）。
2. 点在任意可见窗口上 → 窗口操作（聚焦/拖拽）。
3. 点在 DING 桌面图标格上 → 桌面图标操作。
4. 点在 Shell UI（顶栏、Dock、菜单、条面板）→ 不参与台前调度。
5. 剩下（DING 桌面窗口的空白区域 / 壁纸）→ 桌面空白点击 → 触发 `toggleEmptyStage()`。

## 4. 布局与视觉常量（FACT(逆向)）

| 项 | 值 |
|---|---|
| itemWidth / itemHeight / maximumItemHeight | 170 / 170 / 160 |
| preferredMinimumItemHeight / absoluteMinimumItemHeight | 96 / 160 |
| leftStripEdgeHorizontalInset | 30 |
| leftStripPileVerticalSpacing | 30 |
| leftStripStackDepthStepValue | 0.1 |
| leftStripPileMaximumWindowCount | 3 |
| leftStripMinimumRowCount / maximumRowCount | 4 / 6 |
| stripCornerRadius | 16 |
| appIconSize / appIconVariantSize | 40 / 128 |
| leftStripAppIconLeftOffset / BottomOffset | -10 / 10 |
| leftStripAppIconTwoIconHorizontalSpacing / ThreeIcon… | -4 / -22 |
| pileRotation / pilePerspectiveDistance | 75° / -1750 |
| stripHoverScaleDistance / stripClickDownScaleDistance | 16 / 16 |
| stripClickSessionTimeout | 1.25 s |
| appIconHoverScaleDistance | 5 |
| autoHideDelay / autoHideOverlapThreshold | 0.15 s / 30 |
| 拖拽阈值 / 进度分母 / 边缘热区 | 180 / 140 / 300 |
| Stage Frame 水平 inset | `ceil(w×0.66) + 30 + 4` |
| 透视距离表 | 1440×900→-1475 / 1592×982→-1550 / 1728×1117→-1750 / 2560×1440→-3000 |
| 弹簧 | ω=2π/response；damping=2ω·dampingRatio |
| transition 进度 | `clamp(elapsed × (dur/0.2), 0, dur)`（逆向 §CP/§DT） |

缩放公式（逆向 §BM）：
- strip 悬停：`(s + 16) / s`；strip 按下：`(s - 16) / s`。
- app 图标悬停：`(40 + 5) / 40 = 1.125`。
- 动画速度倍率 `animationSpeed` 默认 1.0。

## 5. 「哪些还没被逆向出来」的边界（UNKNOWN，不要瞎编）
- strip 行数/项高的「选择算法」没有显式公式（逆向 §DW/§EC：全二进制无 INT_DIV/INT_REM）。
- pile 3D 矩阵具体乘子；窗口 frame 的逐项公式（只有 inset 公式）。
- 各 transition 的具体曲线（只知 0.2s 线性 + 弹簧模型）。
- 桌面空白的「peek」具体动画（只有事件名 `desktopClick` / `emptyStagePeek`）。

## 6. LinuxHub GNOME Shell 46 扩展实现对照

| # | 项目 | 现状 | 应改为 |
|---|---|---|---|
| 1 | 条被裁一半、图标缺角 | 卡片没居中（CSS padding 未生效）；iconRow 被 set_width 裁 | 已改：child `x_align=CENTER`，去掉宽度裁剪 |
| 2 | 悬停放大 | 只有卡片 hover；app 图标 reactive=false 无 hover | 已加：图标 hover 用 `appIconHoverScale` |
| 3 | 点桌面空白 | `_isOnBackground` 新版把「无 Meta.Window」误当桌面 → 连 Dock 也触发 | 已改：只有 DING 桌面窗口空白区 / 壁纸组算桌面；Shell UI 一律 false |
| 4 | Dock 点击误触发 | 同上 | 同上，已修 |
| 5 | 控制中心卡片文案 | 有「已开启/已关闭」 | 已去掉，与暗色模式卡片一致 |
| 6 | 最小化卡片样式 | 已与普通卡片同一 `_buildCard` | 保持 |
| 7 | 动画锚点 | 用 `set_icon_geometry` 让 GNOME minimize 飞向条卡片 | 后续改成 Apple 式缩放到条卡片（不依赖 Dock 动画） |
| 8 | 拖拽放大（拖向条时条展开/选定台放大） | 已按 §3.8 阈值 180 / 进度 140 接入 | 持续做真机体感验收 |
| 9 | 拖拽窗口入条合并 / 拖出成新台 | 有 `_settleDrag`，但没按 180/140 几何 | 按 §3.8 重做 |
| 10 | 同台多窗口「都可见」 | 主要靠 `_syncWorkspaceVisibility` 反最小化 | 每次切台要保证当前台全部窗口 unminimize |
| 11 | 新窗口/打开 app 的归属 | `addWindow(activate:true)` 会切到 app 的旧台 | 确认与 §3.7 一致（打开 app→其台成为当前台） |
| 12 | 全屏隐藏条 | 有 `_isFullscreen` 判断 | 保持 |
| 13 | 条 autoHide | 默认 false | 保持（与 Apple 默认一致） |
