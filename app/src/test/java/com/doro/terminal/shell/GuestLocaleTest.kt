package com.doro.terminal.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class GuestLocaleTest {
    @Test
    fun resolvesSupportedLanguagesAndFallsBackToEnglish() {
        assertEquals(GuestLocale.RU, GuestLocale.forLanguage("ru"))
        assertEquals(GuestLocale.RU, GuestLocale.forLanguage("ru-RU"))
        assertEquals(GuestLocale.ZH, GuestLocale.forLanguage("zh-CN"))
        assertEquals(GuestLocale.ZH, GuestLocale.forLanguage("zh-Hans"))
        assertEquals(GuestLocale.EN, GuestLocale.forLanguage("en-US"))
        assertEquals(GuestLocale.EN, GuestLocale.forLanguage("de"))
        assertEquals(GuestLocale.EN, GuestLocale.forLanguage(""))
        assertEquals(GuestLocale.EN, GuestLocale.forLanguage(null))
    }

    @Test
    fun exportsMatchingGuestEnvironment() {
        assertEquals(
            "export LANG=ru_RU.UTF-8 LC_ALL=ru_RU.UTF-8 LANGUAGE=ru_RU:ru:en",
            GuestLocale.RU.envExports,
        )
        assertEquals(
            "export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8 LANGUAGE=en_US:en",
            GuestLocale.EN.envExports,
        )
        assertEquals(
            "export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh:en",
            GuestLocale.ZH.envExports,
        )
    }

    @Test
    fun usesGlibcLocaleDirectoryNames() {
        assertEquals("en_US.utf8", GuestLocale.EN.localeDirectory)
        assertEquals("ru_RU.utf8", GuestLocale.RU.localeDirectory)
        assertEquals("zh_CN.utf8", GuestLocale.ZH.localeDirectory)
    }
}
