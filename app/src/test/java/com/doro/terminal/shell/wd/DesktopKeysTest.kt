package com.doro.terminal.shell.wd

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopKeysTest {

    @Test
    fun plainKeyIsJustDownAndUp() {
        val seq = DesktopKeys.sequence(DesktopKeys.KEY_ESCAPE, shift = false, ctrl = false, alt = false)
        assertEquals(
            listOf(
                DesktopKeys.Stroke(DesktopKeys.KEY_ESCAPE, true),
                DesktopKeys.Stroke(DesktopKeys.KEY_ESCAPE, false),
            ),
            seq,
        )
    }

    @Test
    fun modifiersWrapTheKeyAndReleaseInReverse() {
        val seq = DesktopKeys.sequence(DesktopKeys.KEY_TAB, shift = true, ctrl = false, alt = true)
        assertEquals(
            listOf(
                DesktopKeys.Stroke(DesktopKeys.KEY_SHIFT_LEFT, true),
                DesktopKeys.Stroke(DesktopKeys.KEY_ALT_LEFT, true),
                DesktopKeys.Stroke(DesktopKeys.KEY_TAB, true),
                DesktopKeys.Stroke(DesktopKeys.KEY_TAB, false),
                DesktopKeys.Stroke(DesktopKeys.KEY_ALT_LEFT, false),
                DesktopKeys.Stroke(DesktopKeys.KEY_SHIFT_LEFT, false),
            ),
            seq,
        )
    }

    @Test
    fun everyStrokeIsBalanced() {
        val seq = DesktopKeys.sequence(DesktopKeys.KEY_DPAD_LEFT, shift = true, ctrl = true, alt = true)
        val pressed = seq.filter { it.pressed }.map { it.keyCode }.sorted()
        val released = seq.filterNot { it.pressed }.map { it.keyCode }.sorted()
        assertEquals(pressed, released)
    }

    /**
     * 回归：软键盘组合键路径是"键码即 evdev"的直发，修饰键必须是 evdev 码
     * （29/42/56）。用 Android 码（113/59/57）会把 Ctrl 发成 KEY_MUTE。
     */
    @Test
    fun evdevSequenceUsesLinuxModifierCodes() {
        val seq = DesktopKeys.sequenceEvdev(46, shift = true, ctrl = true, alt = true)
        assertEquals(
            listOf(
                DesktopKeys.Stroke(42, true),   // KEY_LEFTSHIFT
                DesktopKeys.Stroke(29, true),   // KEY_LEFTCTRL
                DesktopKeys.Stroke(56, true),   // KEY_LEFTALT
                DesktopKeys.Stroke(46, true),   // KEY_C
                DesktopKeys.Stroke(46, false),
                DesktopKeys.Stroke(56, false),
                DesktopKeys.Stroke(29, false),
                DesktopKeys.Stroke(42, false),
            ),
            seq,
        )
    }

    /** 键条新增的回车键：Android 键码 66（KEYCODE_ENTER），展开为 down/up 两条。 */
    @Test
    fun enterKeySequenceIsDownThenUp() {
        assertEquals(66, DesktopKeys.KEY_ENTER)
        val seq = DesktopKeys.sequence(DesktopKeys.KEY_ENTER, shift = false, ctrl = false, alt = false)
        assertEquals(
            listOf(
                DesktopKeys.Stroke(DesktopKeys.KEY_ENTER, true),
                DesktopKeys.Stroke(DesktopKeys.KEY_ENTER, false),
            ),
            seq,
        )
    }
}
