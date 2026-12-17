package com.localagent.voice

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class NoiseFloorEstimatorTest {
    /** A 512-sample sine frame at roughly the given dBFS RMS. */
    private fun frameAt(db: Float): FloatArray {
        val amp = (10.0.pow(db / 20.0) * Math.sqrt(2.0)).toFloat()
        return FloatArray(512) { (amp * sin(2 * PI * 440 * it / 16000)).toFloat() }
    }

    @Test fun levelOfSilenceIsFloor() = assertEquals(NoiseFloorEstimator.SILENCE_DB, NoiseFloorEstimator.levelDb(FloatArray(512)), 0.01f)

    @Test fun levelMatchesSineRms() = assertEquals(-30f, NoiseFloorEstimator.levelDb(frameAt(-30f)), 0.3f)

    @Test fun learnsQuietRoom() {
        val n = NoiseFloorEstimator()
        repeat(60) { n.update(-62f + (it % 3), speechLikely = false) }
        assertTrue(n.calibrated)
        assertEquals(-61.5f, n.noiseDb, 1.5f)
    }

    @Test fun speechNeverRaisesFloor() {
        val n = NoiseFloorEstimator()
        repeat(60) { n.update(-60f, false) }
        repeat(200) { n.update(-20f, speechLikely = true) }
        assertEquals(-60f, n.noiseDb, 0.5f)
    }

    @Test fun shortBurstsDontRaiseFloor() {
        val n = NoiseFloorEstimator()
        repeat(60) { n.update(-60f, false) }
        repeat(5) { n.update(-25f, false) }          // a clink the VAD didn't flag
        assertTrue(n.noiseDb < -58f)
    }

    @Test fun risesSlowlyFallsFast() {
        val n = NoiseFloorEstimator()
        repeat(100) { n.update(-60f, false) }
        repeat(10) { n.update(-35f, false) }
        assertTrue("should not jump to café level instantly", n.noiseDb < -50f)
        repeat(300) { n.update(-35f, false) }
        assertEquals(-35f, n.noiseDb, 1.5f)
        repeat(100) { n.update(-60f, false) }
        assertEquals(-60f, n.noiseDb, 2f)
    }

    @Test fun fluctuationMeasured() {
        val steady = NoiseFloorEstimator(); repeat(94) { steady.update(-45f, false) }
        val cafe = NoiseFloorEstimator(); repeat(94) { cafe.update(if (it % 2 == 0) -50f else -36f, false) }
        assertTrue(steady.stdDb < 0.5f)
        assertTrue(cafe.stdDb > 5f)
    }

    @Test fun resetForgets() {
        val n = NoiseFloorEstimator(); repeat(94) { n.update(-30f, false) }
        n.reset()
        assertFalse(n.calibrated); assertEquals(-60f, n.noiseDb, 0.01f)
    }
}

class AdaptiveThresholdTest {
    @Test fun sensitivityMapsToBase() {
        assertEquals(0.75f, AdaptiveThreshold.base(0), 1e-4f)
        assertEquals(0.55f, AdaptiveThreshold.base(50), 1e-4f)
        assertEquals(0.35f, AdaptiveThreshold.base(100), 1e-4f)
        assertEquals(0.35f, AdaptiveThreshold.base(500), 1e-4f)   // clamped
    }

    @Test fun quietRoomKeepsBase() = assertEquals(0.55f, AdaptiveThreshold.vad(0.55f, -70f, 0f), 1e-4f)

    @Test fun loudRoomRaisesBar() {
        val quiet = AdaptiveThreshold.vad(0.55f, -60f, 1f)
        val cafe = AdaptiveThreshold.vad(0.55f, -35f, 7f)
        assertTrue(cafe > quiet + 0.15f)
    }

    @Test fun alwaysInRange() {
        for (b in listOf(0f, 0.35f, 0.75f, 1f)) for (db in listOf(-90f, -45f, 0f)) for (sd in listOf(0f, 20f)) {
            val t = AdaptiveThreshold.vad(b, db, sd)
            assertTrue(t in AdaptiveThreshold.MIN..AdaptiveThreshold.MAX)
        }
    }

    @Test fun marginShrinksWithSensitivity() {
        assertEquals(9f, AdaptiveThreshold.marginDb(0), 1e-4f)
        assertEquals(3f, AdaptiveThreshold.marginDb(100), 1e-4f)
    }

    @Test fun bargeInStricterThanListening() {
        for (t in listOf(0.3f, 0.55f, 0.9f)) assertTrue(AdaptiveThreshold.bargeIn(t) >= maxOf(0.75f, t))
        assertTrue(AdaptiveThreshold.bargeIn(0.9f) <= 0.95f)
    }
}
