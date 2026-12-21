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
    fun declaresTheCompleteAptListSetForAllFourSuites() {
        val files = UbuntuAptSources.expectedListFiles()
        assertEquals(20, files.size)
        assertEquals(20, files.toSet().size)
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
}
