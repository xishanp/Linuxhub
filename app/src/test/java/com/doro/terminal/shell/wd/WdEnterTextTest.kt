package com.doro.terminal.shell.wd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WdEnterTextTest {

    @Test
    fun plainTextHasNoEnter() {
        assertFalse(WdEnterText.hasEnter("hello world"))
        assertEquals(
            listOf(WdEnterSegment("hello world")),
            WdEnterText.split("hello world"),
        )
    }

    @Test
    fun lfCrAndCrLfAllBecomeSingleEnter() {
        assertTrue(WdEnterText.hasEnter("\n"))
        assertTrue(WdEnterText.hasEnter("\r"))
        assertTrue(WdEnterText.hasEnter("a\r\nb"))
        assertEquals(
            listOf(WdEnterSegment(null, enter = true)),
            WdEnterText.split("\n"),
        )
        assertEquals(
            listOf(WdEnterSegment(null, enter = true)),
            WdEnterText.split("\r"),
        )
        assertEquals(
            listOf(WdEnterSegment(null, enter = true)),
            WdEnterText.split("\r\n"),
        )
    }

    @Test
    fun mixedTextKeepsOrderAroundEnter() {
        assertEquals(
            listOf(
                WdEnterSegment("a"),
                WdEnterSegment(null, enter = true),
                WdEnterSegment("b"),
            ),
            WdEnterText.split("a\nb"),
        )
        assertEquals(
            listOf(
                WdEnterSegment(null, enter = true),
                WdEnterSegment("b"),
            ),
            WdEnterText.split("\r\nb"),
        )
        assertEquals(
            listOf(
                WdEnterSegment("a"),
                WdEnterSegment(null, enter = true),
                WdEnterSegment(null, enter = true),
                WdEnterSegment("b"),
            ),
            WdEnterText.split("a\r\n\nb"),
        )
    }
}
