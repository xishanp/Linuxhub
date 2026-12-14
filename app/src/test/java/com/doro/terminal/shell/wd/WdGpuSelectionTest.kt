package com.doro.terminal.shell.wd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WdGpuSelectionTest {
    private fun parse(
        arch: Int,
        source: String = "kbase",
        authority: String = "authoritative_arch",
        icd: String = "/usr/share/vulkan/icd.d/husk_panvk_newgen.json",
    ) =
        WdGpuSelectionLog.parse(
            "probe_rc=0 source=$source authority=$authority arch=$arch " +
                "icd=$icd " +
                "reason=kbase_newgen_vk_enumerated vk_rc=0 vk_reason=vk_enumerated dep=ok",
        )

    @Test fun authoritativeNewgenArchSelectsHostPresent() {
        assertTrue(parse(10)?.newgenMaliHostPresent == true)
        assertTrue(parse(12)?.newgenMaliHostPresent == true)
        assertTrue(parse(13)?.newgenMaliHostPresent == true)
    }

    @Test fun oldgenOrNonAuthoritativeSelectionDoesNotSelectHostPresent() {
        assertFalse(parse(9)?.newgenMaliHostPresent == true)
        assertFalse(parse(12, authority = "fallback_name")?.newgenMaliHostPresent == true)
        assertFalse(parse(12, source = "vk_name")?.newgenMaliHostPresent == true)
    }

    @Test fun missingProbeDataDefaultsNewgenOnMali() {
        assertTrue(shouldUseHostPresent(null, maliFamily = true))
        assertFalse(shouldUseHostPresent(null, maliFamily = false))
    }

    @Test fun hostPresentPolicyPreservesAuthoritativeOldgen() {
        val oldIcd = "/usr/share/vulkan/icd.d/husk_panvk_guest.json"
        assertFalse(shouldUseHostPresent(parse(9, icd = oldIcd), maliFamily = true))
        assertTrue(shouldUseHostPresent(parse(9), maliFamily = true))
        assertTrue(shouldUseHostPresent(parse(10), maliFamily = true))
    }

    @Test fun nonAuthoritativeMaliFollowsNewgenDefault() {
        assertTrue(shouldUseHostPresent(parse(12, authority = "fallback_name"), maliFamily = true))
        assertTrue(shouldUseHostPresent(parse(12, source = "vk_name"), maliFamily = true))
    }

    @Test fun provisionalDefaultLineIsNotAnAuthoritativeAnswer() {
        val provisional = WdGpuSelectionLog.parse(
            "probe_rc=127 source=missing authority=missing arch=-1 " +
                "icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json " +
                "reason=default_newgen vk_rc=127 vk_reason=not_run dep=ok",
        )
        assertTrue(provisional != null)
        assertFalse(provisional!!.isAuthoritativeArch)
        assertTrue(shouldUseHostPresent(provisional, maliFamily = true))
    }

    @Test fun authoritativeOldgenIsRecognizedWithoutWaitingForAnotherProbe() {
        val oldIcd = "/usr/share/vulkan/icd.d/husk_panvk_guest.json"
        val selection = parse(9, icd = oldIcd)
        assertTrue(selection?.isAuthoritativeArch == true)
        assertTrue(selection?.isAuthoritativeOldgen == true)
        assertFalse(shouldUseHostPresent(selection, maliFamily = true))
    }

    @Test fun newestCompleteLineWins() {
        val file = Files.createTempFile("wd-gpu-selection", ".log").toFile()
        try {
            file.writeText(
                "probe_rc=0 source=kbase authority=authoritative_arch arch=9 " +
                    "icd=/usr/share/vulkan/icd.d/husk_panvk_guest.json reason=kbase_oldgen vk_rc=0 vk_reason=x dep=ok\n" +
                    "probe_rc=0 source=kbase authority=authoritative_arch arch=13 " +
                    "icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json reason=kbase_newgen_vk_enumerated vk_rc=0 vk_reason=x dep=ok\n",
            )
            val selection = WdGpuSelectionLog.latest(file)
            assertTrue(selection?.newgenMaliHostPresent == true)
        } finally {
            file.delete()
        }
    }
}
