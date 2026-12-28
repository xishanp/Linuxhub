package com.doro.terminal.shell.linux

import java.io.File
import java.security.MessageDigest

internal data class MesaRuntimeFile(
    val relativePath: String,
    val size: Long,
    val sha256: String,
)

internal object MesaGpuRuntime {
    const val VERSION = "mesa-27.0.0-devel-20261025-r3"

    // swrast loads libdril_dri.so, which then resolves the matching Gallium
    // driver. A valid Mesa 27 marker alone is not enough: older rootfs images
    // can already contain that marker while shipping the stale DRI dispatcher.
    val criticalFiles = listOf(
        MesaRuntimeFile(
            relativePath = "usr/lib/aarch64-linux-gnu/dri/libdril_dri.so",
            size = 144_496L,
            sha256 = "7c8e66193a9b9bb0e66c8b33e610c58d88df2758fff24c8e7c37528bbf503e95",
        ),
        MesaRuntimeFile(
            relativePath = "usr/lib/aarch64-linux-gnu/libEGL_mesa.so.0.0.0",
            size = 475_264L,
            sha256 = "44fe31abcb75aa61f89ad54979d632baadf430b014d829a21b9a4bcde8d18bdb",
        ),
        MesaRuntimeFile(
            relativePath = "usr/lib/aarch64-linux-gnu/libgallium-27.0.0-devel.so",
            size = 18_034_632L,
            sha256 = "7275d2d8264dbca6bb40749efe48b8a1bb814545d3fe483b30b59fdf84ac729e",
        ),
    )

    fun isReady(
        rootfsDir: File,
        marker: File,
        files: List<MesaRuntimeFile> = criticalFiles,
    ): Boolean =
        marker.isFile &&
            marker.readText().trim() == VERSION &&
            filesReady(rootfsDir, files)

    fun filesReady(
        rootfsDir: File,
        files: List<MesaRuntimeFile> = criticalFiles,
    ): Boolean = files.all { expected ->
        val actual = File(rootfsDir, expected.relativePath)
        actual.isFile &&
            actual.length() == expected.size &&
            sha256(actual) == expected.sha256
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
}
