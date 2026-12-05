package com.java.myapplication

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.wd.DesktopKeys

/**
 * 桌面端功能键条（双指捏合呼出）。
 *
 * 用户口径（2026-12-05）：
 *  - **"缩小到很小的一个范围，别跟全屏一样"** → 不再 `fillMaxWidth`，整条 wrap content。
 *  - **"点键盘后没跟键盘一起往上走"** → 调用点 `imePadding()` 解决（本文件不管 inset）。
 *  - **"怎么还不是液态玻璃"**（第三次） → 见下面 [DesktopGlassPill] 那段长注释。
 *
 * 三条硬约束（不变）：
 * 1. **不顶掉**：点完一个键条还在。收起只有两种：再捏合一次，或点 ✕。
 * 2. **能和软键盘一起用**：不抢焦点、不调 IME。
 * 3. **能透出后面的桌面画面**：见体色说明，绝不铺不透明实心色。
 */
@Composable
internal fun DesktopKeyBar(
    shiftLocked: Boolean,
    ctrlLocked: Boolean,
    altLocked: Boolean,
    onShiftChanged: (Boolean) -> Unit,
    onCtrlChanged: (Boolean) -> Unit,
    onAltChanged: (Boolean) -> Unit,
    onKey: (Int) -> Unit,
    onShowKeyboard: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 第二排（Home/End/PgUp/PgDn/Del/方向键）默认收起：参考图只有一排。
    var expanded by rememberSaveable { mutableStateOf(false) }

    DesktopGlassPill(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DesktopKey("Esc", "发送 Escape") { onKey(DesktopKeys.KEY_ESCAPE) }
                DesktopKey("Tab", "发送 Tab") { onKey(DesktopKeys.KEY_TAB) }
                DesktopKey(
                    label = "Shift",
                    description = "切换 Shift 修饰键（锁住后下一个键带 Shift）",
                    selected = shiftLocked,
                ) { onShiftChanged(!shiftLocked) }
                DesktopKey(
                    label = "Ctrl",
                    description = "切换 Ctrl 修饰键",
                    selected = ctrlLocked,
                ) { onCtrlChanged(!ctrlLocked) }
                DesktopKey(
                    label = "Alt",
                    description = "切换 Alt 修饰键",
                    selected = altLocked,
                ) { onAltChanged(!altLocked) }
                DesktopKey("⌨", "打开手机软键盘（不会收起本按键条）") { onShowKeyboard() }
                DesktopKey(
                    label = if (expanded) "▾" else "▸",
                    description = if (expanded) "收起第二排按键" else "展开方向键与编辑键",
                    selected = expanded,
                ) { expanded = !expanded }
                DesktopKey("✕", "收起按键条") { onClose() }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DesktopKey("Home", "发送 Home") { onKey(DesktopKeys.KEY_HOME) }
                    DesktopKey("End", "发送 End") { onKey(DesktopKeys.KEY_END) }
                    DesktopKey("PgUp", "发送 PageUp，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_PAGE_UP)
                    }
                    DesktopKey("PgDn", "发送 PageDown，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_PAGE_DOWN)
                    }
                    DesktopKey("Del", "发送 Delete") { onKey(DesktopKeys.KEY_FORWARD_DEL) }
                    DesktopKey("◀", "方向键左，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_DPAD_LEFT)
                    }
                    DesktopKey("▲", "方向键上，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_DPAD_UP)
                    }
                    DesktopKey("▼", "方向键下，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_DPAD_DOWN)
                    }
                    DesktopKey("▶", "方向键右，长按连续", repeat = true) {
                        onKey(DesktopKeys.KEY_DPAD_RIGHT)
                    }
                }
            }
        }
    }
}

/**
 * 键条的玻璃壳。
 *
 * ## 为什么不能直接用库里的 `LiquidGlassSurface`（这块踩过三次）
 *
 * 库的玻璃（和本包 `GlassSurface` 一样）画的是 **backdrop 采样结果**：
 * `drawBackdrop { vibrancy(); blur(); lens() }` 把"录制下来的背景纹理"重新合成，
 * 产出的是一张**不透明**的图。采样到什么，就画成什么。
 *
 * `LiquidGlassScene` 给 **page 槽**提供的是 `baseBackdrop`（只有纯色底），
 * 只有 **overlay 槽**才拿 `combined(base, page)`。桌面页是 page 槽里的内容，
 * 所以它采到的是 `AppleCanvas` 那个浅白渐变 ⇒ 不管桌面实际是紫色壁纸还是视频，
 * 画出来都是一块**不透明浅白板**（真机截图已确认：紫色桌面上一条纯白块）。
 *
 * 更根本的是：桌面画面是 `SurfaceView`，它有自己的 surface，**永远录不进
 * Compose 的 backdrop**。就算把键条搬到 overlay 槽，那片区域录到的仍然是透明
 * ⇒ 仍然等于 `base` ⇒ 仍然是白板。所以"用 backdrop 玻璃 + 折射桌面画面"这条路
 * 在当前渲染结构下**不可能**成立（除非把 WD 的 SurfaceView 换成 TextureView，
 * 那是另一个量级、且会掉延迟的改动，不做）。
 *
 * ## 所以这里改成"真半透明"
 *
 * 不采样、不合成，直接把体色画成**半透明**，让下面的桌面画面真的透上来：
 *  - 体色：白 0.30 → 白 0.14 的竖向渐变（上亮下暗，玻璃的"受光面"）；
 *  - 1dp 高光边：白 0.85 → 白 0.28，透镜边缘那道光；
 *  - 外侧投影：黑 12%/20%，把玻璃从桌面上"抬起来"；
 *  - 圆角 20dp，和终端 KeyBar / 页面顶栏同一套形状语言。
 *
 * ⛔ 别把体色改成不透明（`alpha = 1f`）：那就是用户连否三次的"白板"。
 * ⛔ 别为了"折射"再塞一层 backdrop 玻璃：采不到画面，只会再压一层白。
 */
@Composable
private fun DesktopGlassPill(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .shadow(
                elevation = 8.dp,
                shape = shape,
                clip = false,
                ambientColor = Color(0x1F000000),
                spotColor = Color(0x33000000),
            )
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.14f))
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.85f), Color.White.copy(alpha = 0.28f))
                ),
                shape = shape,
            )
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        content()
    }
}

/**
 * 条上的一个键：**固定小尺寸**（32dp 高、最窄 38dp），不参与 `weight` 分配。
 *
 * 为什么不复用 `RowScope.ShortcutKey`：那个是给终端整条 KeyBar 用的
 * （`weight(1f)` + 38dp），在这条"wrap content 的小条"里 `weight` 没有意义。
 *
 * 按下反馈也不再走 `rememberLiquidPress`：那条同样依赖 backdrop 采样，
 * 在桌面这块采不到东西 ⇒ 按下去毫无反应。这里改成"轻微放大 + 内部提亮"。
 */
@Composable
private fun DesktopKey(
    label: String,
    description: String,
    repeat: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = lotusSpring(LotusSpringPreset.Snappy),
        label = "desktopKey",
    )
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .height(32.dp)
            .widthIn(min = 38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(
                when {
                    selected -> Color.White.copy(alpha = 0.62f)
                    pressed -> Color.White.copy(alpha = 0.38f)
                    else -> Color.Transparent
                },
                shape,
            )
            .terminalKeyInput(
                interaction = interaction,
                repeat = repeat,
                onPressChanged = {
                    if (it) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                onClick = { currentOnClick() },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
                this.selected = selected
                stateDescription = if (selected) "已锁定" else "未锁定"
                onClick(label = description) {
                    currentOnClick()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color(0xFF121214) else Color(0xFF1B1B1E),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
