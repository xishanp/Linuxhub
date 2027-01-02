package com.doro.terminal.shell.linux

import com.doro.terminal.shell.GuestLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxHubUserDirectoriesTest {
    @Test
    fun exposesEveryStandardXdgDirectory() {
        assertEquals(
            listOf(
                "Desktop",
                "Documents",
                "Downloads",
                "Music",
                "Pictures",
                "Public",
                "Templates",
                "Videos",
            ),
            LinuxHubUserDirectories.directories,
        )
    }

    @Test
    fun rendersDesktopPathUsedByNautilus() {
        val content = LinuxHubUserDirectories.userDirsFile()
        assertTrue(content.contains("XDG_DESKTOP_DIR=\"\$HOME/Desktop\""))
        assertTrue(content.contains("XDG_DOCUMENTS_DIR=\"\$HOME/Documents\""))
        assertTrue(content.contains("\n"))
        assertFalse(content.contains("\\n"))
        assertEquals("zh_CN", GuestLocale.ZH.xdgLocale)
    }

    @Test
    fun bookmarksPointAtExistingLocalizedDirectories() {
        val content = LinuxHubUserDirectories.bookmarksFile("qwer", GuestLocale.ZH)
        assertTrue(content.contains("file:///home/qwer/Desktop 桌面"))
        assertTrue(content.contains("file:///home/qwer/Documents 文档"))
        assertTrue(content.contains("file:///home/qwer/Downloads 下载"))
        assertFalse(content.contains("\\n"))
    }

    @Test
    fun bookmarksUseSelectedGuestLocale() {
        val en = LinuxHubUserDirectories.bookmarksFile("qwer", GuestLocale.EN)
        assertTrue(en.contains("file:///home/qwer/Desktop Desktop"))
        val ru = LinuxHubUserDirectories.bookmarksFile("qwer", GuestLocale.RU)
        assertTrue(ru.contains("file:///home/qwer/Desktop Рабочий стол"))
        assertTrue(ru.contains("file:///home/qwer/Downloads Загрузки"))
    }

    @Test
    fun updateBookmarksRelabelsOwnedEntriesAndPreservesCustomBookmarks() {
        val existing = listOf(
            "file:///home/qwer/Desktop 桌面",
            "file:///home/qwer/Projects Мой проект",
            "file:///home/qwer/Documents 文档",
            "file:///srv/data Данные",
        ).joinToString("\n", postfix = "\n")
        val updated = LinuxHubUserDirectories.updateBookmarks(existing, "qwer", GuestLocale.RU)
        val lines = updated.lines().filter { it.isNotBlank() }

        assertTrue(lines.contains("file:///home/qwer/Desktop Рабочий стол"))
        assertTrue(lines.contains("file:///home/qwer/Documents Документы"))
        assertTrue(lines.contains("file:///home/qwer/Downloads Загрузки"))
        assertTrue(lines.contains("file:///home/qwer/Projects Мой проект"))
        assertTrue(lines.contains("file:///srv/data Данные"))
        assertEquals(1, lines.count { it.startsWith("file:///home/qwer/Desktop ") })
        assertEquals(1, lines.count { it.startsWith("file:///home/qwer/Documents ") })
        assertEquals(10, lines.size)
    }
}
