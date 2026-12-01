package com.doro.terminal.shell.linux

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 守住「内置资源 + 期望摘要」这一对不能各自漂移。
 *
 * 真机踩过：vendor 归档补了一个 deb 之后 tar 重打了，但 VENDOR_APPS_SHA256
 * 还是旧值，于是初始化一路跑到 vendor 层才在校验处失败（界面只显示
 * "内置资源校验失败"）。这个测试把每一条 (asset, sha256) 都在构建期核一遍。
 */
class PinnedAssetDigestTest {
    @Test
    fun everyPinnedAssetMatchesItsDigest() {
        val pinned = LinuxContainerManager.pinnedAssetDigests()
        assertTrue("pinned asset list is suspiciously short", pinned.size >= 16)
        pinned.forEach { (asset, expected) ->
            val file = File("src/main/assets/$asset")
            assertTrue("missing asset: $asset", file.isFile)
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
            assertEquals("digest mismatch for $asset", expected, actual)
        }
    }
}
