package com.doro.terminal.shell.linux

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseTranslationsTest {
    private val packages = File("src/main/assets/offline/gnome-packages.txt").readLines()

    @Test fun gnomeBundleShipsSimplifiedChineseLanguagePacks() {
        listOf(
            "language-pack-zh-hans_",
            "language-pack-zh-hans-base_",
            "language-pack-gnome-zh-hans_",
            "language-pack-gnome-zh-hans-base_",
        ).forEach { prefix ->
            assertTrue(prefix, packages.any { it.startsWith(prefix) })
        }
    }

    @Test fun gnomeBundleDoesNotShipRetiredXfcePackages() {
        val retired = listOf("xfce4", "xfwm4", "xfdesktop4", "xfconf", "thunar", "plank")
        packages.forEach { entry ->
            assertFalse(entry, retired.any { entry.startsWith("${it}_") || entry.startsWith("${it}-") })
        }
    }

    @Test fun containerDeltaShipsRussianLanguageCatalogs() {
        val manifest = File("src/main/assets/offline/container-assets.manifest").readLines()
        assertTrue(manifest.any { it.startsWith("file\tusr/share/locale-langpack/ru/") })
        assertTrue(manifest.any { it.startsWith("file\tusr/share/hunspell/ru") })
    }
}
