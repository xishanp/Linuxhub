package com.doro.terminal.shell.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GnomeDesktopAssetsTest {
    private val assetRoot = File("src/main/assets/${GnomeDesktopAssets.ASSET_ROOT}")

    private fun asset(path: String): String {
        val file = File("src/main/assets/$path")
        assertTrue("missing desktop asset: $path", file.isFile)
        return file.readText()
    }

    @Test fun everyManifestAssetExists() {
        (GnomeDesktopAssets.applicationAssets + GnomeDesktopAssets.executableAssets).forEach { entry ->
            assertTrue(entry.asset, File("src/main/assets/${entry.asset}").isFile)
        }
    }

    @Test fun gnomeManifestContainsOnlyCurrentHelpersAndInstaller() {
        val destinations = (GnomeDesktopAssets.applicationAssets + GnomeDesktopAssets.executableAssets)
            .map { it.destination }
            .toSet()
        assertEquals(
            setOf(
                "husk-android-window",
                "linuxhub-deb-installer",
                "linuxhub-deb-installer.desktop",
            ),
            destinations,
        )

        val retired = setOf(
            "doro-start-plank",
            "doro-user-label",
            "doro-battery-status",
            "doro-wallpaper-guard",
            "doro-terminal.desktop",
            "doro-home.desktop",
            "doro-x11-control",
            "doro-x11-input",
            "doro-x11-screenshot",
        )
        assertTrue(destinations.none { it in retired })
    }

    @Test fun retiredX11HelpersAreNotShipped() {
        listOf(
            "doro-x11-control.py",
            "doro-x11-input.py",
            "doro-x11-screenshot.py",
        ).forEach { name ->
            assertFalse("retired X11 helper still shipped: $name", File(assetRoot, name).exists())
        }
        assertFalse(File("src/main/assets/desktop/gnome/helpers").exists())
    }

    @Test fun huskAndroidWindowHelperRemainsExecutable() {
        val huskWindow = GnomeDesktopAssets.executableAssets.single {
            it.destination == "husk-android-window"
        }
        assertTrue(huskWindow.executable)
        assertTrue(asset(huskWindow.asset).contains("Gtk.Window"))
        assertTrue(asset(huskWindow.asset).contains("husk-android-window"))
    }

    @Test fun debPackagesOpenWithLinuxHubInstaller() {
        val desktop = asset("${GnomeDesktopAssets.ASSET_ROOT}/linuxhub-deb-installer.desktop")
        assertTrue(desktop.contains("Exec=/usr/local/bin/linuxhub-deb-installer %f"))
        assertTrue(desktop.contains("TryExec=/usr/local/bin/linuxhub-deb-installer"))
        assertTrue(desktop.contains("Terminal=true"))
        assertTrue(desktop.contains("application/vnd.debian.binary-package"))
        assertTrue(desktop.contains("application/x-deb"))
        assertTrue(desktop.contains("application/x-debian-package"))

        val installer = asset("${GnomeDesktopAssets.ASSET_ROOT}/linuxhub-deb-installer.sh")
        assertTrue(installer.contains("dpkg-deb -f"))
        assertTrue(installer.contains("sudo apt-get install -y \"${'$'}package\""))
        assertFalse(installer.contains("doro-refresh-launchers"))
        assertFalse(installer.contains("Exec="))
        assertFalse(File("src/main/assets/${GnomeDesktopAssets.ASSET_ROOT}/apt-launcher-refresh.conf").exists())
        assertTrue(GnomeDesktopAssets.executableAssets.single {
            it.destination == "linuxhub-deb-installer"
        }.executable)
    }

    @Test fun gnomeSessionUsesNativeTerminalAndFileManagerEntries() {
        val defaults = asset("desktop/gnome/apply-ubuntu-defaults.sh")
        assertTrue(defaults.contains("org.gnome.Nautilus.desktop"))
        assertTrue(defaults.contains("org.gnome.Terminal.desktop"))
        assertFalse(defaults.contains("doro-terminal.desktop"))
        assertFalse(defaults.contains("doro-home.desktop"))
    }

    @Test fun activeGnomeAssetsHaveNoRetiredDesktopDependencies() {
        val forbidden = Regex("""(?i)xfce|thunar|plank|genmon|xfwm|xfdesktop|xfconf|doro-x11""")
        val roots = listOf(
            assetRoot,
            File("src/main/assets/desktop/gnome"),
        )
        val files = roots.flatMap { root ->
            root.walkTopDown().filter(File::isFile).toList()
        }
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            assertFalse("retired dependency in ${file.path}", forbidden.containsMatchIn(file.name))
            if (file.extension in setOf("py", "sh", "desktop", "css", "xml", "ini", "txt")) {
                assertFalse("retired dependency in ${file.path}", forbidden.containsMatchIn(file.readText()))
            }
        }
    }
}
