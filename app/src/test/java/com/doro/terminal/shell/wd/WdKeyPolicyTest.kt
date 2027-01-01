package com.doro.terminal.shell.wd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WdKeyPolicyTest {
    @Test
    fun controlShortcutsAlwaysBypassImeTextPath() {
        // Ctrl+CapsLock / Ctrl+Shift / Ctrl+C 永远不能走输入法文本通道。
        assertTrue(
            WdKeyPolicy.bypassesComposing(
                WdKeyPolicy.KEYCODE_CAPS_LOCK,
                WdKeyPolicy.META_CTRL_ON,
            ),
        )
        assertTrue(
            WdKeyPolicy.bypassesComposing(
                WdKeyPolicy.KEYCODE_SHIFT_LEFT,
                WdKeyPolicy.META_CTRL_ON,
            ),
        )
        assertTrue(WdKeyPolicy.bypassesComposing(46, WdKeyPolicy.META_CTRL_ON))
        assertTrue(WdKeyPolicy.bypassesComposing(46, WdKeyPolicy.META_ALT_ON))
        assertTrue(WdKeyPolicy.bypassesComposing(46, WdKeyPolicy.META_META_ON))
    }

    @Test
    fun capsLockAloneAndModifierKeysBypassImeTextPath() {
        assertTrue(WdKeyPolicy.bypassesComposing(WdKeyPolicy.KEYCODE_CAPS_LOCK, 0))
        assertTrue(WdKeyPolicy.bypassesComposing(WdKeyPolicy.KEYCODE_CTRL_LEFT, 0))
        assertTrue(WdKeyPolicy.bypassesComposing(WdKeyPolicy.KEYCODE_ALT_RIGHT, 0))
        assertFalse(WdKeyPolicy.bypassesComposing(46, 0))
        assertFalse(WdKeyPolicy.bypassesComposing(62, 0)) // space
    }

    @Test
    fun plainTypingKeysYieldToAndroidIme() {
        // 字母、数字、Shift 组合（Shift+7 = &）、退格、方向：先给输入法看。
        assertTrue(WdKeyPolicy.shouldYieldToIme(46, 0)) // C
        assertTrue(WdKeyPolicy.shouldYieldToIme(14, 0)) // 7
        assertTrue(WdKeyPolicy.shouldYieldToIme(14, 0x1 /* META_SHIFT_ON */)) // Shift+7
        assertTrue(WdKeyPolicy.shouldYieldToIme(67, 0)) // DEL (backspace)
        assertTrue(WdKeyPolicy.shouldYieldToIme(19, 0)) // DPAD_UP
    }

    @Test
    fun commandChordsNeverYieldToIme() {
        // Ctrl+C / Alt+X / Meta+X / Ctrl+Shift+C：直接 evdev，不能变成文本。
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_CTRL_ON))
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_ALT_ON))
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_META_ON))
        assertFalse(
            WdKeyPolicy.shouldYieldToIme(
                46,
                WdKeyPolicy.META_CTRL_ON or 0x1 /* META_SHIFT_ON */,
            ),
        )
        // 修饰键本身与 CapsLock 也不交给输入法。
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CTRL_LEFT, 0))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CTRL_RIGHT, 0))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_ALT_LEFT, 0))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_ALT_RIGHT, 0))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_META_LEFT, 0))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CAPS_LOCK, 0))
    }

    @Test
    fun modifierKeysAreNotTreatedAsPrintable() {
        assertTrue(WdKeyPolicy.isModifierKey(WdKeyPolicy.KEYCODE_CTRL_LEFT))
        assertTrue(WdKeyPolicy.isModifierKey(WdKeyPolicy.KEYCODE_SHIFT_RIGHT))
        assertFalse(WdKeyPolicy.isModifierKey(46))
        assertTrue(WdKeyPolicy.hasGuestCommandModifier(WdKeyPolicy.META_ALT_ON or WdKeyPolicy.META_CTRL_ON))
        assertFalse(WdKeyPolicy.hasGuestCommandModifier(0))
    }
}
