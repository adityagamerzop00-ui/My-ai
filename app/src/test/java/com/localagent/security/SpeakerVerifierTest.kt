package com.localagent.security

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class SpeakerVerifierTest {
    /** A crude synthetic "voice": glottal pulse train at f0 through two formant resonators, with syllable-like amplitude. */
    private fun voice(f0: Double, f1: Double, f2: Double, seed: Int, ms: Int = 2500, noise: Double = 0.003): FloatArray {
        val sr = 16000; val n = sr * ms / 1000; val rnd = Random(seed)
        val out = FloatArray(n)
        val y1 = DoubleArray(3); val y2 = DoubleArray(3)
        fun coeffs(f: Double, bw: Double): Pair<Double, Double> { val r = exp(-PI * bw / sr); return 2 * r * cos(2 * PI * f / sr) to -r * r }
        val (a1, b1) = coeffs(f1, 90.0); val (a2, b2) = coeffs(f2, 120.0)
        var phase = 0.0
        for (i in 0 until n) {
            val jitter = f0 * (1 + 0.03 * sin(2 * PI * i / sr * 3) + 0.01 * rnd.nextDouble())
            phase += jitter / sr
            val pulse = if (phase >= 1) { phase -= 1; 1.0 } else 0.0
            val s1 = pulse + a1 * y1[1] + b1 * y1[2]; y1[2] = y1[1]; y1[1] = s1
            val s2 = s1 + a2 * y2[1] + b2 * y2[2]; y2[2] = y2[1]; y2[1] = s2
            val env = 0.5 + 0.5 * sin(2 * PI * i / sr * 4).coerceAtLeast(0.0)
            out[i] = (0.02 * s2 * env + noise * (rnd.nextDouble() - 0.5)).toFloat()
        }
        return out
    }

    @Test fun cosineBasics() {
        assertEquals(1f, SpeakerVerifier.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-6f)
        assertEquals(0f, SpeakerVerifier.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(0f, SpeakerVerifier.cosine(floatArrayOf(0f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
    }

    @Test fun thresholdIsClampedAndFromOwnSpread() {
        val a = floatArrayOf(1f, 0f, 0f); val b = floatArrayOf(0.9f, 0.1f, 0f); val c = floatArrayOf(0.95f, 0f, 0.05f)
        val vp = SpeakerVerifier.enroll(listOf(a, b, c).map(SpeakerVerifier::normalize))
        assertTrue(vp.threshold in SpeakerVerifier.MIN_THRESHOLD..SpeakerVerifier.MAX_THRESHOLD)
        val far = SpeakerVerifier.enroll(listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(1f, 1f)).map(SpeakerVerifier::normalize))
        assertEquals(SpeakerVerifier.MIN_THRESHOLD, far.threshold, 1e-6f)
    }

    @Test(expected = IllegalArgumentException::class) fun needsThreeTakes() { SpeakerVerifier.enroll(listOf(floatArrayOf(1f), floatArrayOf(1f))) }

    @Test fun acceptsSameVoiceRejectsOther() {
        val takes = (1..4).map { SpeakerVerifier.embed(voice(120.0, 700.0, 1200.0, it))!! }
        val vp = SpeakerVerifier.enroll(takes)
        val same = SpeakerVerifier.score(vp, voice(122.0, 700.0, 1200.0, 99))
        val other = SpeakerVerifier.score(vp, voice(230.0, 400.0, 2300.0, 98))
        assertTrue("same=${same.similarity} thr=${vp.threshold}", same.similarity > other.similarity)
        assertFalse("other=${other.similarity} thr=${vp.threshold}", other.accepted)
        assertTrue("took ${same.ms} ms", same.ms < 1000)
    }

    @Test fun silenceIsRejected() {
        val takes = (1..3).map { SpeakerVerifier.embed(voice(120.0, 700.0, 1200.0, it))!! }
        val vp = SpeakerVerifier.enroll(takes)
        assertFalse(SpeakerVerifier.score(vp, FloatArray(16000 * 2)).accepted)
        assertNull(SpeakerVerifier.embed(FloatArray(1000)))
    }

    @Test fun replayOfSameRecordingIsCaught() {
        val takes = (1..3).map { SpeakerVerifier.embed(voice(120.0, 700.0, 1200.0, it))!! }
        val vp = SpeakerVerifier.enroll(takes)
        val clip = voice(121.0, 700.0, 1200.0, 50)
        val first = SpeakerVerifier.embed(clip)!!
        val again = SpeakerVerifier.score(vp, clip, recent = listOf(first))
        assertTrue(again.replaySuspected); assertFalse(again.accepted)
    }

    @Test fun fftMatchesDft() {
        val n = 16; val re = DoubleArray(n) { sin(2 * PI * 3 * it / n) }; val im = DoubleArray(n)
        SpeakerVerifier.fft(re, im)
        assertEquals(n / 2.0, hypot(re[3], im[3]), 1e-9)
        assertEquals(0.0, hypot(re[5], im[5]), 1e-9)
    }
}
