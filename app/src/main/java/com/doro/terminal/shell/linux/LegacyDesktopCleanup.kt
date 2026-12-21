package com.doro.terminal.shell.linux

import java.io.File

/**
 * Upgrade-only cleanup for the retired non-GNOME desktop profile.
 *
 * Nothing in this object launches, installs, configures or repairs that
 * desktop. It only removes files written by old LinuxHub builds so existing
 * containers converge on the GNOME session.
 */
internal object LegacyDesktopCleanup {
    private val legacyCommands = listOf(
        "doro-start-xfce",
        "doro-recover-desktop",
        "doro-apply-wallpaper",
        "doro-apply-desktop-defaults",
        "xfce4-about",
        "doro-battery-status",
        "doro-user-label",
        "doro-wallpaper-guard",
        "doro-start-plank",
        "doro-refresh-launchers",
        "doro-x11-control",
        "doro-x11-input",
        "doro-x11-screenshot",
    )

    private val legacyApplicationLaunchers = listOf(
        "doro-terminal.desktop",
        "doro-home.desktop",
    )

    private val legacyProfileFiles = listOf(
        ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-panel.xml",
        ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-desktop.xml",
        ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-terminal.xml",
        ".config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml",
        ".config/xfce4/xfconf/xfce-perchannel-xml/xsettings.xml",
        ".config/xfce4/helpers.rc",
        ".config/autostart/plank.desktop",
    )

    fun removeRuntimeArtifacts(rootfsDir: File) {
        val bin = File(rootfsDir, "usr/local/bin")
        legacyCommands.forEach { File(bin, it).delete() }
        val applications = File(rootfsDir, "usr/share/applications")
        legacyApplicationLaunchers.forEach { File(applications, it).delete() }
        File(rootfsDir, "usr/share/plank/themes/LinuxHub-Dock").deleteRecursively()
        File(rootfsDir, "usr/share/backgrounds/xfce/doro-ubuntu.png").delete()
    }

    fun removeUserArtifacts(home: File) {
        if (!home.isDirectory) return
        legacyProfileFiles.forEach { File(home, it).delete() }
        File(home, ".config/xfce4/panel")
            .listFiles { file -> file.name.matches(Regex("genmon-.*\\.rc")) }
            ?.forEach(File::delete)
        val launcherDirs = listOf(
            File(home, "Desktop"),
            File(home, ".local/share/applications"),
        )
        launcherDirs.forEach { directory ->
            legacyApplicationLaunchers.forEach { File(directory, it).delete() }
        }
    }

    fun removeLegacyGpuWrappers(rootfsDir: File) {
        val wrapperDir = File(rootfsDir, "usr/local/lib/doro-software-bin").apply { mkdirs() }
        listOf("xfwm4", "xfdesktop", "xfce4-panel", "plank").forEach { command ->
            File(wrapperDir, command).delete()
        }
    }
}
