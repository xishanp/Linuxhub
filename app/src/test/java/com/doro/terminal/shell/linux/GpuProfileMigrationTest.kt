package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Test

class GpuProfileMigrationTest {
    @Test
    fun legacySoftwareMigratesWhenCompletePanVkStackIsPresent() {
        assertEquals(
            GpuProfile.MEDIATEK,
            GpuProfileMigration.resolve(
                requested = GpuProfile.SOFTWARE,
                enabled = true,
                markerExists = false,
                detected = GpuRenderMode.PANVK,
            ),
        )
    }

    @Test
    fun explicitSoftwareAfterMigrationIsNotOverridden() {
        assertEquals(
            GpuProfile.SOFTWARE,
            GpuProfileMigration.resolve(
                requested = GpuProfile.SOFTWARE,
                enabled = true,
                markerExists = true,
                detected = GpuRenderMode.PANVK,
            ),
        )
    }

    @Test
    fun disabledGpuNeverMigrates() {
        assertEquals(
            GpuProfile.SOFTWARE,
            GpuProfileMigration.resolve(
                requested = GpuProfile.SOFTWARE,
                enabled = false,
                markerExists = false,
                detected = GpuRenderMode.PANVK,
            ),
        )
    }

    @Test
    fun nonPanVkDeviceNeverMigrates() {
        assertEquals(
            GpuProfile.SOFTWARE,
            GpuProfileMigration.resolve(
                requested = GpuProfile.SOFTWARE,
                enabled = true,
                markerExists = false,
                detected = GpuRenderMode.VIRGL,
            ),
        )
    }

    @Test
    fun existingHardwareProfileIsNotRewritten() {
        assertEquals(
            GpuProfile.MEDIATEK,
            GpuProfileMigration.resolve(
                requested = GpuProfile.MEDIATEK,
                enabled = true,
                markerExists = false,
                detected = GpuRenderMode.PANVK,
            ),
        )
    }
}
