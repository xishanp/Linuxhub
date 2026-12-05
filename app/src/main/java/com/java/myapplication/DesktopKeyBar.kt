package com.java.myapplication

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.material3.Text
import ai.lotus.liquidglass.LiquidGlassSurface
import ai.lotus.liquidglass.rememberLiquidPress
import com.doro.terminal.shell.wd.DesktopKeys

/**
 * 桌面端功能键条（双指捏合呼出）。
 *
 * 用户口径（2026-12-05）：
 *  - **"缩小到很小的一个范围，别跟全屏一样"** → 不再 `fillMaxWidth`，整条 wrap content，
 *    宽度约屏宽 26%（对齐参考图：屏幕底部居中一小条），高度只放得下一排 32dp 的键。
 *  - **"跟外面 UI 一个样"** → 材质换成库里那块 [LiquidGlassSurface]。
 *    ⚠️ 以前这里用的是本文件包内的 `GlassSurface`（我们的 `LocalGlassBackdrop` 版），
 *    而那个 CompositionLocal 只有 `GlassBackground` / `LiquidGlassBackdrop` 会提供，
 *    这两个在全仓库**没有任何调用点** ⇒ `glassPanel()` 在 `backdrop == null` 时直接
 *    `return this`，等于**一点玻璃都没画**（没有折射、没有高光、没有描边）。
 *    库里这套由 `LiquidGlassScene`（MainActivity 的 `AppleLiquidGlassScene`）提供 backdrop，
 *    和顶栏、Dock、设置页的行是同一份材质。
 *  - **"点键盘后没跟键盘一起往上走"** → 由调用点 `imePadding()` 解决（本文件不管 inset）。
 *
 * 三条硬约束（不变）：
 * 1. **不顶掉**：点完一个键条还在。收起只有两种：再捏合一次，或点 ✕。
 * 2. **能和软键盘一起用**：不抢焦点、不调 IME。
 * 3. **不再造一套 UI**：键位用的是同一个 `terminalKeyInput`（长按连发）、同一个
 *    `rememberLiquidPress`（按下浮起折射）。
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
    val shape = RoundedCornerShape(20.dp)

    LiquidGlassSurface(
        modifier = modifier,
        shape = shape,
        strength = 0.55f,
        rimAlpha = 0.72f,
        elevation = 6.dp,
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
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
}

/**
 * 条上的一个键：**固定小尺寸**（32dp 高、最窄 38dp），不参与 `weight` 分配。
 *
 * 为什么单独写、不复用 `RowScope.ShortcutKey`：那个是给终端整条 KeyBar 用的
 * （`weight(1f)` + 38dp），在这条"wrap content 的小条"里 `weight` 没有意义。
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
    val press = rememberLiquidPress(shape, scale = 1.05f, strength = 0.40f)
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .height(32.dp)
            .widthIn(min = 38.dp)
            .then(press.modifier)
            .clip(shape)
            .background(if (selected) AppleInk.copy(alpha = 0.16f) else Color.Transparent, shape)
            .terminalKeyInput(
                interaction = press.interaction,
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
            color = if (selected) AppleInk else Color(0xFF2C2C2E),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
