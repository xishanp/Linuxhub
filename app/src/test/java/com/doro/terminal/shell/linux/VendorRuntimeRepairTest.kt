package com.doro.terminal.shell.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorRuntimeRepairTest {
    @Test
    fun repairsLibreOfficeRegistryWithoutDpkgMaintainerScripts() {
        val script = VendorRuntimeRepair.script()
        assertFalse(script.contains("product_logo_"))
        assertFalse(script.contains("google-chrome"))
        assertTrue(script.contains("/etc/libreoffice/registry"))
        assertTrue(script.contains("libreoffice/share/.registry"))
        assertTrue(script.contains("libreoffice.conf"))
        assertFalse(script.contains("dpkg -i"))
    }
}
