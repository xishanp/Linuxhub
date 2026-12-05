package com.java.myapplication

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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

/**
 * 桌面端功能键条（双指捏合呼出）。
 *
 * ## 视觉口径 = 参考图 截屏 2026-12-05 19.35.59（用户第三次纠正后定稿）
 *
 * 参考图的真实形态（放大截图确认过，别凭印象）：
 *  - **两条独立的横条**，不是一块两行的板子；中间留一条细缝；
 *  - **直角矩形**（圆角≈0），不是胶囊；
 *  - 每条内部：文字键均匀排开、无底无框，只有最左一个**紫色实心方块图标键**；
 *  - 底色是浅灰白、半透明，能透出桌面画面；没有边框、没有投影。
 *
 * 用户改动：**图标（⌨ / ✕）从左端挪到右端**（"键盘和叉叉放最右边，别放左边"），
 * 其余键位沿用参考图；空格键内容按我们要的功能补齐（Alt / Del 参考图没有）。
 *
 * ## 配色：用"里面"的紫色，不是外层 App 的浅灰
 *
 * 用户："我们主题这里面不是紫色吗？外面跟里面不互通，那里面不应该就用紫色的。"
 * 所以底色走**偏紫的浅白半透明**，图标键用桌面壁纸那支紫（[DeskAccent]）。
 * 不再借用 `AppleCanvas` / `AppleInk` 那套外层 token。
 *
 * ## 为什么不是真玻璃
 *
 * 库的液态玻璃画的是 backdrop 采样结果（不透明）。桌面是 SurfaceView，录不进
 * Compose 的 backdrop：page 槽采到浅底⇒白板，overlay 槽采到黑底⇒黑板。两条都试过。
 * 结论：这里只做"半透明 + 直角 + 紫色图标"，不再塞 backdrop 玻璃。
 */
/** 桌面壁纸那支紫（GNOME 默认壁纸的强调色），图标键用它。 */
private val DeskAccent = Color(0xFF7C4DFF)

/** 键条底：偏紫的浅白，半透明，透出桌面。 */
private val DeskBarFill = Color(0xFFF2EDF6)

/** 键条上的文字。 */
private val DeskBarInk = Color(0xFF2B2530)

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
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        DesktopKeyRow {
            DesktopKey("Esc", "发送 Escape") { onKey(DesktopKeys.KEY_ESCAPE) }
            DesktopKey("Tab", "发送 Tab") { onKey(DesktopKeys.KEY_TAB) }
            DesktopKey(
                label = "Shift",
                description = "切换 Shift 修饰键（锁住后下一个键带 Shift）",
                selected = shiftLocked,
            ) { onShiftChanged(!shiftLocked) }
            DesktopKey("Home", "发送 Home") { onKey(DesktopKeys.KEY_HOME) }
            DesktopKey("▲", "方向键上，长按连续", repeat = true) {
                onKey(DesktopKeys.KEY_DPAD_UP)
            }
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

        DesktopKeyRow {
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

/** 参考图里的"条"：直角矩形、浅紫白半透明、无边框无投影、内部均匀排键。 */
@Composable
private fun DesktopKeyRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(DeskBarFill.copy(alpha = 0.66f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

/**
 * 一个键：28dp 高、最窄 44dp、11sp。
 *
 * [icon] = 参考图里那种**紫色实心方块**（⌨ / ✕ 用），里面有反白字形；
 * 其余键静止态完全无底无框，只有文字。选中（Shift/Ctrl/Alt 锁住）给淡紫底。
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
    val shape = RoundedCornerShape(if (icon) 5.dp else 3.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = lotusSpring(LotusSpringPreset.Snappy),
        label = "desktopKey",
    )
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .then(if (icon) Modifier.size(24.dp) else Modifier.height(28.dp).widthIn(min = 44.dp))
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(
                when {
                    icon -> DeskAccent
                    selected -> DeskAccent.copy(alpha = 0.18f)
                    pressed -> DeskAccent.copy(alpha = 0.10f)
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
            color = if (icon) Color.White else DeskBarInk,
            fontSize = if (icon) 12.sp else 11.sp,
            fontWeight = if (icon || selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
