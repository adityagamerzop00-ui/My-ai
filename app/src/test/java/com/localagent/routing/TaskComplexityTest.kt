package com.localagent.routing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskComplexityTest {
    @Test fun simpleDeviceRequestUsesSmallModel() {
        assertTrue(TaskComplexity.prefersSmall("open YouTube"))
        assertTrue(TaskComplexity.score("open YouTube") in 0.0..1.0)
    }

    @Test fun reasoningAndMultiStepRequestsUseLargeModel() {
        assertFalse(TaskComplexity.prefersSmall("Compare these options and explain why, then recommend one."))
        assertFalse(TaskComplexity.prefersSmall("Plan a trip, first find trains, then compare hotels, finally summarize costs."))
    }

    @Test fun scoreIsBoundedAndEmptyInputIsZero() {
        assertTrue(TaskComplexity.score("") == 0.0)
        assertTrue(TaskComplexity.score("why and then, ".repeat(100)) == 1.0)
    }
}
