package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * 守住无 root 系统集成兼容壳（app/src/main/assets/husk/compat/）。
 *
 * 这一组壳是 spark-store 等第三方 .deb 安装链在 Husk 里能走通的前提：
 * pkexec→husk-su、systemctl 兼容壳、policy-rc.d=101、who/loginctl。
 * 壳是纯 shell 脚本，摘要必须和 HuskRuntime 里安装时用的常量一致，
 * 否则 ensureInstalled 会装回旧版或者直接 check 失败。
 */
class SystemCompatWrappersTest {
    private val dir = File("src/main/assets/husk/compat")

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
    fun compatWrappersMatchHuskRuntimePins() {
        val expected = mapOf(
            "pkexec" to HuskRuntime.COMPAT_PKEXEC_SHA256,
            "systemctl" to HuskRuntime.COMPAT_SYSTEMCTL_SHA256,
            "loginctl" to HuskRuntime.COMPAT_LOGINCTL_SHA256,
            "systemd-detect-virt" to HuskRuntime.COMPAT_DETECT_VIRT_SHA256,
            "who" to HuskRuntime.COMPAT_WHO_SHA256,
            "policy-rc.d" to HuskRuntime.COMPAT_POLICY_RC_D_SHA256,
        )
        expected.forEach { (name, want) ->
            val file = File(dir, name)
            assertTrue("$name missing from husk/compat", file.isFile)
            assertEquals("compat asset drifted: $name", want, sha256(file))
            val text = file.readText()
            assertTrue("$name missing the Husk wrapper header", text.startsWith("#!/bin/sh\n# Husk:"))
            assertTrue("$name is too long for the 4096-byte wrapper marker", file.length() < 4096)
        }
    }

    @Test
    fun compatToolsAreShippedAndMatchHuskRuntimePins() {
        val expected = mapOf(
            "aria2c" to HuskRuntime.COMPAT_ARIA2C_SHA256,
            "libaria2.so.0" to HuskRuntime.COMPAT_LIBARIA2_SHA256,
            "libssh2.so.1" to HuskRuntime.COMPAT_LIBSSH2_SHA256,
            "notify-send" to HuskRuntime.COMPAT_NOTIFY_SEND_SHA256,
        )
        expected.forEach { (name, want) ->
            val file = File(dir, name)
            assertTrue("$name missing from husk/compat", file.isFile)
            assertEquals("compat tool drifted: $name", want, sha256(file))
            val magic = file.inputStream().use { stream ->
                ByteArray(4).also { stream.read(it) }
            }
            assertTrue(
                "$name must be an aarch64 ELF (starts 7f 45 4c 46)",
                magic.contentEquals(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())),
            )
        }
    }

    @Test
    fun deepinCompatDebIsShippedAndCarriesTheProvides() {
        val file = File(dir, HuskRuntime.COMPAT_DEEPIN_DEB)
        assertTrue("${HuskRuntime.COMPAT_DEEPIN_DEB} missing from husk/compat", file.isFile)
        assertEquals(
            "deepin compat deb drifted from HuskRuntime.COMPAT_DEEPIN_DEB_SHA256",
            HuskRuntime.COMPAT_DEEPIN_DEB_SHA256,
            sha256(file),
        )
        val magic = file.inputStream().use { stream -> ByteArray(8).also { stream.read(it) } }
        assertEquals("not an ar/deb archive", "!<arch>\n", String(magic, Charsets.ISO_8859_1))
    }

    @Test
    fun policyRcDRefusesServiceStartLikeContainerConventions() {
        val text = File(dir, "policy-rc.d").readText()
        assertTrue(text.contains("exit 101"))
        val result = run(File(dir, "policy-rc.d"))
        assertEquals(101, result.exit)
    }

    @Test
    fun systemctlLetsMaintainerScriptVerbsSucceedButAnswersQueriesHonestly() {
        val script = File(dir, "systemctl").absolutePath
        listOf(
            listOf("daemon-reload"),
            listOf("enable", "spark-update-notifier"),
            listOf("start", "spark-update-notifier"),
            listOf("stop", "spark-update-notifier"),
            listOf("disable", "spark-update-notifier"),
            listOf("enable", "--now", "spark-update-notifier.service"),
            listOf("restart", "spark-update-notifier"),
        ).forEach { args ->
            val result = exec("/bin/sh", script, *args.toTypedArray())
            assertEquals("systemctl $args should succeed", 0, result.exit)
        }

        val active = exec("/bin/sh", script, "is-active", "foo.service")
        assertEquals(3, active.exit)
        assertEquals("inactive", active.out.trim())

        val quietActive = exec("/bin/sh", script, "--quiet", "is-active", "foo.service")
        assertEquals(3, quietActive.exit)
        assertEquals("", quietActive.out.trim())

        val enabled = exec("/bin/sh", script, "is-enabled", "foo.service")
        assertEquals(1, enabled.exit)
        assertEquals("disabled", enabled.out.trim())

        val running = exec("/bin/sh", script, "is-system-running")
        assertEquals(1, running.exit)

        val version = exec("/bin/sh", script, "--version")
        assertEquals(0, version.exit)
        assertTrue(version.out.contains("systemd"))
    }

    @Test
    fun pkexecForwardsCommandAndUserToHuskSu() {
        val temp = Files.createTempDirectory("husk-pkexec-test").toFile()
        try {
            val fake = File(temp, "fake-husk-su")
            fake.writeText("#!/bin/sh\necho \"HUSK_SUDO=\${HUSK_SUDO:-} PKEXEC_UID=\${PKEXEC_UID:-} ARGS=\$*\"\n")
            fake.setExecutable(true)
            // 把壳里的绝对路径换成本地假 husk-su，验证参数翻译本身。
            val script = File(temp, "pkexec")
            script.writeText(
                File(dir, "pkexec").readText().replace("/usr/sbin/husk-su", fake.absolutePath),
            )
            script.setExecutable(true)

            val direct = exec("/bin/sh", script.absolutePath, "/usr/local/bin/ssinstall", "/tmp/app.deb", "--delete-after-install")
            assertEquals(0, direct.exit)
            assertEquals(
                "HUSK_SUDO=1 PKEXEC_UID=${uid()} ARGS=/usr/local/bin/ssinstall /tmp/app.deb --delete-after-install",
                direct.out.trim(),
            )

            val withUser = exec("/bin/sh", script.absolutePath, "--user", "root", "/bin/foo")
            assertEquals("HUSK_SUDO=1 PKEXEC_UID=${uid()} ARGS=-u root /bin/foo", withUser.out.trim())

            val inlineUser = exec("/bin/sh", script.absolutePath, "--user=root", "/bin/foo")
            assertEquals("HUSK_SUDO=1 PKEXEC_UID=${uid()} ARGS=-u root /bin/foo", inlineUser.out.trim())

            val envCall = exec(
                "/bin/sh",
                script.absolutePath,
                "--disable-internal-agent",
                "env",
                "DISPLAY=:0",
                "/usr/bin/spark-update-tool",
            )
            assertEquals(
                "HUSK_SUDO=1 PKEXEC_UID=${uid()} ARGS=env DISPLAY=:0 /usr/bin/spark-update-tool",
                envCall.out.trim(),
            )
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun compatWrapperMarkerDoesNotMatchDistroBinaries() {
        // 壳的识别条件是文件头；原版 pkexec/systemctl 是 ELF，绝不命中。
        val elf = File("src/main/assets/husk/arm64-v8a/husk-su")
        assertTrue(elf.isFile)
        assertFalse(elf.readText().startsWith("#!/bin/sh\n# Husk:"))
    }


    private fun uid(): String {
        val process = ProcessBuilder("/bin/sh", "-c", "id -u").start()
        val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
        process.waitFor()
        return out
    }

    private data class Result(val exit: Int, val out: String)

    private fun run(script: File): Result = exec("/bin/sh", script.absolutePath)

    private fun exec(vararg cmd: String): Result {
        val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        return Result(exit, out)
    }
}
