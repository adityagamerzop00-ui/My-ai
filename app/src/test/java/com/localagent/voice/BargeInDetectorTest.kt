package com.localagent.voice

import org.junit.Assert.*
import org.junit.Test

class BargeInDetectorTest {
    @Test fun firesWithin70msOfLoudSpeech() {
        val b = BargeInDetector()
        b.startPlayback()
        repeat(10) { assertFalse(b.accept(prob = 0.3f, levelDb = -40f)) }   // echo of our own voice
        assertFalse(b.accept(0.95f, -25f))
        assertTrue(b.accept(0.95f, -25f))
        assertTrue(b.detectionMs() < LoopLatency.BARGE_IN_TARGET_MS)
        assertEquals(64, b.detectionMs())
    }

    @Test fun echoAloneNeverFires() {
        val b = BargeInDetector()
        b.startPlayback()
        repeat(10) { b.accept(0.2f, -30f) }
        // Silero thinks the echo is speech, but it's no louder than the echo level: ignore.
        repeat(20) { assertFalse(b.accept(0.9f, -29f)) }
    }

    @Test fun singleSpikeIsNotEnough() {
        val b = BargeInDetector()
        b.startPlayback()
        repeat(5) { b.accept(0.1f, -50f) }
        assertFalse(b.accept(0.99f, -20f))
        assertFalse(b.accept(0.1f, -50f))
        assertFalse(b.accept(0.99f, -20f))
    }
}
