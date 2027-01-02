package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class NetworkEnvAssetsTest {
    @Test
    fun bootstrapEnvironmentCarriesWebEngineAndAppImageFixes() {
        val env = HuskRuntime(
            File("/tmp/linuxhub-test-rootfs"),
            File("/tmp/linuxhub-test-base"),
        ).bootstrapEnvironment()
        assertEquals("1", env["QTWEBENGINE_DISABLE_SANDBOX"])
        assertEquals("1", env["APPIMAGE_EXTRACT_AND_RUN"])
    }
}
