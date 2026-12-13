package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DeviceGpuProbeTest {
    @Test fun productDefaultIsSoftwareRendering() {
        assertEquals(GpuRenderMode.SOFTWARE, GpuRenderMode.DEFAULT)
    }

    @Test fun completeAdrenoKgslStackUsesNativeOpenGl() {
        assertEquals(
            GpuRenderMode.ZINK,
            DeviceGpuProbe.select("qti adreno 825", hasKgslDevice = true, hasDriverStack = true),
        )
    }

    @Test fun incompleteDriverStackFallsBackToSoftware() {
        assertEquals(
            GpuRenderMode.SOFTWARE,
            DeviceGpuProbe.select("qti adreno 825", hasKgslDevice = true, hasDriverStack = false),
        )
    }

    @Test fun inaccessibleKgslDeviceFallsBackToSoftware() {
        assertEquals(
            GpuRenderMode.SOFTWARE,
            DeviceGpuProbe.select("qti adreno 825", hasKgslDevice = false, hasDriverStack = true),
        )
    }

    @Test fun completeMaliPanVKStackUsesNativeOpenGl() {
        assertEquals(
            GpuRenderMode.PANVK,
            DeviceGpuProbe.select(
                "mediatek mt6893 mali-g77",
                hasKgslDevice = false,
                hasDriverStack = false,
                hasMaliDevice = true,
                hasPanvkGuestStack = true,
            ),
        )
    }

    @Test fun incompleteMaliPanVKStackFallsBackToSoftware() {
        assertEquals(
            GpuRenderMode.SOFTWARE,
            DeviceGpuProbe.select(
                "mediatek mt6893 mali-g77",
                hasKgslDevice = false,
                hasDriverStack = false,
                hasMaliDevice = true,
                hasPanvkGuestStack = false,
            ),
        )
    }

    @Test fun completeMediatekVirtioGuestStackUsesVirgl() {
        assertEquals(
            GpuRenderMode.VIRGL,
            DeviceGpuProbe.select(
                "mediatek mt6893 mali-g77",
                hasKgslDevice = false,
                hasDriverStack = false,
                hasVirglGuestStack = true,
            ),
        )
    }

    @Test fun mediatekWithoutGuestDriverFallsBackToSoftware() {
        assertEquals(
            GpuRenderMode.SOFTWARE,
            DeviceGpuProbe.select(
                "mediatek mt6893 mali-g77",
                hasKgslDevice = false,
                hasDriverStack = false,
                hasVirglGuestStack = false,
            ),
        )
    }

    @Test fun modeMapsBackToThePersistedVendorProfile() {
        assertEquals(GpuProfile.QUALCOMM, GpuRenderMode.ZINK.toProfile())
        assertEquals(GpuProfile.MEDIATEK, GpuRenderMode.PANVK.toProfile())
        assertEquals(GpuProfile.MEDIATEK, GpuRenderMode.VIRGL.toProfile())
        assertEquals(GpuProfile.SOFTWARE, GpuRenderMode.SOFTWARE.toProfile())
    }

    @Test fun readableWritableCharacterDeviceIsAcceptedAsGpuHandle() {
        assertTrue(DeviceGpuProbe.isUsableKgslDevice(File("/dev/null")))
        assertTrue(DeviceGpuProbe.isUsableMaliDevice(File("/dev/null")))
    }

    @Test fun maliKernelNodeWinsOverGenericAndroidIdentity() {
        assertEquals(
            GpuRenderMode.PANVK,
            DeviceGpuProbe.select(
                gpuIdentity = "Android generic device",
                hasKgslDevice = false,
                hasDriverStack = false,
                hasMaliDevice = true,
                hasPanvkGuestStack = true,
            ),
        )
    }

    @Test fun newgenPanvkStackCountsAsACompleteMaliStack() {
        val root = Files.createTempDirectory("linuxhub-gpu-probe").toFile()
        try {
            File(root, DeviceGpuProbe.PANVK_NEWGEN_ICD).apply {
                parentFile?.mkdirs()
                writeText("{}")
            }
            File(root, DeviceGpuProbe.PANVK_NEWGEN_LIB).apply {
                parentFile?.mkdirs()
                writeText("")
            }
            assertTrue(!DeviceGpuProbe.hasPanvkGuestDriver(root))
            DeviceGpuProbe.PANVK_NEWGEN_RUNTIME_LIBS.forEach { path ->
                File(root, path).apply {
                    parentFile?.mkdirs()
                    writeText("")
                }
            }
            assertTrue(DeviceGpuProbe.hasPanvkGuestDriver(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
