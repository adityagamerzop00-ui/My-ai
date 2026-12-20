package com.localagent.routing

import com.localagent.intent.LlmEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleUnloaderTest {
    private var now = 1_000_000L
    private val u = IdleUnloader(5 * 60_000L) { now }

    private class FakeEngine(val onComplete: () -> Unit = {}) : LlmEngine {
        override var isLoaded = true
        override suspend fun load() { isLoaded = true }
        override suspend fun complete(prompt: String, grammar: String, maxTokens: Int): String { onComplete(); return "{}" }
        override fun unload() { isLoaded = false }
    }

    @Test fun unloadsOnlyAfterFiveIdleMinutes() {
        u.touch()
        now += 4 * 60_000L
        assertFalse(u.shouldUnload(loaded = true, busy = false))
        now += 60_000L
        assertTrue(u.shouldUnload(loaded = true, busy = false))
    }

    @Test fun neverWhenBusyOrAlreadyUnloaded() {
        u.touch(); now += 10 * 60_000L
        assertFalse(u.shouldUnload(loaded = true, busy = true))
        assertFalse(u.shouldUnload(loaded = false, busy = false))
    }

    @Test fun everyCallResetsTheTimerAndBlocksUnloadWhileRunning() = runBlocking {
        var duringCall = true
        val e = u.track(FakeEngine { duringCall = u.shouldUnload(loaded = true, busy = false, now = now + 60 * 60_000L) })
        now += 10 * 60_000L
        e.complete("p", "", 8)
        assertFalse("an in-flight call is never unloaded", duringCall)
        assertFalse("just used", u.shouldUnload(loaded = true, busy = false))
        now += 5 * 60_000L
        assertTrue(u.shouldUnload(loaded = true, busy = false))
    }
}
