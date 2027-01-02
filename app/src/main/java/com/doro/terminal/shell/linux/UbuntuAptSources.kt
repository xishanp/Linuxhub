package com.doro.terminal.shell.linux

/** Ubuntu 24.04 APT source policy for the LinuxHub 2.0 ARM64 user space. */
internal object UbuntuAptSources {
    private const val MIRROR = "https://mirrors.ustc.edu.cn/ubuntu-ports/"
    private const val SUITE = "noble"
    private val suites = listOf(SUITE, "$SUITE-updates", "$SUITE-security", "$SUITE-backports")
    private val components = listOf("main", "restricted", "universe", "multiverse")

    fun sourcesList(): String = buildString {
        suites.forEach { suite ->
            append("deb $MIRROR $suite ${components.joinToString(" ")}")
            append("\n")
        }
    }

    /**
     * 容器里没有 CAP_SETFCAP / systemd，snapd 的 postinst 必然失败（setcap 报
     * Operation not permitted）。它一旦被 gnome-software 的 Recommends 拉进来，
     * dpkg 就会长期停在“半配置”，之后所有 apt 安装都会以非零退出——哪怕
     * 目标包已经装好，商店前端也会显示“安装失败”。容器里 snap 本来就不可用，
     * 所以通用地在 APT 层禁止安装 snapd 及其 GNOME 插件。
     */
    fun snapBlockPreferences(): String = buildString {
        append("Package: snapd gnome-software-plugin-snap\n")
        append("Pin: release *\n")
        append("Pin-Priority: -1\n")
    }

    /**
     * 兼容壳占用了发行版包里的路径（pkexec / systemd / coreutils 的 who）。
     * 把这三个包锁在镜像里的版本，避免 apt upgrade 把壳覆盖回原版。
     * 与镜像内 /etc/apt/preferences.d/90-linuxhub-compat-pins 保持逐字一致。
     */
    fun compatShimPins(): String = buildString {
        append("# LinuxHub: the container ships Husk compatibility shims at /usr/bin/pkexec,\n")
        append("# /usr/bin/systemctl, /usr/bin/loginctl, /usr/bin/systemd-detect-virt and\n")
        append("# /usr/bin/who. Those paths belong to the distro packages below; pin their\n")
        append("# installed versions (and hold them in dpkg status) so an upgrade cannot put\n")
        append("# the stock binaries back. To restore distro binaries run:\n")
        append("#   apt-mark unhold pkexec systemd coreutils\n")
        append("#   apt-get install --reinstall pkexec systemd coreutils\n")
        append("Package: pkexec\n")
        append("Pin: version 124-2ubuntu1.24.04.4\n")
        append("Pin-Priority: 1001\n\n")
        append("Package: systemd\n")
        append("Pin: version 255.4-1ubuntu8.18\n")
        append("Pin-Priority: 1001\n\n")
        append("Package: coreutils\n")
        append("Pin: version 9.4-3ubuntu6.1\n")
        append("Pin-Priority: 1001\n")
    }

    /**
     * The exact file names apt 2.8 stores after a successful `apt-get update`
     * for the source list above. Shipping these alongside the signed InRelease
     * files makes `apt-cache policy` work immediately, including offline, and
     * makes a missing-index regression visible to tests.
     */
    fun expectedListFiles(): List<String> = buildList {
        val prefix = "mirrors.ustc.edu.cn_ubuntu-ports_dists_"
        suites.forEach { suite ->
            add("${prefix}${suite}_InRelease")
            components.forEach { component ->
                add("${prefix}${suite}_${component}_binary-arm64_Packages")
            }
        }
    }
}
