package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterStatusTest {
    @Test fun describesEveryState() {
        RouterStatus.State.values().forEach { assertTrue(RouterStatus.describe(RouterStatus.Info(it)).isNotBlank()) }
        assertEquals("Loaded (812 ms)", RouterStatus.describe(RouterStatus.Info(RouterStatus.State.LOADED, "812 ms")))
        assertEquals("Not enough memory: 500 MB free, need 618 MB",
            RouterStatus.describe(RouterStatus.Info(RouterStatus.State.LOW_MEMORY, "500 MB free, need 618 MB")))
        assertEquals("Failed: boom", RouterStatus.describe(RouterStatus.Info(RouterStatus.State.FAILED, "boom")))
    }

    @Test fun fallbackReasons() {
        assertEquals("parser_not_downloaded", RouterStatus.fallbackReason(RouterStatus.Info(RouterStatus.State.NOT_DOWNLOADED)))
        assertEquals("parser_low_memory", RouterStatus.fallbackReason(RouterStatus.Info(RouterStatus.State.LOW_MEMORY)))
        assertEquals("parser_not_loaded", RouterStatus.fallbackReason(RouterStatus.Info(RouterStatus.State.NOT_RUNNING)))
    }

    @Test fun memoryMarginIsSmall() {
        // 491 MB model + 150 MB margin (was + 400 MB in 0.5.1).
        assertEquals(618L, RouterStatus.neededMb(491_400_032L))
    }
}
