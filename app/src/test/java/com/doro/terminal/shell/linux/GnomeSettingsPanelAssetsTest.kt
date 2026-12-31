package com.doro.terminal.shell.linux

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GNOME 设置里的「网络」「蓝牙」面板必须一直隐藏。
 *
 * gnome-control-center 46 的 cc-panel-loader 在 /usr/share/applications 里找
 * gnome-<panel>-panel.desktop，再按 Categories 里的 X-GNOME-* / HardwareSettings
 * 分类决定面板挂到哪一段；一个都认不出来（返回 < 0）就整块跳过，面板既不进侧栏
 * 也不进搜索。2026-12-30 19:00 的 `apt upgrade` 把 gnome-control-center-data
 * 从 46.7-0ubuntu0.24.04.6 升到 .7，dpkg 把 Ubuntu 原版 desktop 文件写回来
 * （带 X-GNOME-ConnectivitySettings），两个面板就又出现了；所以隐藏版本作为
 * APK 资产在每次起桌面时重铺（ensureGnomeSessionAssets）。
 */
class GnomeSettingsPanelAssetsTest {
    private val panels = listOf(
        "gnome-network-panel.desktop",
        "gnome-bluetooth-panel.desktop",
    )
    private val assetDir = File("src/main/assets/desktop/gnome/settings-panels")

    @Test fun hiddenPanelAssetsCarryNoGtkCategories() {
        val knownCategories = listOf(
            "X-GNOME-ConnectivitySettings",
            "X-GNOME-PersonalizationSettings",
            "X-GNOME-AccountSettings",
            "X-GNOME-DevicesSettings",
            "X-GNOME-DetailsSettings",
            "X-GNOME-SystemSettings",
            "X-GNOME-PrivacySettings",
            "HardwareSettings",
        )
        panels.forEach { name ->
            val file = File(assetDir, name)
            assertTrue("missing hidden settings panel asset: $name", file.isFile)
            val text = file.readText()
            assertTrue("$name must keep Categories=Settings;", text.contains("Categories=Settings;\n"))
            knownCategories.forEach { category ->
                assertFalse("$name would show up in GNOME Settings ($category)", text.contains(category))
            }
        }
    }

    @Test fun desktopStartRefreshesHiddenPanelsEverySession() {
        val source = File("src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt").readText()
        val session = source.substringAfter("private fun ensureGnomeSessionAssets(")
            .substringBefore("private fun ")
        panels.forEach { name ->
            assertTrue("ensureGnomeSessionAssets must restore $name", session.contains("\"$name\""))
        }
        assertTrue(session.contains("desktop/gnome/settings-panels/"))
        assertTrue(session.contains("panel.setReadable(true, false)"))
    }
}
