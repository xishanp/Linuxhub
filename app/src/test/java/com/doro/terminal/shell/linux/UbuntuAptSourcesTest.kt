package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UbuntuAptSourcesTest {
    @Test
    fun pinsEveryUbuntuSourceToTheNobleUstcBaseline() {
        val sources = UbuntuAptSources.sourcesList().lines().filter(String::isNotBlank)

        assertEquals(4, sources.size)
        assertTrue(sources.all { it.startsWith("deb https://mirrors.ustc.edu.cn/ubuntu-ports/ noble") })
        assertTrue(sources.all { it.endsWith(" main restricted universe multiverse") })
        assertFalse(sources.any { "resolute" in it || "plucky" in it || "oracular" in it })
    }

    @Test
    fun blocksSnapdWhichCannotConfigureInTheContainer() {
        val prefs = UbuntuAptSources.snapBlockPreferences()
        assertTrue(prefs.contains("Package: snapd gnome-software-plugin-snap"))
        assertTrue(prefs.contains("Pin: release *"))
        assertTrue(prefs.contains("Pin-Priority: -1"))
    }

    @Test
    fun pinsPackagesWhosePathsAreOwnedByCompatShims() {
        val pins = UbuntuAptSources.compatShimPins()
        listOf("pkexec", "systemd", "coreutils").forEach { pkg ->
            assertTrue(pins.contains("Package: $pkg\n"))
        }
        assertTrue(pins.contains("Pin: version 124-2ubuntu1.24.04.4"))
        assertTrue(pins.contains("Pin: version 255.4-1ubuntu8.18"))
        assertTrue(pins.contains("Pin: version 9.4-3ubuntu6.1"))
        assertTrue(pins.contains("Pin-Priority: 1001"))
    }

    @Test
    fun declaresTheCompleteAptListSetForAllFourSuites() {
        val files = UbuntuAptSources.expectedListFiles()
        // 20 个 InRelease/Packages + 15 个 DEP-11（AppStream）索引。
        assertEquals(35, files.size)
        assertEquals(35, files.toSet().size)
        listOf("noble", "noble-updates", "noble-security", "noble-backports").forEach { suite ->
            assertTrue(files.contains("mirrors.ustc.edu.cn_ubuntu-ports_dists_${suite}_InRelease"))
            listOf("main", "restricted", "universe", "multiverse").forEach { component ->
                assertTrue(
                    files.contains(
                        "mirrors.ustc.edu.cn_ubuntu-ports_dists_${suite}_${component}_binary-arm64_Packages",
                    ),
                )
            }
        }
    }

    @Test
    fun expectsTheDep11AppStreamIndicesThatGnomeSoftwareReads() {
        val files = UbuntuAptSources.expectedListFiles()
        val prefix = "mirrors.ustc.edu.cn_ubuntu-ports_dists_"
        // noble 主线没有 restricted/dep11；其余套件四个组件都有。
        listOf("main", "universe", "multiverse").forEach { component ->
            assertTrue(
                files.contains("${prefix}noble_${component}_dep11_Components-arm64.yml.gz"),
            )
        }
        assertFalse(files.contains("${prefix}noble_restricted_dep11_Components-arm64.yml.gz"))
        listOf("noble-updates", "noble-security", "noble-backports").forEach { suite ->
            listOf("main", "restricted", "universe", "multiverse").forEach { component ->
                assertTrue(
                    files.contains("${prefix}${suite}_${component}_dep11_Components-arm64.yml.gz"),
                )
            }
        }
    }
}
