package com.java.myapplication

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** 桌面壁纸那支紫（GNOME 默认壁纸的强调色），图标键用它。 */
private val DeskAccent = Color(0xFF7C4DFF)

/** 键条底：偏紫的浅白，半透明（0.42，能透出桌面画面）。 */
private val DeskBarFill = Color(0xFFF2EDF6)

/** 键条上的文字。 */
private val DeskBarInk = Color(0xFF2B2530)

/** 每格固定宽 —— 两行必须同宽同列，▲ 才能正对 ▼。 */
private val CellWidth = 46.dp
private val CellHeight = 28.dp

/**
 * 桌面端功能键条（双指捏合呼出）。
 *
 * ## 形态（参考图 截屏 2026-12-05 19.35 放大核对后定稿）
 *
 * - **一块**直角矩形板（圆角 3dp），**不是**两条独立的条；两行紧贴在一块板上，
 *   行间不留缝、不画分隔线（用户："上下不能有那种括号"）。
 * - 底色：偏紫浅白 × 0.42 半透明，透出下面的视频画面；无边框、无投影。
 * - 两行**列对齐**：每格固定 [CellWidth]，所以 ▲ 正上方正对 ▼（用户要求
 *   "上下在同一线上"，因此 Home 与 ▲ 调换了位置）。
 * - 图标键（⌨ / ✕）是紫色实心方块，放在**最右**（参考图里在左端，用户要求挪到右边）。
 *
 * ## 配色
 *
 * 用"里面"（桌面）的紫，不借用外层 App 的 AppleCanvas / AppleInk。
 *
 * ## 为什么不是真玻璃
 *
 * 库的液态玻璃画的是 backdrop 采样结果（不透明图）。桌面是 SurfaceView，录不进
 * Compose 的 backdrop：page 槽采到浅底⇒白板，overlay 槽采到黑底⇒黑板。两条都试过。
 * 这里只做半透明，不再塞 backdrop 玻璃。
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
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(3.dp))
            .background(DeskBarFill.copy(alpha = 0.42f))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                DesktopKey("Esc", "发送 Escape") { onKey(DesktopKeys.KEY_ESCAPE) }
                DesktopKey("Tab", "发送 Tab") { onKey(DesktopKeys.KEY_TAB) }
                DesktopKey(
                    label = "Shift",
                    description = "切换 Shift 修饰键（锁住后下一个键带 Shift）",
                    selected = shiftLocked,
                ) { onShiftChanged(!shiftLocked) }
                // ↑ 在这里（Home 让位），正对下行的 ▼。
                DesktopKey("▲", "方向键上，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_DPAD_UP)
                }
                DesktopKey("Home", "发送 Home") { onKey(DesktopKeys.KEY_HOME) }
                DesktopKey("End", "发送 End") { onKey(DesktopKeys.KEY_END) }
                DesktopKey("PgUp", "发送 PageUp，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_PAGE_UP)
                }
                DesktopKey(
                    label = "⌨",
                    description = "打开手机软键盘（不会收起本按键条）",
                    icon = true,
                ) { onShowKeyboard() }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                DesktopKey(
                    label = "Alt",
                    description = "切换 Alt 修饰键",
                    selected = altLocked,
                ) { onAltChanged(!altLocked) }
                DesktopKey(
                    label = "Ctrl",
                    description = "切换 Ctrl 修饰键",
                    selected = ctrlLocked,
                ) { onCtrlChanged(!ctrlLocked) }
                DesktopKey("◀", "方向键左，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_DPAD_LEFT)
                }
                DesktopKey("▼", "方向键下，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_DPAD_DOWN)
                }
                DesktopKey("▶", "方向键右，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_DPAD_RIGHT)
                }
                DesktopKey("Del", "发送 Delete") { onKey(DesktopKeys.KEY_FORWARD_DEL) }
                DesktopKey("PgDn", "发送 PageDown，长按连续", repeat = true) {
                    onKey(DesktopKeys.KEY_PAGE_DOWN)
                }
                DesktopKey("✕", "收起按键条", icon = true) { onClose() }
            }
        }
    }
}

/**
 * 一个键：**固定 [CellWidth] × [CellHeight]**，两行同列对齐全靠它。
 *
 * [icon] = 参考图里那种紫色实心方块（⌨ / ✕），方块本身 24dp，居中放进 46dp 的格子里，
 * 这样图标和文字键的格子一样宽，列才不会错位。
 */
@Composable
private fun DesktopKey(
    label: String,
    description: String,
    repeat: Boolean = false,
    selected: Boolean = false,
    icon: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = lotusSpring(LotusSpringPreset.Snappy),
        label = "desktopKey",
    )
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)

    val keyShape = RoundedCornerShape(if (icon) 5.dp else 3.dp)
    Box(
        modifier = Modifier
            .size(CellWidth, CellHeight)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(if (icon) 24.dp else CellWidth, CellHeight)
                .clip(keyShape)
                .background(
                    when {
                        icon -> DeskAccent
                        selected -> DeskAccent.copy(alpha = 0.18f)
                        pressed -> DeskAccent.copy(alpha = 0.10f)
                        else -> Color.Transparent
                    },
                    keyShape,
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
                color = if (icon) Color.White else DeskBarInk,
                fontSize = if (icon) 12.sp else 11.sp,
                fontWeight = if (icon || selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}
