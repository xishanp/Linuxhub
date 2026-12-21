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
