package com.doro.terminal.shell.apps

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class GuestAppLauncherTest {

    private fun entry(exec: String) = GuestGuiApps.Entry(
        name = "示例应用",
        exec = exec,
        icon = null,
        source = "example-app.desktop",
    )

    @Test
    fun scriptUsesWaylandSessionOfTheGivenUser() {
        val script = GuestAppLauncher.script(entry("example-app %U"), "husk")
        assertTrue(script.contains("/tmp/runtime-husk/wayland-0"))
        assertTrue(script.contains("XDG_RUNTIME_DIR=/tmp/runtime-husk"))
        assertTrue(script.contains("WAYLAND_DISPLAY=wayland-0"))
        assertTrue(script.contains("GDK_BACKEND=wayland"))
        assertTrue(script.contains("gtk-launch 'example-app'"))
        // 会话不在时必须直接退出，不能瞎起一个没有显示的程序
        assertTrue(script.contains("NO_SESSION"))
    }

    @Test
    fun fieldCodesAreStrippedFromFallbackExec() {
        val script = GuestAppLauncher.script(entry("/opt/x/bin --flag %F %u"), "husk")
        assertTrue(script.contains("/opt/x/bin --flag"))
        assertFalse(script.contains("%F"))
        assertFalse(script.contains("%u"))
    }

    @Test
    fun singleQuoteInExecIsEscaped() {
        val script = GuestAppLauncher.script(entry("prog 'quoted arg'"), "husk")
        assertTrue(script.contains("'prog '\\''quoted arg'\\'''"))
    }
}
