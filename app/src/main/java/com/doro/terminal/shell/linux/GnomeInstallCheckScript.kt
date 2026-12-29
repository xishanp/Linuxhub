package com.doro.terminal.shell.linux

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

internal object GnomeInstallCheckScript {
    fun check(): String {
        val failPrefix = tr(R.string.install_gnome_check_failed_prefix)
        val missingCommand = tr(R.string.install_gnome_check_missing_command)
        val packageNotInstalled = tr(
            R.string.install_gnome_check_package_not_installed,
            "\$package",
        )
        val packageWrongVersion = tr(
            R.string.install_gnome_check_package_wrong_version,
            "\$package",
        )
        fun missing(item: String) = tr(R.string.install_check_missing_item, item)
        return "set -e; " +
            "fail() { printf '$failPrefix%s\\n' \"\$1\" >&2; exit 1; }; " +
            "for command in gnome-shell mutter gjs dbus-run-session xdg-open " +
            "gnome-control-center nautilus gnome-terminal gnome-text-editor glxinfo " +
            "xdg-user-dirs-update; do " +
            "command -v \"\$command\" >/dev/null || fail \"$missingCommand \$command\"; done; " +
            "test -x /usr/bin/gnome-shell || fail '${missing("/usr/bin/gnome-shell")}'; " +
            "for package in gnome-shell libmutter-14-0 mutter; do " +
            "dpkg-query -W -f='\${Status}' \"\$package\" | grep -q 'install ok installed' || " +
            "fail \"$packageNotInstalled\"; done; " +
            "for package in gnome-shell libmutter-14-0 mutter; do " +
            "dpkg-query -W -f='\${Version}' \"\$package\" | grep -q '^46\\.' || " +
            "fail \"$packageWrongVersion\"; done; " +
            "test -x /usr/sbin/NetworkManager || fail '${missing("NetworkManager")}'; " +
            "test -x /usr/libexec/bluetooth/bluetoothd || fail '${missing(tr(R.string.install_component_bluez_service))}'; " +
            "test -f /usr/libexec/at-spi-bus-launcher || fail '${missing(tr(R.string.install_component_atspi_service))}'; " +
            "test -f /usr/lib/aarch64-linux-gnu/libmutter-14.so.0 || fail '${missing(tr(R.string.install_component_mutter_runtime))}'; " +
            "test -f /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders/libpixbufloader-svg.so || fail '${missing(tr(R.string.install_component_svg_icon_loader))}'; " +
            "test -f /usr/lib/aarch64-linux-gnu/girepository-1.0/Dbusmenu-0.4.typelib || fail '${missing(tr(R.string.install_component_dbusmenu_typelib))}'; " +
            "test -d /usr/share/gnome-shell/extensions/ding@rastersoft.com || fail '${missing(tr(R.string.install_component_desktop_icons_extension))}'; " +
            "test -d /usr/share/gnome-shell/extensions/ubuntu-dock@ubuntu.com || fail '${missing(tr(R.string.install_component_ubuntu_dock))}'; " +
            "for package in network-manager bluez at-spi2-core librsvg2-common xdg-user-dirs " +
            "gir1.2-dbusmenu-glib-0.4; do " +
            "dpkg-query -W -f='\${Status}' \"\$package\" | grep -q 'install ok installed' || " +
            "fail \"$packageNotInstalled\"; done; " +
            "gnome-shell --version | grep -q 'GNOME Shell 46\\.' || fail '${tr(R.string.install_gnome_check_gnome_shell_version_mismatch)}'; " +
            "mutter --version | grep -qi 'Mutter 46\\.' || fail '${tr(R.string.install_gnome_check_mutter_version_mismatch)}'; " +
            "doro_dpkg_audit=\$(dpkg -C 2>&1); " +
            "if [ -n \"\$doro_dpkg_audit\" ]; then printf '%s\\n' \"\$doro_dpkg_audit\"; fail '${tr(R.string.install_gnome_check_dpkg_unfinished)}'; fi"
    }
}
