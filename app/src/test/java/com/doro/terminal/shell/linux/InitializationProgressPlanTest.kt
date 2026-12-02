package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 装机现在的进度模型：整包解包占大头（EXTRACT_SYSTEM 内部 12→78），
 * 后面几步都是秒级。这个测试守住两条不能再犯的事：
 * 1. 步骤百分比只能往前走；
 * 2. 解包那一段必须落在 EXTRACT 与 CREATE_CONTAINER 之间，否则进度条会倒退。
 */
class InitializationProgressPlanTest {
    @Test
    fun setupStepsOnlyMoveForward() {
        val steps = listOf(
            InitializationStep.EXTRACT_SYSTEM,
            InitializationStep.CREATE_CONTAINER,
            InitializationStep.CREATE_USER,
            InitializationStep.CONFIGURE_SUDO,
            InitializationStep.INITIALIZE_ENVIRONMENT,
            InitializationStep.SAVE_CONFIGURATION,
        )
        val percents = steps.map { it.progress }
        assertEquals(percents.sorted(), percents)
        assertEquals("同一百分比不能出现两次", percents.distinct(), percents)
        assertTrue(percents.last() < 100)
    }

    @Test
    fun imageUnpackBandFitsInsideExtractStep() {
        // LinuxContainerManager 里解包的映射是 percent = 12 + raw * 66 / 100
        val lowest = 12
        val highest = 12 + 66
        assertTrue(lowest >= InitializationStep.EXTRACT_SYSTEM.progress)
        assertTrue(highest < InitializationStep.CREATE_CONTAINER.progress)
    }
}
