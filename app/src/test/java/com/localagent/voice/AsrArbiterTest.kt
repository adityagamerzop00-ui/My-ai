package com.localagent.voice

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln

class AsrArbiterTest {
    private val a = AsrArbiter(minConfidence = 0.6f)

    @Test fun confidentEnglishSkipsWhisper() {
        assertEquals(AsrArbiter.Pass.STREAMING_ONLY, a.decide(AsrResult("open youtube", confidence = 0.9f), 900, false).pass)
    }

    @Test fun lowConfidenceHindiOrEmptyGoToWhisper() {
        assertEquals(AsrArbiter.Pass.WHISPER, a.decide(AsrResult("open you tube", confidence = 0.3f), 900, false).pass)
        assertEquals(AsrArbiter.Pass.WHISPER, a.decide(AsrResult("open youtube", confidence = 0.95f), 900, true).pass)
        assertEquals(AsrArbiter.Pass.WHISPER, a.decide(AsrResult("", confidence = 0f), 900, false).pass)
        assertEquals(AsrArbiter.Pass.STREAMING_ONLY, a.decide(AsrResult("", confidence = 0f), 100, false).pass)
    }

    @Test fun mergePrefersHindiThenConfidentFirstPass() {
        val first = AsrResult("you tube call oh", confidence = 0.4f)
        val hi = a.merge(first, HeardLanguage(SpeechLanguage.HINDI, "यूट्यूब खोलो"))
        assertEquals(SpeechLanguage.HINDI, hi.language); assertEquals("यूट्यूब खोलो", hi.text)
        assertEquals("open youtube", a.merge(first, HeardLanguage(SpeechLanguage.ENGLISH, englishText = "open youtube")).text)
        val confident = AsrResult("call mom", confidence = 0.9f)
        assertEquals("zipformer", a.merge(confident, HeardLanguage(SpeechLanguage.ENGLISH, englishText = "call tom")).source)
        assertEquals("call mom", a.merge(confident, null).text)
    }

    @Test fun confidenceIsGeometricMeanOfTokenProbs() {
        assertEquals(0f, AsrArbiter.confidence(0, null), 0f)
        assertEquals(1f, AsrArbiter.confidence(3, floatArrayOf()), 0f)
        val c = AsrArbiter.confidence(2, floatArrayOf(ln(0.8).toFloat(), ln(0.2).toFloat()))
        assertEquals(0.4f, c, 1e-4f)
    }

    @Test fun hindiHints() {
        assertTrue(AsrArbiter.hindiLikely("यूट्यूब", false))
        assertTrue(AsrArbiter.hindiLikely("youtube kholo", false))
        assertFalse(AsrArbiter.hindiLikely("open youtube please", false))
        assertTrue(AsrArbiter.hindiLikely("", true))
    }
}
