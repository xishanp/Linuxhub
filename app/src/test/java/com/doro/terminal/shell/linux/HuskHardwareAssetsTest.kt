package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class HuskHardwareAssetsTest {
    @Test
    fun debugVariantDoesNotShadowTheCanonicalHardwareBridge() {
        assertFalse(
            "debug assets must not contain a second husk-bridges copy",
            File("src/debug/assets/husk/arm64-v8a/husk-bridges").exists(),
        )
    }

    @Test
    fun loaderAssetMatchesThePinnedP0StableDigest() {
        val file = File("src/main/assets/husk/arm64-v8a/libld.so")
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        // 单一真源：和运行时落地用的 LOADER_SHA256 必须是同一个常量。
        // 这一条以前各写一份，结果 asset 换了、常量没跟，装机后运行时**静默**
        // 沿用旧 loader（`loaderHash != LOADER_SHA256` 不成立就不复制），
        // 真机表现是「改了半天毫无效果」。2026-12-05 实际踩到。
        assertTrue(
            "loader asset drifted from HuskRuntime.LOADER_SHA256: $actual != ${HuskRuntime.LOADER_SHA256}",
            actual == HuskRuntime.LOADER_SHA256,
        )
    }


    @Test
    fun guestRuntimeAssetsRemainInApkAndMatchPinnedDigests() {
        assertEquals("0.0.49", HuskRuntime.VERSION)
        val assets = File("src/main/assets/husk/arm64-v8a")
        val expected = mapOf(
            "libld.so" to HuskRuntime.LOADER_SHA256,
            "libc.so.6" to HuskRuntime.LIBC_PATCHED_SHA256,
            "husk-usermgr" to HuskRuntime.USERMGR_SHA256,
            "husk-ldconfig" to HuskRuntime.LDCONFIG_SHA256,
            "husk-su" to HuskRuntime.SU_SHA256,
            "husk-init" to HuskRuntime.HUSK_INIT_SHA256,
            "husk-session-init.sh" to HuskRuntime.HUSK_SESSION_INIT_SHA256,
            "services.conf.example" to HuskRuntime.SERVICES_CONF_TEMPLATE_SHA256,
            "libgstpipewire.so" to HuskRuntime.GST_PIPEWIRE_SHA256,
            "libhusk_v4l2.so" to HuskRuntime.V4L2_BRIDGE_SHA256,
        )
        expected.forEach { (name, want) ->
            val file = File(assets, name)
            assertTrue("$name is missing from APK runtime structure", file.isFile)
            assertEquals("runtime asset drifted: $name", want, sha256(file))
        }
        listOf("mali-vk", "mali-vk-newgen", "mutter-wd", "va").forEach { dir ->
            assertTrue("$dir runtime structure is missing from APK", File("src/main/assets/husk/$dir").isDirectory)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun hardwareBridgeAndRuntimeAssetsArePresentAndAreElves() {
        val assets = File("src/main/assets/husk/arm64-v8a")
        val minimumSizes = mapOf(
            "husk-bridges" to 100_000L,
            "libld.so" to 100_000L,
        )

        minimumSizes.forEach { (name, minimumSize) ->
            val file = File(assets, name)
            assertTrue("$name is missing", file.isFile)
            assertTrue("$name is too small to be a runtime asset", file.length() >= minimumSize)
            assertTrue("$name is not an ELF file", file.inputStream().use { stream ->
                val magic = ByteArray(4)
                stream.read(magic) == magic.size &&
                    magic.contentEquals(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
            })
        }
    }
}
