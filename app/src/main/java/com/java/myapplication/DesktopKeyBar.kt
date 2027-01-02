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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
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

private data class DesktopBarColors(
    val accent: Color,
    val ink: Color,
    val container: Color,
    val keyShape: RoundedCornerShape,
    val containerShape: RoundedCornerShape,
    val tintedBackground: Color,
    val selectedBackground: Color,
    val pressedBackground: Color,
    val selectedContent: Color,
    val tintedContent: Color,
    val danger: Color,
)

private val LocalDesktopBarColors = staticCompositionLocalOf {
    DesktopBarColors(
        accent = DeskAccent,
        ink = DeskBarInk,
        container = DeskBarFill.copy(alpha = 0.42f),
        keyShape = RoundedCornerShape(4.dp),
        containerShape = RoundedCornerShape(3.dp),
        tintedBackground = DeskAccent.copy(alpha = 0.18f),
        selectedBackground = DeskAccent.copy(alpha = 0.26f),
        pressedBackground = DeskAccent.copy(alpha = 0.12f),
        selectedContent = DeskBarInk,
        tintedContent = DeskBarInk,
        danger = DeskAccent,
    )
}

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
 * - 图标键（⌨ / ✕）是紫色实心方块，放在**最右**（参考图里在左端，用户要求挪到右边）；
 *   最右一列永远留给 ⌨（上）/ ✕（下）。不再有回车键 —— 用户要求去掉，回车走系统
 *   输入法/硬件键盘，键条里不再占那一大块紫色。
 * - 方向键用 Google Material Icons 官方矢量（res/drawable/ic_keyboard_arrow_*），
 *   不再手绘 Canvas 箭头。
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
    val barColors = if (isMaterial3Ui) {
        DesktopBarColors(
            accent = MaterialTheme.colorScheme.primary,
            ink = MaterialTheme.colorScheme.onSurface,
            container = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
            keyShape = RoundedCornerShape(10.dp),
            containerShape = RoundedCornerShape(18.dp),
            tintedBackground = MaterialTheme.colorScheme.primaryContainer,
            selectedBackground = MaterialTheme.colorScheme.primary,
            pressedBackground = MaterialTheme.colorScheme.surfaceContainerHighest,
            selectedContent = MaterialTheme.colorScheme.onPrimary,
            tintedContent = MaterialTheme.colorScheme.onPrimaryContainer,
            danger = MaterialTheme.colorScheme.error,
        )
    } else {
        LocalDesktopBarColors.current
    }
    CompositionLocalProvider(LocalDesktopBarColors provides barColors) {
    Box(
        modifier = modifier
            .clip(barColors.containerShape)
            .background(barColors.container, barColors.containerShape)
            .padding(horizontal = if (isMaterial3Ui) 8.dp else 6.dp, vertical = if (isMaterial3Ui) 6.dp else 4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            // 第 1–7 列：两行逐列对齐（↑ 正对 ↓，← 正对 Home…）。
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    DesktopKey("Esc", tr(R.string.ui_key_send_escape)) { onKey(DesktopKeys.KEY_ESCAPE) }
                    DesktopKey("Tab", tr(R.string.ui_key_send_tab)) { onKey(DesktopKeys.KEY_TAB) }
                    DesktopKey(
                        label = "Shift",
                        description = tr(R.string.ui_key_shift_description),
                        selected = shiftLocked,
                    ) { onShiftChanged(!shiftLocked) }
                    DesktopKey("Home", tr(R.string.ui_key_send_home)) { onKey(DesktopKeys.KEY_HOME) }
                    // 方向键：Google Material Icons（官方开源的 keyboard_arrow_*），
                    // 不再自己画 Canvas 箭头。
                    DesktopKey(
                        label = "",
                        description = tr(R.string.ui_key_dpad_up_repeat),
                        repeat = true,
                        icon = R.drawable.ic_keyboard_arrow_up,
                    ) { onKey(DesktopKeys.KEY_DPAD_UP) }
                    DesktopKey("End", tr(R.string.ui_key_send_end)) { onKey(DesktopKeys.KEY_END) }
                    DesktopKey("PgUp", tr(R.string.ui_key_send_pgup_repeat), repeat = true) {
                        onKey(DesktopKeys.KEY_PAGE_UP)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    DesktopKey(
                        label = "Alt",
                        description = tr(R.string.ui_key_alt_description),
                        selected = altLocked,
                    ) { onAltChanged(!altLocked) }
                    DesktopKey(
                        label = "Ctrl",
                        description = tr(R.string.ui_key_ctrl_description),
                        selected = ctrlLocked,
                    ) { onCtrlChanged(!ctrlLocked) }
                    DesktopKey("Del", tr(R.string.ui_key_send_delete)) { onKey(DesktopKeys.KEY_FORWARD_DEL) }
                    DesktopKey(
                        label = "",
                        description = tr(R.string.ui_key_dpad_left_repeat),
                        repeat = true,
                        icon = R.drawable.ic_keyboard_arrow_left,
                    ) { onKey(DesktopKeys.KEY_DPAD_LEFT) }
                    DesktopKey(
                        label = "",
                        description = tr(R.string.ui_key_dpad_down_repeat),
                        repeat = true,
                        icon = R.drawable.ic_keyboard_arrow_down,
                    ) { onKey(DesktopKeys.KEY_DPAD_DOWN) }
                    DesktopKey(
                        label = "",
                        description = tr(R.string.ui_key_dpad_right_repeat),
                        repeat = true,
                        icon = R.drawable.ic_keyboard_arrow_right,
                    ) { onKey(DesktopKeys.KEY_DPAD_RIGHT) }
                    DesktopKey("PgDn", tr(R.string.ui_key_send_pgdn_repeat), repeat = true) {
                        onKey(DesktopKeys.KEY_PAGE_DOWN)
                    }
                }
            }

            // 最右一列：上 ⌨ 下 ✕，保持在最边边。回车已按用户要求去掉。
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                DesktopKey(
                    label = "⌨",
                    description = tr(R.string.ui_key_show_keyboard),
                    tinted = true,
                ) { onShowKeyboard() }
                DesktopKey("✕", tr(R.string.ui_key_bar_close), accent = true) { onClose() }
            }
        }
    }
    }
}

/**
 * 一个键：**固定 [CellWidth] × [CellHeight]**，两行同列对齐全靠它。
 *
 * [tinted] = ⌨ 用：常驻淡紫底（Ctrl 选中态那个淡底）。
 * [accent] = ✕ 用：纯紫字符，完全无底。
 * [icon] = 谷歌 Material Icons 的矢量资源（方向键）。
 */
@Composable
private fun DesktopKey(
    label: String,
    description: String,
    repeat: Boolean = false,
    selected: Boolean = false,
    tinted: Boolean = false,
    accent: Boolean = false,
    icon: Int? = null,
    width: Dp = CellWidth,
    height: Dp = CellHeight,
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
    val colors = LocalDesktopBarColors.current

    val keyShape = colors.keyShape
    Box(
        modifier = Modifier
            .size(width, height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width, height)
                .clip(keyShape)
                .background(
                    when {
                        // ⌨ / ✕：常驻强调底；选中/按下都走主题色。
                        tinted -> colors.tintedBackground
                        selected -> colors.selectedBackground
                        pressed -> colors.pressedBackground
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
                    stateDescription = if (selected) tr(R.string.ui_key_locked) else tr(R.string.ui_key_unlocked)
                    onClick(label = description) {
                        currentOnClick()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Icon(
                    painter = painterResource(id = icon),
                    contentDescription = null,
                    tint = if (selected) colors.selectedContent else colors.ink,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    text = label,
                    color = when {
                        accent -> colors.danger
                        selected -> colors.selectedContent
                        tinted -> colors.tintedContent
                        else -> colors.ink
                    },
                    fontSize = if (tinted) 12.sp else 11.sp,
                    fontWeight = if (tinted || accent || selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}
