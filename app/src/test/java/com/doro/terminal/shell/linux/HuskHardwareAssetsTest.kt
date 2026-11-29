package com.doro.terminal.shell.linux

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class HuskHardwareAssetsTest {
    @Test
    fun debugVariantDoesNotShadowTheCanonicalHardwareBridge() {
        assertFalse(
            "debug assets must not contain a second husk-bridges copy",
            File("src/debug/assets/husk/arm64-v8a/husk-bridges").exists(),
        )
    }

    @Test
    fun hardwareBridgeAndRuntimeAssetsArePresentAndAreElves() {
        val assets = File("src/main/assets/husk/arm64-v8a")
        val minimumSizes = mapOf(
            "husk-bridges" to 100_000L,
            "libhusk_v4l2.so" to 100_000L,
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
