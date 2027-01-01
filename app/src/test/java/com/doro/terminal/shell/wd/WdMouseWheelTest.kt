package com.doro.terminal.shell.wd

import org.junit.Assert.assertEquals
import org.junit.Test

class WdMouseWheelTest {
    @Test
    fun upstreamWheelDirectionIsTraditionalWhenNaturalScrollOff() {
        // 上游 Anland：AXIS_VSCROLL +1（向上）→ -10（Clutter 负 = 向上）；
        // AXIS_HSCROLL +1（向右）→ +10（Clutter 正 = 向右）。
        val (vy, hx) = WdTouchInput.mouseWheelValues(1f, 1f, natural = false)
        assertEquals(-10f, vy, 0.001f)
        assertEquals(10f, hx, 0.001f)
    }

    @Test
    fun naturalScrollFlipsBothAxes() {
        val (vy, hx) = WdTouchInput.mouseWheelValues(1f, 1f, natural = true)
        assertEquals(10f, vy, 0.001f)
        assertEquals(-10f, hx, 0.001f)
    }

    @Test
    fun zeroAxesStayZero() {
        val (vy, hx) = WdTouchInput.mouseWheelValues(0f, 0f, natural = true)
        assertEquals(0f, vy, 0.001f)
        assertEquals(0f, hx, 0.001f)
    }

    @Test
    fun fractionalHighResolutionWheelKeepsContinuousValue() {
        val (vy, _) = WdTouchInput.mouseWheelValues(0.25f, 0f, natural = false)
        assertEquals(-2.5f, vy, 0.001f)
    }

    @Test
    fun touchpadGestureUsesUpstreamBaselineWhenNaturalScrollOff() {
        // 上游 handleTouchpadScroll：Y 直接发、X 取反。
        val (vy, hx) = WdTouchInput.touchpadGestureScrollValues(2f, 3f, natural = false)
        assertEquals(3f, vy, 0.001f)
        assertEquals(-2f, hx, 0.001f)
    }

    @Test
    fun touchpadGestureFlipsBothAxesWhenNaturalScrollOn() {
        val (vy, hx) = WdTouchInput.touchpadGestureScrollValues(2f, 3f, natural = true)
        assertEquals(-3f, vy, 0.001f)
        assertEquals(2f, hx, 0.001f)
    }

    @Test
    fun physicalTouchpadClassificationMatchesUpstreamRouting() {
        assertEquals(TouchpadGestureKind.SCROLL, WdTouchInput.touchpadGestureKind(3))
        assertEquals(TouchpadGestureKind.TOUCH, WdTouchInput.touchpadGestureKind(4))
        assertEquals(TouchpadGestureKind.TOUCH, WdTouchInput.touchpadGestureKind(5))
        assertEquals(TouchpadGestureKind.MOUSE, WdTouchInput.touchpadGestureKind(0))
        assertEquals(TouchpadGestureKind.MOUSE, WdTouchInput.touchpadGestureKind(1))
        assertEquals(TouchpadGestureKind.MOUSE, WdTouchInput.touchpadGestureKind(2))
    }
}
