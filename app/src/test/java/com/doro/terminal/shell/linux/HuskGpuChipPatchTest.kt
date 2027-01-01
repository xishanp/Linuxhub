package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HuskGpuChipPatchTest {
    @Test fun normalizesAdrenoSpellings() {
        for (raw in listOf("Adreno825", "Adreno (TM) 825", "adreno-825", "ADRENO825")) {
            assertEquals("adreno825", huskNormalizeGpuModel(raw))
        }
        for (raw in listOf("Adreno740", "Adreno (TM) 740", "adreno-740", "ADRENO740")) {
            assertEquals("adreno740", huskNormalizeGpuModel(raw))
        }
    }

    @Test fun a825StillGetsOnlySysmem() {
        val lines = huskChipPatchLines("Adreno825", androidSdk = 36)
        assertTrue(lines.contains("!TU_DEBUG=sysmem"))
        assertFalse(lines.any { it.contains("FD_DEV_FEATURES") })
    }

    @Test fun a740GetsUbwcHintOnlyOnAndroid15AndAbove() {
        assertFalse(huskChipPatchLines("Adreno740", androidSdk = 34).any { it.contains("FD_DEV_FEATURES") })
        assertTrue(
            huskChipPatchLines("Adreno (TM) 740", androidSdk = 35)
                .contains("!FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"),
        )
        assertTrue(
            huskChipPatchLines("Adreno740", androidSdk = 36)
                .contains("!FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"),
        )
        assertFalse(huskChipPatchLines("Adreno740", androidSdk = 35).any { it.contains("TU_DEBUG") })
    }

    @Test fun otherGpusDoNotGetTheA740Patch() {
        for (model in listOf("Adreno (TM) 750", "Adreno 730", "Adreno 735", "Adreno (TM) 830", "Mali-G715", "")) {
            assertFalse(
                model,
                huskChipPatchLines(model, androidSdk = 36).any { it.contains("FD_DEV_FEATURES") },
            )
        }
    }
}
