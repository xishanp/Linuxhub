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
        // 字母、数字、Shift 组合（Shift+7 = &）、空格：先给输入法看（中文靠它组字）。
        assertTrue(WdKeyPolicy.shouldYieldToIme(46, 0, composing = false)) // R
        assertTrue(WdKeyPolicy.shouldYieldToIme(14, 0, composing = false)) // 7
        assertTrue(WdKeyPolicy.shouldYieldToIme(14, 0x1 /* META_SHIFT_ON */, composing = false)) // Shift+7
        assertTrue(WdKeyPolicy.shouldYieldToIme(62, 0, composing = false)) // SPACE
        assertTrue(WdKeyPolicy.shouldYieldToIme(46, 0, composing = true)) // 组字中的字母照旧让路
    }

    @Test
    fun editingKeysGoStraightToEvdevWhenNotComposing() {
        // 没组字时：回车、退格、Delete、Tab、Esc、方向、Home/End、翻页、Insert
        // 一律不让路（直接 evdev）。否则回车会被输入法/单行锚点 EditText 吞掉。
        val editing = intArrayOf(
            WdKeyPolicy.KEYCODE_ENTER,
            WdKeyPolicy.KEYCODE_NUMPAD_ENTER,
            WdKeyPolicy.KEYCODE_DEL,
            WdKeyPolicy.KEYCODE_FORWARD_DEL,
            WdKeyPolicy.KEYCODE_TAB,
            WdKeyPolicy.KEYCODE_ESCAPE,
            WdKeyPolicy.KEYCODE_INSERT,
            WdKeyPolicy.KEYCODE_DPAD_UP,
            WdKeyPolicy.KEYCODE_DPAD_DOWN,
            WdKeyPolicy.KEYCODE_DPAD_LEFT,
            WdKeyPolicy.KEYCODE_DPAD_RIGHT,
            WdKeyPolicy.KEYCODE_MOVE_HOME,
            WdKeyPolicy.KEYCODE_MOVE_END,
            WdKeyPolicy.KEYCODE_PAGE_UP,
            WdKeyPolicy.KEYCODE_PAGE_DOWN,
        )
        for (code in editing) {
            assertTrue("editing key $code", WdKeyPolicy.isEditingKey(code))
            assertFalse("not composing $code", WdKeyPolicy.shouldYieldToIme(code, 0, composing = false))
            // 组字中才让路：回车确认候选、退格改 preedit。
            assertTrue("composing $code", WdKeyPolicy.shouldYieldToIme(code, 0, composing = true))
        }
        // 普通打字键不算编辑键。
        assertFalse(WdKeyPolicy.isEditingKey(46))
        assertFalse(WdKeyPolicy.isEditingKey(62))
        assertFalse(WdKeyPolicy.isEditingKey(WdKeyPolicy.KEYCODE_SHIFT_LEFT))
    }

    @Test
    fun commandChordsNeverYieldToIme() {
        // Ctrl+C / Alt+X / Meta+X / Ctrl+Shift+C：直接 evdev，不能变成文本。
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_CTRL_ON, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_ALT_ON, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(46, WdKeyPolicy.META_META_ON, composing = false))
        assertFalse(
            WdKeyPolicy.shouldYieldToIme(
                46,
                WdKeyPolicy.META_CTRL_ON or 0x1 /* META_SHIFT_ON */,
                composing = false,
            ),
        )
        // 修饰键本身与 CapsLock 也不交给输入法（组字中也不让）。
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CTRL_LEFT, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CTRL_RIGHT, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_ALT_LEFT, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_ALT_RIGHT, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_META_LEFT, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CAPS_LOCK, 0, composing = false))
        assertFalse(WdKeyPolicy.shouldYieldToIme(WdKeyPolicy.KEYCODE_CAPS_LOCK, 0, composing = true))
        // 组字中按 Ctrl+Enter / Alt+Enter 也不能让路：那是命令组合，不是确认候选。
        assertFalse(
            WdKeyPolicy.shouldYieldToIme(
                WdKeyPolicy.KEYCODE_ENTER,
                WdKeyPolicy.META_CTRL_ON,
                composing = true,
            ),
        )
        assertFalse(
            WdKeyPolicy.shouldYieldToIme(
                WdKeyPolicy.KEYCODE_ENTER,
                WdKeyPolicy.META_ALT_ON,
                composing = true,
            ),
        )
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
