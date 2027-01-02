package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test
import com.doro.terminal.shell.TestL10n

class EnvironmentSelfCheckTest {
    @Before
    fun setUpL10n() {
        TestL10n.install()
    }

    @After
    fun tearDownL10n() {
        TestL10n.uninstall()
    }


    @Test
    fun parsesGuestProtocolAndSkipsNoise() {
        val out = """
            some banner line
            CK|ok|lstat 软链|dash 认得出软链
            CK|fail|env -i|被打死
            CK|warn|音频|没在跑
            CK|skip|Wayland|桌面没在跑
            CK|bogus|x|y
            CK|ok|缺字段
        """.trimIndent()
        val items = EnvironmentSelfCheck.parseGuest(out)
        assertEquals(4, items.size)
        assertEquals(EnvironmentSelfCheck.State.OK, items[0].state)
        assertEquals("lstat 软链", items[0].name)
        assertEquals("dash 认得出软链", items[0].detail)
        assertEquals(EnvironmentSelfCheck.State.FAIL, items[1].state)
        assertEquals(EnvironmentSelfCheck.State.WARN, items[2].state)
        assertEquals(EnvironmentSelfCheck.State.SKIP, items[3].state)
    }

    @Test
    fun reportSummaryCountsEveryState() {
        val report = EnvironmentSelfCheck.Report(
            listOf(
                EnvironmentSelfCheck.Item("a", EnvironmentSelfCheck.State.OK, ""),
                EnvironmentSelfCheck.Item("b", EnvironmentSelfCheck.State.WARN, ""),
                EnvironmentSelfCheck.Item("c", EnvironmentSelfCheck.State.FAIL, ""),
                EnvironmentSelfCheck.Item("d", EnvironmentSelfCheck.State.SKIP, ""),
            ),
            "",
        )
        assertEquals(1, report.count(EnvironmentSelfCheck.State.OK))
        assertEquals(EnvironmentSelfCheck.State.FAIL, report.worst)
        assertEquals("正常 1 · 注意 1 · 失败 1 · 跳过 1", report.summary)
    }
}
