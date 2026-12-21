package com.doro.terminal.shell.linux

/**
 * Assets owned by LinuxHub's GNOME desktop integration.
 *
 * Retired non-GNOME desktop resources are intentionally not part of this
 * manifest. Upgrade-only deletion lives in [LegacyDesktopCleanup].
 */
internal object GnomeDesktopAssets {
    const val ASSET_ROOT = "desktop/profile"

    data class ProfileAsset(
        val asset: String,
        val destination: String,
        val executable: Boolean = false,
    )

    val applicationAssets = listOf(
        ProfileAsset(
            "$ASSET_ROOT/linuxhub-deb-installer.desktop",
            "linuxhub-deb-installer.desktop",
        ),
    )

    val executableAssets = listOf(
        ProfileAsset(
            "$ASSET_ROOT/husk-android-window.py",
            "husk-android-window",
            executable = true,
        ),
        ProfileAsset(
            "$ASSET_ROOT/linuxhub-deb-installer.sh",
            "linuxhub-deb-installer",
            executable = true,
        ),
    )
}
