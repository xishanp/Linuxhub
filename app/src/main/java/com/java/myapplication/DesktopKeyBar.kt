package com.java.myapplication

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
 * ## 视觉口径（2026-12-05 用户定稿）
 *
 * 参考图 `截屏2026-12-05 19.10.42.png`：屏幕底部居中一小条胶囊，单排文字键，
 * 浅色半透明底、圆角、几乎无边框无投影，唯一有填充的是一个主题色方块键。
 *
 * 用户要求：
 *  - **"形状做得跟那个图片一模一样"** → 胶囊（大圆角）、横向 wrap content、贴底居中。
 *  - **"默认就做两行"** → 不展开/不收起，两行常驻；靠**缩小键尺寸**（28dp 高 / 11sp）
 *    把两行塞进和参考图一样窄的一条里。
 *  - **"背景加点透明"** → 用 [AppleCanvas] 半透明，透出后面的桌面画面。
 *  - **"适配我们的主题颜色"** → 只用 App 的 token（AppleCanvas / AppleInk /
 *    AppleSecondary / AppleHairline），不引入新色号。
 *
 * ## 为什么不是真玻璃（别再往回调）
 *
 * 库里的液态玻璃（`LiquidGlassSurface`）画的是 backdrop 采样结果 —— 一张**不透明**合成图。
 * 桌面画面是 `SurfaceView`，独立 surface，录不进 Compose 的 backdrop：
 * page 槽采样到浅色底 ⇒ 白板；overlay 槽采样到 page 的黑底 ⇒ 黑板。两条都试过，用户否掉。
 * 所以这里走"自绘半透明"，形状/配色对齐参考图，绝不再塞 backdrop 玻璃。
 *
 * ## 三条硬约束（不变）
 *
 * 1. 不顶掉：点完一个键条还在，只有捏合或 ✕ 收起。
 * 2. 不抢焦点、不调 IME，能和软键盘同时存在（IME 上移由调用点的 `imePadding()` 负责）。
 * 3. 不复用 `rowPress` / `rememberLiquidPress`（它们也依赖 backdrop 采样，在这儿没有反馈）。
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
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            // 参考图几乎看不出投影，只给一点点把胶囊从桌面上"抬"起来。
            .shadow(
                elevation = 3.dp,
                shape = shape,
                clip = false,
                ambientColor = Color(0x14000000),
                spotColor = Color(0x22000000),
            )
            .clip(shape)
            .background(AppleCanvas.copy(alpha = 0.78f))
            .border(1.dp, AppleHairline.copy(alpha = 0.55f), shape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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
                DesktopKey(
                    label = "⌨",
                    description = "打开手机软键盘（不会收起本按键条）",
                    filled = true,
                ) { onShowKeyboard() }
                DesktopKey("✕", "收起按键条") { onClose() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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

/**
 * 条上的一个键：28dp 高、最窄 32dp、11sp 字。
 *
 * [filled] 只有 ⌨ 用（参考图里唯一有底的键）：用主题墨色填底 + 反白字形，
 * 一眼就能找到"叫键盘"的入口；其余键在静止态完全无底无框，和参考图一致。
 */
@Composable
private fun DesktopKey(
    label: String,
    description: String,
    repeat: Boolean = false,
    selected: Boolean = false,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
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
            .height(28.dp)
            .widthIn(min = 32.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(
                when {
                    selected -> AppleInk.copy(alpha = 0.14f)
                    pressed -> AppleInk.copy(alpha = 0.09f)
                    filled -> AppleInk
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
            color = when {
                filled -> Color.White
                selected -> AppleInk
                else -> AppleInk
            },
            fontSize = 11.sp,
            fontWeight = if (selected || filled) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp),
        )
    }
}
