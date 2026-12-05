package com.java.myapplication

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.doro.terminal.shell.wd.DesktopKeys

/**
 * 桌面端功能键条（双指捏合呼出）。
 *
 * 三条硬约束，都是用户明确要的：
 * 1. **不顶掉**：点完一个键，条还在，不自动收起。收起只有两种方式：再捏合一次，
 *    或点右边的 ✕。
 * 2. **能和软键盘一起用**：它不抢焦点、不调 IME，键盘该弹就弹，两个同时存在。
 *    所以这里绝不做 `clearFocus()` / `hideSoftInput()`。
 * 3. **不再造一套 UI**：整条只用 [GlassSurface] + [ShortcutRow] + `ShortcutKey`
 *    —— 和终端那条 KeyBar 是同一个组件、同一套液态玻璃材质，只是键位不同。
 *
 * 形状/强度/描边都跟终端 KeyBar 对齐（24dp 圆角、strength 0.72、rimAlpha 0.72）。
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
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.72f,
        tint = Color.White.copy(alpha = 0.085f),
        veil = 0f,
        rimAlpha = 0.72f,
        elevation = 12.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            ShortcutRow {
                ShortcutKey("Esc", "发送 Escape", dark = true) { onKey(DesktopKeys.KEY_ESCAPE) }
                ShortcutKey("Tab", "发送 Tab", dark = true) { onKey(DesktopKeys.KEY_TAB) }
                ShortcutKey(
                    label = "Shift",
                    description = "切换 Shift 修饰键（锁住后下一个键带 Shift）",
                    selected = shiftLocked,
                    dark = true,
                ) { onShiftChanged(!shiftLocked) }
                ShortcutKey("Home", "发送 Home", dark = true) { onKey(DesktopKeys.KEY_HOME) }
                ShortcutKey("▲", "方向键上，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_DPAD_UP)
                }
                ShortcutKey("End", "发送 End", dark = true) { onKey(DesktopKeys.KEY_END) }
                ShortcutKey("PgUp", "发送 PageUp，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_PAGE_UP)
                }
            }
            ShortcutRow {
                ShortcutKey(
                    label = "Ctrl",
                    description = "切换 Ctrl 修饰键",
                    selected = ctrlLocked,
                    dark = true,
                ) { onCtrlChanged(!ctrlLocked) }
                ShortcutKey(
                    label = "Alt",
                    description = "切换 Alt 修饰键",
                    selected = altLocked,
                    dark = true,
                ) { onAltChanged(!altLocked) }
                ShortcutKey("PgDn", "发送 PageDown，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_PAGE_DOWN)
                }
                ShortcutKey("◀", "方向键左，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_DPAD_LEFT)
                }
                ShortcutKey("▼", "方向键下，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_DPAD_DOWN)
                }
                ShortcutKey("▶", "方向键右，长按连续", repeat = true, dark = true) {
                    onKey(DesktopKeys.KEY_DPAD_RIGHT)
                }
                ShortcutKey("Del", "发送 Delete", dark = true) { onKey(DesktopKeys.KEY_FORWARD_DEL) }
                ShortcutKey("⌨", "打开手机软键盘（不会收起本按键条）", dark = true) { onShowKeyboard() }
                ShortcutKey("✕", "收起按键条", dark = true) { onClose() }
            }
        }
    }
}
