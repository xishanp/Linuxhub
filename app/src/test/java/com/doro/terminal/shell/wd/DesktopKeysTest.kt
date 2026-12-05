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
}
