package com.doro.terminal.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class L10nTest {
    @Test
    fun normalizesStoredLanguageTags() {
        assertEquals("ru", L10n.normalize("ru"))
        assertEquals("ru", L10n.normalize("RU"))
        assertEquals("ru", L10n.normalize("ru-RU"))
        assertEquals("zh-CN", L10n.normalize("zh"))
        assertEquals("zh-CN", L10n.normalize("zh-Hans"))
        assertEquals("zh-CN", L10n.normalize("zh-CN"))
        assertEquals("en", L10n.normalize("en-US"))
        assertEquals("en", L10n.normalize("de"))
        assertEquals("en", L10n.normalize(""))
    }
}
