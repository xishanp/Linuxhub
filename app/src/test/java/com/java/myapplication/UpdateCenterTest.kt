package com.java.myapplication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCenterTest {
    @Test
    fun newerVersionPrompts() {
        assertTrue(UpdateCenter.shouldPrompt(remoteCode = 210, currentCode = 209, mutedCode = -1))
    }

    @Test
    fun sameVersionDoesNotPrompt() {
        assertFalse(UpdateCenter.shouldPrompt(remoteCode = 209, currentCode = 209, mutedCode = -1))
    }

    @Test
    fun mutedVersionDoesNotPrompt() {
        assertFalse(UpdateCenter.shouldPrompt(remoteCode = 210, currentCode = 209, mutedCode = 210))
    }

    @Test
    fun laterVersionStillPromptsAfterMute() {
        assertTrue(UpdateCenter.shouldPrompt(remoteCode = 211, currentCode = 209, mutedCode = 210))
    }

    @Test
    fun parseManifestResolvesApkAssetUrl() {
        val manifest = """{"versionCode":210,"versionName":"Myth-Test","apk":"LinuxHub-Myth-Test.apk","notes":"修了几个问题"}"""
        val info = UpdateCenter.parseManifest(
            manifest,
            mapOf("LinuxHub-Myth-Test.apk" to "https://example.com/dl/LinuxHub-Myth-Test.apk"),
            "https://example.com/release",
        )
        assertNotNull(info)
        assertEquals(210, info!!.versionCode)
        assertEquals("Myth-Test", info.versionName)
        assertEquals("https://example.com/dl/LinuxHub-Myth-Test.apk", info.downloadUrl)
        assertEquals("修了几个问题", info.notes)
    }

    @Test
    fun parseManifestFallsBackToReleasePage() {
        val manifest = """{"versionCode":210,"versionName":"Myth-Test"}"""
        val info = UpdateCenter.parseManifest(manifest, emptyMap(), "https://example.com/release")
        assertEquals("https://example.com/release", info?.downloadUrl)
    }

    @Test
    fun parseManifestRejectsMissingVersionCode() {
        assertNull(UpdateCenter.parseManifest("""{"versionName":"x"}""", emptyMap(), "https://example.com"))
    }

    @Test
    fun missingUpdateManifestIsUpToDateNotNetworkFailure() {
        val result = UpdateCenter.resolveCheck(
            fetch = UpdateFetchResult.NoManifest,
            currentCode = 209,
            mutedCode = -1,
            respectMute = true,
        )
        assertEquals(UpdateCheckResult.UpToDate, result)
    }

    @Test
    fun realNetworkFailureStillReportsFailed() {
        val result = UpdateCenter.resolveCheck(
            fetch = UpdateFetchResult.Failed,
            currentCode = 209,
            mutedCode = -1,
            respectMute = true,
        )
        assertEquals(UpdateCheckResult.Failed, result)
    }

    @Test
    fun newerManifestPromptsAndSameVersionDoesNot() {
        val info = UpdateInfo(
            versionCode = 210,
            versionName = "Myth-Test",
            downloadUrl = "https://example.com/release",
            notes = "test",
        )
        assertEquals(
            UpdateCheckResult.Available(info),
            UpdateCenter.resolveCheck(UpdateFetchResult.Found(info), 209, -1, true),
        )
        assertEquals(
            UpdateCheckResult.UpToDate,
            UpdateCenter.resolveCheck(UpdateFetchResult.Found(info), 210, -1, true),
        )
    }

    @Test
    fun autoCheckDueRespectsIntervalForSameVersion() {
        val now = 10_000_000_000L
        // 同一版本、刚查过 1 分钟 → 不重复查
        assertFalse(
            UpdateCenter.autoCheckDue(
                lastCheckMs = now - 60_000L,
                lastCheckCode = 212,
                currentCode = 212,
                nowMs = now,
            ),
        )
        // 同一版本、超过 24 小时 → 再查
        assertTrue(
            UpdateCenter.autoCheckDue(
                lastCheckMs = now - UpdateCenter.CHECK_INTERVAL_MS - 1L,
                lastCheckCode = 212,
                currentCode = 212,
                nowMs = now,
            ),
        )
    }

    @Test
    fun autoCheckDueAfterInstallingAnotherVersionCode() {
        val now = 10_000_000_000L
        // 刚在 212 上查过，装回旧版 210：节流不能把新装的版本吞掉
        assertTrue(
            UpdateCenter.autoCheckDue(
                lastCheckMs = now - 60_000L,
                lastCheckCode = 212,
                currentCode = 210,
                nowMs = now,
            ),
        )
        // 从没查过
        assertTrue(
            UpdateCenter.autoCheckDue(
                lastCheckMs = 0L,
                lastCheckCode = -1,
                currentCode = 212,
                nowMs = now,
            ),
        )
    }

    @Test
    fun failedCheckDoesNotConsumeAutoCheckThrottle() {
        assertFalse(UpdateFetchResult.Failed.completesSuccessfully)
        assertTrue(UpdateFetchResult.NoManifest.completesSuccessfully)
        assertTrue(
            UpdateFetchResult.Found(
                UpdateInfo(210, "Myth-Test", "https://example.com/release", "test"),
            ).completesSuccessfully,
        )
    }
}
