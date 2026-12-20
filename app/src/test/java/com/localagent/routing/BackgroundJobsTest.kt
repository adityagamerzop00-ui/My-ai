package com.localagent.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class BackgroundJobsTest {
    private fun jobs(spoken: MutableList<String>) = BackgroundJobs(CoroutineScope(SupervisorJob() + Dispatchers.Default)).apply {
        announcer = { text, valid -> if (valid()) spoken += text }
    }

    @Test fun answerIsSpokenWhenReady() = runBlocking {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val j = jobs(spoken)
        val gate = CompletableDeferred<Unit>()
        val r = j.submit("why is the sky blue", "unknown") { gate.await(); "Because of Rayleigh scattering." }
        assertTrue(j.busy)
        gate.complete(Unit)
        withTimeout(2_000) { r.job!!.join() }
        assertEquals(listOf("Because of Rayleigh scattering."), spoken.toList())
        assertFalse(j.busy)
    }

    @Test fun cancelStopsTheJobAndNothingIsSpoken() = runBlocking {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val j = jobs(spoken)
        val r = j.submit("long question", "unknown") { delay(10_000); "late answer" }
        assertTrue(j.busy)
        assertTrue(j.cancel("voice \"ruko\""))
        assertFalse(j.busy)
        withTimeout(2_000) { r.job!!.join() }
        assertTrue(r.cancelled)
        assertTrue(spoken.isEmpty())
        assertFalse("nothing left to cancel", j.cancel("again"))
    }

    @Test fun aNewJobSupersedesTheOldOne() = runBlocking {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val j = jobs(spoken)
        val first = j.submit("first", "unknown") { delay(10_000); "first answer" }
        val second = j.submit("second", "unknown") { "second answer" }
        withTimeout(2_000) { second.job!!.join(); first.job!!.join() }
        assertTrue(first.cancelled)
        assertEquals(listOf("second answer"), spoken.toList())
    }

    @Test fun answerArrivingAfterCancelIsDropped() = runBlocking {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        var announce: (() -> Boolean)? = null
        val j = BackgroundJobs(CoroutineScope(SupervisorJob() + Dispatchers.Default)).apply {
            announcer = { _, valid -> announce = valid }          // the voice loop defers speaking while Friday is busy
        }
        val r = j.submit("q", "unknown") { "answer" }
        withTimeout(2_000) { r.job!!.join() }
        r.cancelled = true                                        // "ruko" said before the deferred line was spoken
        assertFalse(announce!!.invoke())
        assertTrue(spoken.isEmpty())
    }

    @Test fun cancelWords() {
        listOf("ruko", "Ruko!", "Friday ruko", "ruk jao", "cancel", "stop", "bas", "rehne do", "never mind", "रुको", "बस करो", "कैंसल", "stop it please")
            .forEach { assertTrue(it, CancelWords.isCancel(it)) }
        listOf("stop the music", "cancel my order", "ruko aur volume badhao", "bus kab aayegi", "open settings", "")
            .forEach { assertFalse(it, CancelWords.isCancel(it)) }
    }
}
