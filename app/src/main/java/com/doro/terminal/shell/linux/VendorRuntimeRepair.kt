package com.doro.terminal.shell.linux

/**
 * Repairs the parts of the vendor application overlay that dpkg normally
 * performs in maintainer scripts. The vendor archive is intentionally
 * extracted without registering hundreds of packages, so icon resources and
 * LibreOffice's URE registry must be materialized explicitly.
 *
 * 浏览器（Firefox）的图标、桌面项和启动器由 LinuxContainerManager 的
 * ensureFirefoxProduct 负责，这里只补 dpkg 不执行的静态资源。
 */
object VendorRuntimeRepair {
    fun script(): String = buildString {
        append("mkdir -p /etc/libreoffice/registry /etc/ld.so.conf.d; ")
        append("if [ -d /usr/lib/libreoffice/share/.registry ]; then ")
        append("cp -af /usr/lib/libreoffice/share/.registry/. /etc/libreoffice/registry/; fi; ")
        append("printf '%s\\n' /usr/lib/libreoffice/program > /etc/ld.so.conf.d/libreoffice.conf; ")
        append("command -v ldconfig >/dev/null 2>&1 && ldconfig || :; ")
        append("command -v update-desktop-database >/dev/null 2>&1 && ")
        append("update-desktop-database -q /usr/share/applications || :; ")
        append("command -v gtk-update-icon-cache >/dev/null 2>&1 && ")
        append("gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || :")
    }
}
