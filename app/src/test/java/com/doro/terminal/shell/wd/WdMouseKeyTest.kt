package com.doro.terminal.shell.wd

import android.view.InputDevice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WdMouseKeyTest {
    @Test
    fun mouseAndRelativeMouseSourcesAreDetected() {
        assertTrue(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_MOUSE))
        assertTrue(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_MOUSE_RELATIVE))
        assertTrue(
            WdKeyRouter.isMouseKeySource(
                InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    @Test
    fun keyboardTouchscreenAndStylusAreNotMouseKeys() {
        assertFalse(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_KEYBOARD))
        assertFalse(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_TOUCHSCREEN))
        assertFalse(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_STYLUS))
        assertFalse(WdKeyRouter.isMouseKeySource(InputDevice.SOURCE_TOUCHPAD))
    }
}
