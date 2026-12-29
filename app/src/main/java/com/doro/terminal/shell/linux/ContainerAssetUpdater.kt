package com.doro.terminal.shell.linux

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Result of one overwrite-install asset synchronization pass.
 *
 * [added] / [updated] / [removed] are computed from actual destination file
 * hashes, not from the APK version. That keeps the update page tied to real
 * changes in the existing container instead of popping on every app launch.
 */
data class ContainerAssetUpdateResult(
    val revision: String = "",
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val unchanged: Int = 0,
    val alreadyCurrent: Boolean = false,
    val error: String? = null,
) {
    val changed: Int get() = added + updated + removed
    val shouldNotify: Boolean get() = error == null && !alreadyCurrent && changed > 0
}

internal data class ContainerAssetEntry(
    val target: String,
    val mode: Int,
    val sha256: String,
)

internal data class ContainerAssetManifest(
    val revision: String,
    val files: List<ContainerAssetEntry>,
    val deletions: List<String>,
)

/**
 * Generic, data-driven updater for the APK-owned part of an existing rootfs.
 *
 * The pack contains only changed container files. Each entry is verified
 * against the manifest hash before anything is written; identical files are
 * skipped, replacements are atomic, and deletions are explicit. Adding a new
 * image fix therefore only requires regenerating the manifest + tar, not
 * editing this updater or adding another startup patch.
 *
 * User data is out of scope: manifests must not list anything under `home/`
 * (see [checkNotUserHome]) — the updater only owns system paths.
 */
internal object ContainerAssetUpdater {
    private const val HEADER = "# linuxhub-container-assets-v1"
    private val SHA256 = Regex("[0-9a-fA-F]{64}")
    private val USERNAME = Regex("[A-Za-z0-9._-]+")

    fun parseManifest(text: String): ContainerAssetManifest {
        var sawHeader = false
        var revision: String? = null
        val files = mutableListOf<ContainerAssetEntry>()
        val deletions = mutableListOf<String>()

        text.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trimEnd('\r')
            if (line.isBlank() || line.startsWith("#")) {
                if (!sawHeader && line == HEADER) sawHeader = true
                return@forEachIndexed
            }
            check(sawHeader) {
                tr(R.string.install_manifest_missing_header, index + 1)
            }
            val columns = line.split('\t')
            when (columns[0]) {
                "revision" -> {
                    check(columns.size == 2) {
                        tr(R.string.install_manifest_bad_revision_field, index + 1)
                    }
                    check(revision == null) {
                        tr(R.string.install_manifest_duplicate_revision, index + 1)
                    }
                    revision = columns[1].trim().also { value ->
                        check(value.isNotEmpty() && value.none { it == '\u0000' || it == '\r' || it == '\n' }) {
                            tr(R.string.install_manifest_empty_revision, index + 1)
                        }
                    }
                }

                "file" -> {
                    check(columns.size == 4) {
                        tr(R.string.install_manifest_bad_file_field, index + 1)
                    }
                    val target = columns[1]
                    checkNotUserHome(target, index + 1)
                    val mode = columns[2].toIntOrNull(8)
                        ?: error(tr(R.string.install_manifest_bad_file_mode, index + 1))
                    check(mode in 0..0xFFF) {
                        tr(R.string.install_manifest_file_mode_out_of_range, index + 1)
                    }
                    val digest = columns[3].trim()
                    check(SHA256.matches(digest)) {
                        tr(R.string.install_manifest_bad_sha256, index + 1)
                    }
                    files += ContainerAssetEntry(target, mode, digest.lowercase())
                }

                "delete" -> {
                    check(columns.size == 2) {
                        tr(R.string.install_manifest_bad_delete_field, index + 1)
                    }
                    checkNotUserHome(columns[1], index + 1)
                    deletions += columns[1]
                }

                else -> error(
                    tr(R.string.install_manifest_unknown_field, columns[0], index + 1),
                )
            }
        }

        check(sawHeader) { tr(R.string.install_manifest_missing_header_marker, HEADER) }
        val parsedRevision = revision
            ?: error(tr(R.string.install_manifest_missing_revision))
        val allTargets = files.map { it.target } + deletions
        check(allTargets.size == allTargets.toSet().size) {
            tr(R.string.install_manifest_duplicate_target)
        }
        return ContainerAssetManifest(parsedRevision, files, deletions)
    }

    /**
     * 家目录（`home/...`、`home/@HOME@/...`）是用户自己的数据，资产包一律不许碰。
     *
     * 以前增量包里带了 `home/@HOME@/.bashrc`、`home/@HOME@/.config/dconf/user`、
     * `home/@HOME@/.config/fastfetch/config.jsonc`，`apply` 又按「哈希不同即覆盖」
     * 写回去——用户改过的 `~/.bashrc`、dconf 设置每来一次 APK 更新就被冲掉一次。
     * 这里直接拒绝，让问题在 CI（verify-shipping-assets.py）和单测里就暴露，而不是
     * 悄悄覆盖用户的文件。
     */
    private fun checkNotUserHome(target: String, line: Int) {
        check(target != "home" && !target.startsWith("home/")) {
            tr(R.string.install_manifest_home_forbidden, line, target)
        }
    }

    fun apply(
        manifest: ContainerAssetManifest,
        manifestFingerprint: String,
        payloadRoot: File,
        rootfs: File,
        username: String,
        markerFile: File,
        chmod: (File, Int) -> Unit = { _, _ -> },
    ): ContainerAssetUpdateResult {
        check(rootfs.isDirectory) {
            tr(R.string.install_assets_rootfs_missing, rootfs.path)
        }
        check(payloadRoot.isDirectory) {
            tr(R.string.install_assets_payload_dir_missing, payloadRoot.path)
        }
        val root = rootfs.canonicalFile.toPath()
        val payload = payloadRoot.canonicalFile.toPath()

        // Verify every source and target before touching the live container.
        val planned = manifest.files.map { entry ->
            val source = resolveRelative(payload, entry.target)
            check(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                tr(R.string.install_assets_payload_file_missing, entry.target)
            }
            val actual = sha256(source.toFile())
            check(actual == entry.sha256) {
                tr(
                    R.string.install_assets_payload_checksum_failed,
                    entry.target,
                    entry.sha256,
                    actual,
                )
            }
            val destination = resolveRelative(root, entry.target, username, expandHome = true)
            PlannedWrite(entry, source.toFile(), destination.toFile())
        }
        val deletionTargets = manifest.deletions.map {
            resolveRelative(root, it, username, expandHome = true).toFile()
        }

        var added = 0
        var updated = 0
        var removed = 0
        var unchanged = 0

        planned.forEach { write ->
            val destination = write.destination
            val exists = existsNoFollow(destination)
            val same = exists &&
                !Files.isSymbolicLink(destination.toPath()) &&
                destination.isFile &&
                sha256(destination) == write.entry.sha256
            if (same) {
                // 哈希相同不代表权限正确：资产包早期把可执行位写丢过
                // （/usr/bin/gnome-control-center 变成 0644 后，GNOME Shell
                // 认为 Exec 不存在，把「设置」从应用列表里整块摘掉了）。
                // 清单带每个文件的目标权限，判重时按清单补齐；权限本来就
                // 对的话 chmod 是空操作。
                runCatching { chmod(destination, write.entry.mode) }
                    .onFailure {
                        throw IllegalStateException(
                            tr(R.string.install_assets_fix_permissions_failed, destination.path, it.message.orEmpty()),
                            it,
                        )
                    }
                unchanged++
                return@forEach
            }
            check(!destination.isDirectory) {
                tr(R.string.install_assets_target_is_directory, destination.path)
            }
            ensureNewParentDirectories(rootfs, destination, chmod)
            atomicCopy(write.source, destination, write.entry.mode, chmod)
            if (exists) updated++ else added++
        }

        deletionTargets.forEach { target ->
            if (existsNoFollow(target)) {
                Files.delete(target.toPath())
                removed++
            }
        }

        writeMarker(markerFile, manifestFingerprint, manifest.revision)
        return ContainerAssetUpdateResult(
            revision = manifest.revision,
            added = added,
            updated = updated,
            removed = removed,
            unchanged = unchanged,
        )
    }

    private data class PlannedWrite(
        val entry: ContainerAssetEntry,
        val source: File,
        val destination: File,
    )

    private fun resolveRelative(
        root: Path,
        template: String,
        username: String? = null,
        expandHome: Boolean = false,
    ): Path {
        check(template.isNotEmpty() && template.none { it == '\u0000' || it == '\r' || it == '\n' }) {
            tr(R.string.install_assets_invalid_path, template.ifEmpty { "<empty>" })
        }
        val expanded = if (template.contains("@HOME@") && expandHome) {
            check(username != null && USERNAME.matches(username)) {
                tr(R.string.install_assets_invalid_username)
            }
            template.replace("@HOME@", username)
        } else {
            template
        }
        check(expanded.isNotEmpty() && !expanded.startsWith("/") && !expanded.contains('\\')) {
            tr(R.string.install_assets_path_not_relative, template)
        }
        check(expanded.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            tr(R.string.install_assets_path_invalid_segment, template)
        }
        val resolved = root.resolve(expanded).normalize()
        check(resolved.startsWith(root) && resolved != root) {
            tr(R.string.install_assets_path_outside_root, template)
        }
        return resolved
    }

    private fun existsNoFollow(file: File): Boolean =
        Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun ensureNewParentDirectories(
        rootfs: File,
        destination: File,
        chmod: (File, Int) -> Unit,
    ) {
        val root = rootfs.canonicalFile
        val missing = mutableListOf<File>()
        var directory = destination.parentFile
        while (directory != null && directory != root && !directory.exists()) {
            missing += directory
            directory = directory.parentFile
        }
        destination.parentFile?.mkdirs()
        missing.forEach { runCatching { chmod(it, 0b111101101) } } // 0755
    }

    private fun atomicCopy(
        source: File,
        destination: File,
        mode: Int,
        chmod: (File, Int) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        val temporary = File(
            destination.parentFile,
            ".${destination.name}.doro-update-${System.nanoTime()}",
        )
        try {
            source.inputStream().use { input ->
                temporary.outputStream().use(input::copyTo)
            }
            try {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            chmod(destination, mode)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun writeMarker(marker: File, fingerprint: String, revision: String) {
        marker.parentFile?.mkdirs()
        val temporary = File(marker.parentFile, ".${marker.name}.tmp-${System.nanoTime()}")
        try {
            temporary.writeText("$fingerprint\n$revision\n")
            try {
                Files.move(
                    temporary.toPath(),
                    marker.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    marker.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            if (temporary.exists()) temporary.delete()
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
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
