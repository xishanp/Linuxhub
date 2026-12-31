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
    fun modifierKeysAreNotTreatedAsPrintable() {
        assertTrue(WdKeyPolicy.isModifierKey(WdKeyPolicy.KEYCODE_CTRL_LEFT))
        assertTrue(WdKeyPolicy.isModifierKey(WdKeyPolicy.KEYCODE_SHIFT_RIGHT))
        assertFalse(WdKeyPolicy.isModifierKey(46))
        assertTrue(WdKeyPolicy.hasGuestCommandModifier(WdKeyPolicy.META_ALT_ON or WdKeyPolicy.META_CTRL_ON))
        assertFalse(WdKeyPolicy.hasGuestCommandModifier(0))
    }
}
