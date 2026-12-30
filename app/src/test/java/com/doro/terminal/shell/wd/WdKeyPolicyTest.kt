package com.doro.terminal.shell.wd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WdKeyPolicyTest {
    @Test
    fun hardwareKeysAlwaysGoToGuestWhenSoftKeyboardHidden() {
        // 回归：Ctrl+CapsLock 后 composing 残留、软键盘未显示时，硬件字母仍必须进终端。
        assertTrue(WdKeyPolicy.shouldRouteToGuest(29, 0, true, imeVisible = false, composing = true))
        assertTrue(WdKeyPolicy.shouldRouteToGuest(46, 0, true, imeVisible = false, composing = false))
        assertTrue(WdKeyPolicy.shouldRouteToGuest(115, 0, false, imeVisible = false, composing = true))
    }

    @Test
    fun composingWithVisibleKeyboardLeavesPrintableKeysToIme() {
        assertFalse(WdKeyPolicy.shouldRouteToGuest(46, 0, true, imeVisible = true, composing = true))
    }

    @Test
    fun controlShortcutsBypassComposingEvenWhenKeyboardVisible() {
        // Ctrl+CapsLock / Ctrl+Shift / Ctrl+C 永远不能被拼音组字吃掉。
        assertTrue(
            WdKeyPolicy.shouldRouteToGuest(
                WdKeyPolicy.KEYCODE_CAPS_LOCK,
                WdKeyPolicy.META_CTRL_ON,
                isPrintingKey = false,
                imeVisible = true,
                composing = true,
            ),
        )
        assertTrue(
            WdKeyPolicy.shouldRouteToGuest(
                WdKeyPolicy.KEYCODE_SHIFT_LEFT,
                WdKeyPolicy.META_CTRL_ON,
                isPrintingKey = false,
                imeVisible = true,
                composing = true,
            ),
        )
        assertTrue(
            WdKeyPolicy.shouldRouteToGuest(
                46,
                WdKeyPolicy.META_CTRL_ON,
                isPrintingKey = true,
                imeVisible = true,
                composing = true,
            ),
        )
    }

    @Test
    fun capsLockAloneAlsoBypassesComposing() {
        assertTrue(
            WdKeyPolicy.shouldRouteToGuest(
                WdKeyPolicy.KEYCODE_CAPS_LOCK,
                0,
                isPrintingKey = false,
                imeVisible = true,
                composing = true,
            ),
        )
    }

    @Test
    fun plainTypingGoesToImeWhenSoftKeyboardVisible() {
        assertFalse(WdKeyPolicy.shouldRouteToGuest(46, 0, true, imeVisible = true, composing = false))
        assertTrue(WdKeyPolicy.shouldRouteToGuest(67, 0, false, imeVisible = true, composing = false))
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
