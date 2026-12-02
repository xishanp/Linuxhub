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
        assertTrue(script.contains("dpkg \$dpkg_opts --force-depends --unpack \"\$1\""))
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

    /**
     * 真机失败链：上一轮中断留下「已解包未配置」的 python3.12-minimal，
     * python3-minimal / python3 的 pre-depends 连续失败，收尾审计剩一堆
     * "only half configured"，整轮 exit 1。脚本必须：
     *  · 开工前先配置掉遗留的未配置包；
     *  · 收尾按 dpkg -C 的结论逐个 --configure，并且多轮收敛；
     *  · 审计按行打印，不糊成一整行红字。
     */
    /**
     * 解包阶段必须绕开 Pre-Depends 校验：离线清单按包名排序，
     * python3-minimal 排在 python3.12-minimal 之后、且后者还没 configure，
     * 一旦在 unpack 阶段校验 predep，整条依赖链就塌。顺序交给
     * 收尾的 --configure -a（dpkg 按依赖拓扑排序）。
     */
    @Test
    fun unpacksWithoutPreDependencyChecks() {
        val script = OfflineInstallScript.build("gnome-packages.txt")
        assertTrue(script.contains("--force-depends --unpack \"\$1\""))
        assertTrue(script.contains("HUSK_DPKG_ERROR_LINE"))
        assertTrue(script.contains("errors=/tmp/doro-dpkg-errors"))
    }

    /**
     * 729 个包解包完之后的收尾阶段必须可见：每个待配置包打一条
     * HUSK_DPKG_CONFIGURE，进度页才有「正在完成配置 xxx」；同时收敛轮数
     * 提到 6 轮、无进展即停，避免在原地空转。
     */
    @Test
    fun reportsConvergenceProgressAndBoundsRounds() {
        val script = OfflineInstallScript.build("gnome-packages.txt")
        assertTrue(script.contains("printf 'HUSK_DPKG_CONFIGURE 收尾 %s\\n'"))
        assertTrue(script.contains("round\" -le 6"))
        assertTrue(script.contains("doro_now=\$(grep -c . \"\$pending\" || true)"))
        // 失败信息要能给出第一个失败（根因）和最后的残留状态
        assertTrue(script.contains("head -n 14 \"\$errors\""))
        assertTrue(script.contains("未配置 %s：%s"))
    }

    /**
     * 真机第二次失败：adwaita-icon-theme depends on ubuntu-mono，而 ubuntu-mono
     * 「not configured yet」——上一轮中断留下的半配置包单靠 --configure 救不回来。
     * 脚本必须能把它的 .deb 重新铺一遍再配置，并且每轮报「还剩几个包」。
     */
    @Test
    fun recoversHalfConfiguredPackagesFromTheirDeb() {
        val script = OfflineInstallScript.build("gnome-packages.txt")
        assertTrue(script.contains("recover()"))
        assertTrue(script.contains("HUSK_DPKG_RECOVER"))
        assertTrue(script.contains("--force-depends --unpack \"\$doro_deb\""))
        assertTrue(script.contains("HUSK_DPKG_PENDING"))
    }

    /** 半配置包 purge 重装这条最后兜底：只对卡住的那个包生效。 */
    @Test
    fun purgesAndReinstallsTheSingleStuckPackage() {
        val script = OfflineInstallScript.build("gnome-packages.txt")
        assertTrue(script.contains("HUSK_DPKG_PURGE"))
        assertTrue(script.contains("dpkg --purge --force-all \"\$package\""))
    }

    @Test
    fun convergesHalfConfiguredPackagesBeforeFailing() {
        val script = OfflineInstallScript.build("gnome-packages.txt")
        val firstConfigure = script.indexOf("--configure -a")
        val firstUnpack = script.indexOf("--unpack \"\$1\"")
        // 开工先配置，再开始解包
        assertTrue(firstConfigure in 0 until firstUnpack)
        assertTrue(script.contains("pending=/tmp/doro-dpkg-pending"))
        assertTrue(script.contains("round=\$((round + 1))"))
        assertTrue(script.contains("dpkg \$dpkg_opts --configure \"\$package\""))
        // 审计结论按行输出，界面才能读到真正的包名
        assertTrue(script.contains("HUSK_DPKG_AUDIT_LINE"))
        assertFalse(script.contains("printf 'HUSK_DPKG_AUDIT %s\\n'"))
    }
}
