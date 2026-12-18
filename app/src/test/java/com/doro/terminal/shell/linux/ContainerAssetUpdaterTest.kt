package com.doro.terminal.shell.linux

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerAssetUpdaterTest {
    @Test
    fun parsesManifestWithHomePlaceholderAndDeletion() {
        val manifest = ContainerAssetUpdater.parseManifest(
            """
            # linuxhub-container-assets-v1
            revision	test-1
            file	home/@HOME@/.bashrc	0644	${sha("bash")}
            delete	etc/obsolete.conf
            """.trimIndent() + "\n",
        )

        assertEquals("test-1", manifest.revision)
        assertEquals(1, manifest.files.size)
        assertEquals("home/@HOME@/.bashrc", manifest.files.single().target)
        assertEquals(0b110100100, manifest.files.single().mode)
        assertEquals(listOf("etc/obsolete.conf"), manifest.deletions)
    }

    @Test
    fun appliesOnlyChangedFilesAndRemovesExplicitEntries() {
        val directory = Files.createTempDirectory("linuxhub-container-assets").toFile()
        try {
            val rootfs = File(directory, "rootfs").apply { mkdirs() }
            val payload = File(directory, "payload").apply { mkdirs() }
            val marker = File(rootfs, ".doro-container-assets-revision")

            File(rootfs, "etc").mkdirs()
            File(rootfs, "etc/same.txt").writeText("same")
            File(rootfs, "etc/obsolete.txt").writeText("old")

            writePayload(payload, "etc/new.txt", "new")
            writePayload(payload, "etc/same.txt", "same")
            writePayload(payload, "home/@HOME@/.bashrc", "bash")

            val manifest = ContainerAssetUpdater.parseManifest(
                """
                # linuxhub-container-assets-v1
                revision	test-2
                file	etc/new.txt	0644	${sha("new")}
                file	etc/same.txt	0644	${sha("same")}
                file	home/@HOME@/.bashrc	0644	${sha("bash")}
                delete	etc/obsolete.txt
                """.trimIndent() + "\n",
            )
            val modes = mutableMapOf<String, Int>()

            val result = ContainerAssetUpdater.apply(
                manifest = manifest,
                manifestFingerprint = "fingerprint-test-2",
                payloadRoot = payload,
                rootfs = rootfs,
                username = "husk",
                markerFile = marker,
                chmod = { file, mode -> modes[file.canonicalPath] = mode },
            )

            assertEquals(2, result.added)
            assertEquals(0, result.updated)
            assertEquals(1, result.unchanged)
            assertEquals(1, result.removed)
            assertTrue(result.shouldNotify)
            assertEquals("new", File(rootfs, "etc/new.txt").readText())
            assertEquals("bash", File(rootfs, "home/husk/.bashrc").readText())
            assertFalse(File(rootfs, "etc/obsolete.txt").exists())
            assertEquals(0b110100100, modes[File(rootfs, "etc/new.txt").canonicalPath])
            assertEquals(0b110100100, modes[File(rootfs, "home/husk/.bashrc").canonicalPath])
            assertTrue(marker.readText().startsWith("fingerprint-test-2\n"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsTamperedPayloadBeforeChangingRootfs() {
        val directory = Files.createTempDirectory("linuxhub-container-assets-tampered").toFile()
        try {
            val rootfs = File(directory, "rootfs").apply { mkdirs() }
            val payload = File(directory, "payload").apply { mkdirs() }
            File(rootfs, "etc").mkdirs()
            File(rootfs, "etc/old.txt").writeText("old")
            writePayload(payload, "etc/new.txt", "tampered")
            val manifest = ContainerAssetUpdater.parseManifest(
                """
                # linuxhub-container-assets-v1
                revision	test-3
                file	etc/new.txt	0644	${sha("expected")}
                """.trimIndent() + "\n",
            )

            val error = runCatching {
                ContainerAssetUpdater.apply(
                    manifest = manifest,
                    manifestFingerprint = "fingerprint-test-3",
                    payloadRoot = payload,
                    rootfs = rootfs,
                    username = "husk",
                    markerFile = File(rootfs, ".doro-container-assets-revision"),
                )
            }.exceptionOrNull()

            assertTrue(error?.message.orEmpty().contains("资产负载校验失败"))
            assertFalse(File(rootfs, "etc/new.txt").exists())
            assertEquals("old", File(rootfs, "etc/old.txt").readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun shippedDeltaUpdatesStaleContainerAndSecondPassIsIdempotent() {
        val manifestFile = File("src/main/assets/offline/container-assets.manifest")
        val packFile = File("src/main/assets/offline/container-assets.tar")
        assertTrue("missing shipped manifest", manifestFile.isFile)
        assertTrue("missing shipped update pack", packFile.isFile)
        val directory = Files.createTempDirectory("linuxhub-container-assets-integration").toFile()
        try {
            val manifestBytes = manifestFile.readBytes()
            val manifest = ContainerAssetUpdater.parseManifest(manifestBytes.toString(Charsets.UTF_8))
            val extracted = File(directory, "extracted").apply { mkdirs() }
            val noLinks = object : TarLinkOperations {
                override fun symbolicLink(target: String, linkPath: File) = error("unexpected symlink")
                override fun hardLink(target: File, linkPath: File) = error("unexpected hard link")
            }
            packFile.inputStream().use { input ->
                TarGzExtractor.extractWithLinks(
                    source = input,
                    destination = extracted,
                    linkOperations = noLinks,
                )
            }
            val rootfs = File(directory, "rootfs").apply { mkdirs() }
            File(rootfs, "etc").mkdirs()
            File(rootfs, "etc/hostname").writeText("localhost\n")
            val marker = File(rootfs, ".doro-container-assets-revision")
            val payloadRoot = File(extracted, "payload")
            val fingerprint = sha256(manifestBytes)
            val first = ContainerAssetUpdater.apply(
                manifest = manifest,
                manifestFingerprint = fingerprint,
                payloadRoot = payloadRoot,
                rootfs = rootfs,
                username = "husk",
                markerFile = marker,
            )
            assertEquals(manifest.files.size - 1, first.added)
            assertEquals(1, first.updated)
            assertEquals(0, first.removed)
            assertEquals(0, first.unchanged)
            assertTrue(first.shouldNotify)
            assertEquals("Linuxhub\n", File(rootfs, "etc/hostname").readText())
            assertEquals(
                manifest.files.first { it.target == "home/@HOME@/.bashrc" }.sha256,
                sha256(File(rootfs, "home/husk/.bashrc")),
            )

            val second = ContainerAssetUpdater.apply(
                manifest = manifest,
                manifestFingerprint = fingerprint,
                payloadRoot = payloadRoot,
                rootfs = rootfs,
                username = "husk",
                markerFile = marker,
            )
            assertEquals(0, second.added)
            assertEquals(0, second.updated)
            assertEquals(0, second.removed)
            assertEquals(manifest.files.size, second.unchanged)
            assertFalse(second.shouldNotify)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversal() {
        val directory = Files.createTempDirectory("linuxhub-container-assets-traversal").toFile()
        try {
            val rootfs = File(directory, "rootfs").apply { mkdirs() }
            val payload = File(directory, "payload").apply { mkdirs() }
            val outside = File(directory, "outside.txt").apply { writeText("original") }
            val manifest = ContainerAssetUpdater.parseManifest(
                """
                # linuxhub-container-assets-v1
                revision	test-4
                file	../outside.txt	0644	${sha("bad")}
                """.trimIndent() + "\n",
            )

            val error = runCatching {
                ContainerAssetUpdater.apply(
                    manifest = manifest,
                    manifestFingerprint = "fingerprint-test-4",
                    payloadRoot = payload,
                    rootfs = rootfs,
                    username = "husk",
                    markerFile = File(rootfs, ".doro-container-assets-revision"),
                )
            }.exceptionOrNull()

            assertTrue(error?.message.orEmpty().contains("越界") || error?.message.orEmpty().contains("非法"))
            assertEquals("original", outside.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun writePayload(root: File, relative: String, content: String) {
        val target = File(root, relative)
        target.parentFile?.mkdirs()
        target.writeText(content)
    }

    private fun sha(value: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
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
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
