package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class HuskRuntimeStatusTest {
    @Test
    fun parserKeepsPresentationAndHuskStateSeparate() {
        val rows = HuskRuntimeStatus.parseCapabilities(
            """
            # husk-capabilities v1
            caps|camera|present=yes|husk=degraded
            caps|encoder|present=no|husk=ready
            """.trimIndent(),
        )

        assertTrue(rows.present("camera"))
        assertFalse(rows.present("encoder"))
    }

    @Test
    fun socketAndIioEvidencePromoteEndpointsButDeclarationDoesNot() {
        val files = Files.createTempDirectory("husk-status")
        try {
            val rootfs = files.resolve("linux/distributions/ubuntu-24.04/rootfs")
            Files.createDirectories(rootfs.resolve("run/husk"))
            Files.createDirectories(rootfs.resolve("tmp/runtime-ubuntu"))
            Files.createDirectories(rootfs.resolve("sys/class/iio/iio:device0"))
            Files.writeString(rootfs.resolve("run/husk/camera.sock"), "")
            Files.writeString(rootfs.resolve("run/husk/audio-in.sock"), "")
            Files.writeString(rootfs.resolve("tmp/runtime-ubuntu/pipewire-0"), "")
            Files.writeString(rootfs.resolve("tmp/runtime-ubuntu/husk-media-pipewire.pid"), "1\n")
            Files.writeString(
                files.resolve("husk-capabilities.txt"),
                "caps|camera|present=yes\n" +
                    "caps|audio-in|present=yes\n" +
                    "caps|audio-out|present=yes\n" +
                    "caps|sensors|present=yes\n" +
                    "caps|encoder|present=yes\n",
            )

            val snapshot = HuskRuntimeStatus.inspect(
                filesDir = files.toFile(),
                debugHost = true,
                desktopRunning = false,
                bridgeRunning = true,
            )

            assertEquals(HuskEndpointState.ACTIVE, snapshot.state("camera"))
            assertEquals(HuskEndpointState.ACTIVE, snapshot.state("audio-in"))
            assertEquals(HuskEndpointState.ACTIVE, snapshot.state("sensors"))
            assertEquals(HuskEndpointState.READY, snapshot.state("audio-out"))
            assertEquals(HuskEndpointState.LIMITED, snapshot.state("encoder"))
            assertTrue(snapshot.mediaRunning)
            assertTrue(snapshot.bridgeRunning)
        } finally {
            deleteRecursively(files)
        }
    }

    @Test
    fun publishedBuildNeverClaimsDebugBridgeReady() {
        val files = Files.createTempDirectory("husk-status-release")
        try {
            Files.createDirectories(files.resolve("linux/distributions/ubuntu-24.04/rootfs/run/husk"))
            Files.writeString(
                files.resolve("husk-capabilities.txt"),
                "caps|camera|present=yes\n",
            )
            val snapshot = HuskRuntimeStatus.inspect(
                filesDir = files.toFile(),
                debugHost = false,
                desktopRunning = false,
                bridgeRunning = true,
            )
            assertEquals(HuskEndpointState.NOT_ENABLED, snapshot.state("camera"))
        } finally {
            deleteRecursively(files)
        }
    }

    private fun HuskRuntimeSnapshot.state(id: String): HuskEndpointState =
        endpoints.single { it.id == id }.state

    private fun deleteRecursively(path: Path) {
        Files.walk(path).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }
}
