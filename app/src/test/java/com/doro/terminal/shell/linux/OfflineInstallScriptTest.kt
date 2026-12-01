package com.doro.terminal.shell.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineInstallScriptTest {
    @Test
    fun failsWhenManifestIsMissingOrEmpty() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertTrue(script.contains("manifest=/var/cache/doro-offline/bootstrap-packages.txt"))
        assertTrue(script.contains("test -s \"\$manifest\""))
    }

    @Test
    fun installsDependencyBatchesWithCompleteDpkgRuns() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertTrue(script.contains("while IFS= read -r package"))
        assertTrue(script.contains("install_batch()"))
        assertTrue(script.contains("install_one()"))
        assertTrue(script.contains("dpkg \$dpkg_opts --unpack \"\$1\""))
        assertTrue(script.contains("dpkg \$dpkg_opts --configure -a"))
        // 批次入口必须先定义、后使用
        assertTrue(script.indexOf("install_batch()") < script.indexOf("install_batch \"\$batch\""))
    }

    @Test
    fun neverUsesOnlinePackageRepair() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertFalse(script.contains("apt-get"))
        assertFalse(script.contains("--unpack \"\$package\" || true"))
        assertFalse(script.contains("--unpack \"\$1\" || true"))
    }

    /**
     * 单个包失败不再当场中止：先记下来继续装，最后统一补一轮再报。
     * 这是「一屏红字、真正原因在最末尾」那个问题的另一半——失败信息必须是
     * 「哪几个包没装上」，不是几千行 Preparing to unpack。
     */
    @Test
    fun recordsFailedPackagesInsteadOfAbortingTheWholeRun() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertTrue(script.contains("failed=/tmp/doro-dpkg-failed"))
        assertTrue(script.contains(">> \"\$failed\""))
        assertTrue(script.contains("HUSK_DPKG_RETRY_PASS"))
        assertTrue(script.contains("HUSK_DPKG_FAILED_PACKAGE"))
        assertTrue(script.contains("install_batch \"\$failed.1\""))
        // 审计仍然在最后，且失败一定以非零退出
        assertTrue(script.indexOf("dpkg -C") > script.indexOf("--configure -a"))
        assertTrue(script.indexOf("HUSK_DPKG_FAILED_PACKAGE") < script.indexOf("exit 1"))
    }

    @Test
    fun suppressesAllConfigurationPrompts() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertTrue(script.contains("DEBIAN_FRONTEND=noninteractive"))
        assertTrue(script.contains("--force-confdef --force-confold"))
        assertTrue(script.contains("UCF_FORCE_CONFFOLD=1"))
    }

    @Test
    fun auditsTheFinalDpkgState() {
        val script = OfflineInstallScript.build("bootstrap-packages.txt")
        assertTrue(script.contains("dpkg -C"))
        assertTrue(script.indexOf("--configure -a") < script.indexOf("dpkg -C"))
    }
}
