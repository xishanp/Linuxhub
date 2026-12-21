package com.doro.terminal.shell.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopEntrySupportTest {
    @Test fun desktopIconKeyReplacesAbsoluteIconWithoutDuplicates() {
        val original = "[Desktop Entry]\nName=Chrome\nIcon=/opt/google/chrome/product_logo_128.png\nExec=google-chrome %u\n"
        val updated = DesktopEntrySupport.setDesktopKey(original, "Icon", "google-chrome")
        assertEquals(
            "[Desktop Entry]\nName=Chrome\nIcon=google-chrome\nExec=google-chrome %u\n",
            updated,
        )
        assertTrue(
            DesktopEntrySupport.setDesktopKey(
                "Name=Chrome\nExec=google-chrome\n",
                "Icon",
                "google-chrome",
            ).endsWith("Icon=google-chrome\n"),
        )
    }

    @Test fun sectionExecReplacementPreservesDesktopActions() {
        val original = """
            [Desktop Entry]
            Name=Browser
            Exec=chromium %U

            [Desktop Action new-private-window]
            Name=Private
            Exec=chromium --incognito
        """.trimIndent() + "\n"
        val main = DesktopEntrySupport.setDesktopEntryExec(original, "/usr/bin/chromium %U")
        assertTrue(main.contains("Exec=/usr/bin/chromium %U"))
        assertTrue(main.contains("Exec=chromium --incognito"))
        val action = DesktopEntrySupport.setDesktopActionExec(
            main,
            "new-private-window",
            "/usr/bin/chromium --incognito",
        )
        assertTrue(action.contains("Exec=/usr/bin/chromium --incognito"))
    }

    @Test fun debPackagesUseTheLinuxHubInstallerWithoutOverwritingOtherMimeTypes() {
        val original = "[Default Applications]\ntext/html=google-chrome.desktop;\n\n" +
            "[Added Associations]\napplication/x-deb=old-installer.desktop;\n"
        val updated = DesktopEntrySupport.ensureDebMimeAssociations(original)
        assertTrue(updated.contains("text/html=google-chrome.desktop;"))
        assertTrue(updated.contains("application/vnd.debian.binary-package=linuxhub-deb-installer.desktop;"))
        assertTrue(updated.contains("application/x-deb=linuxhub-deb-installer.desktop;"))
        assertTrue(updated.contains("application/x-debian-package=linuxhub-deb-installer.desktop;"))
        assertTrue(updated.contains("[Added Associations]\napplication/x-deb=old-installer.desktop;"))
    }

    @Test fun launcherRepairOnlyRemovesRetiredGpuWrapperPrefix() {
        val firefox = DesktopEntrySupport.patchDesktop("Exec=/usr/local/bin/doro-firefox %U")
        val legacyBrowser = DesktopEntrySupport.patchDesktop(
            "Exec=/usr/local/bin/doro-gpu-run /usr/local/bin/doro-firefox %U",
        )
        val arbitraryApp = DesktopEntrySupport.patchDesktop(
            "Exec=/usr/local/bin/doro-gpu-run /opt/app/bin/app %F",
        )
        assertEquals("Exec=/usr/local/bin/doro-firefox %U", firefox)
        assertEquals(firefox, legacyBrowser)
        assertEquals("Exec=/opt/app/bin/app %F", arbitraryApp)
        assertEquals(arbitraryApp, DesktopEntrySupport.patchDesktop(arbitraryApp))
    }

    @Test fun offlineGnomePackagesStayVersionAlignedWithGccAndNcurses() {
        val manifest = File("src/main/assets/offline/gnome-packages.txt").readText()
        assertTrue(manifest.contains("gcc-14-base_14.2.0-4ubuntu2~24.04.1_arm64.deb"))
        assertTrue(manifest.contains("libgcc-s1_14.2.0-4ubuntu2~24.04.1_arm64.deb"))
        assertTrue(manifest.contains("libstdc++6_14.2.0-4ubuntu2~24.04.1_arm64.deb"))
        assertTrue(manifest.contains("libncursesw6_6.4+20240113-1ubuntu2.2_arm64.deb"))
    }

    @Test fun genericDesktopEntrySupportHasNoXfceRuntime() {
        val source = File("src/main/java/com/doro/terminal/shell/linux/DesktopEntrySupport.kt").readText()
        val forbidden = Regex("""(?i)xfce|thunar|plank|genmon|xfwm|xfdesktop|xfconf""")
        assertFalse(forbidden.containsMatchIn(source))
    }
}
