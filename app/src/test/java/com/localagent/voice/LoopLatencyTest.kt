package com.localagent.voice

import org.junit.Assert.*
import org.junit.Test

class LoopLatencyTest {
    @Test fun summarisesStages() {
        var now = 1000L
        val l = LoopLatency(clock = { now })
        l.begin(); now += 120; l.mark(LoopLatency.Stage.ASR_FINAL); now += 300; l.mark(LoopLatency.Stage.INTENT_DONE)
        now += 180; l.mark(LoopLatency.Stage.TTS_FIRST_AUDIO)
        val s = l.summary()!!
        assertTrue(s, s.startsWith("end->asr 120ms, asr->intent 300ms, intent->tts 180ms, total 600ms"))
        assertNull(l.summary())
    }

    @Test fun marksIgnoredBeforeBegin() {
        val l = LoopLatency(clock = { 0L })
        l.mark(LoopLatency.Stage.ASR_FINAL)
        assertFalse(l.has(LoopLatency.Stage.ASR_FINAL))
    }

    @Test fun percentiles() {
        assertEquals(0L, LoopLatency.percentile(emptyList(), 95))
        assertEquals(51L, LoopLatency.percentile((1L..100L).toList(), 50))
        assertEquals(95L, LoopLatency.percentile((1L..100L).toList(), 95))
        assertTrue(LoopLatency(clock = { 0L }).bargeIn(66).contains("barge-in 66ms"))
    }

    @Test fun engineSettingSanitised() {
        assertEquals(VoiceSettings.ENGINE_GOOGLE, VoiceSettings(engine = "bogus").sanitized().engine)
        assertEquals(VoiceSettings.ENGINE_ON_DEVICE, VoiceSettings(engine = "ondevice").sanitized().engine)
    }
}
