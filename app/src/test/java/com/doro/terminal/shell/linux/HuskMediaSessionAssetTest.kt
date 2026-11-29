package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HuskMediaSessionAssetTest {
    @Test
    fun pipewireAndWireplumberBothReceiveV4l2Preload() {
        val script = mediaSessionScript().readText()
        val preloadCount = script.lineSequence()
            .count { it.contains("LD_PRELOAD=\"\$V4L2_PRELOAD\"") }

        assertEquals(2, preloadCount)
        assertTrue(script.contains("pipewire -c \"\$CONFIG\""))
        assertTrue(script.contains("wireplumber -c \"\$WP_CONFIG\""))
    }

    @Test
    fun mediaSessionHelperHasValidShellSyntax() {
        val validation = ProcessBuilder("/bin/sh", "-n", mediaSessionScript().path)
            .redirectErrorStream(true)
            .start()
        val diagnostics = validation.inputStream.bufferedReader().use { it.readText() }

        assertEquals(diagnostics, 0, validation.waitFor())
    }

    private fun mediaSessionScript(): File =
        File("src/main/assets/desktop/gnome/husk-media-session.sh")
}
