package com.localagent.voice

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Tracks the room's background noise from the mic, frame by frame.
 *
 * Only frames the VAD considers non-speech teach the estimator. The floor is the 20th percentile
 * of the last ~3 s of those frames (robust to door slams and clinks), smoothed so it falls quickly
 * when the room goes quiet and rises slowly when noise builds. [stdDb] is how much the noise
 * fluctuates: steady for a fan, high for a café or traffic.
 */
class NoiseFloorEstimator(private val windowFrames: Int = 94) {   // 94 x 32 ms ≈ 3 s
    companion object {
        const val SILENCE_DB = -90f

        /** RMS level of a frame in dBFS (full scale = 0 dB). */
        fun levelDb(frame: FloatArray): Float {
            if (frame.isEmpty()) return SILENCE_DB
            var sum = 0.0
            for (s in frame) sum += (s * s).toDouble()
            val rms = sqrt(sum / frame.size)
            return if (rms < 1e-5) SILENCE_DB else (20.0 * log10(rms)).toFloat().coerceAtLeast(SILENCE_DB)
        }
    }

    private val ring = FloatArray(windowFrames)
    private var count = 0
    private var next = 0
    private val scratch = FloatArray(windowFrames)

    /** Smoothed noise floor in dBFS. Starts at a quiet-room guess until it has heard the room. */
    var noiseDb = -60f; private set
    /** Standard deviation of recent non-speech levels, in dB. */
    var stdDb = 0f; private set
    /** True once ~0.5 s of non-speech audio has been heard. */
    val calibrated get() = count >= 16

    fun reset() { count = 0; next = 0; noiseDb = -60f; stdDb = 0f }

    /** [speechLikely] frames (speech, or our own TTS) are ignored so they never raise the floor. */
    fun update(db: Float, speechLikely: Boolean) {
        if (speechLikely) return
        ring[next] = db
        next = (next + 1) % windowFrames
        if (count < windowFrames) count++

        System.arraycopy(ring, 0, scratch, 0, count)
        java.util.Arrays.sort(scratch, 0, count)
        val p20 = scratch[(count - 1) * 20 / 100]

        noiseDb = when {
            count <= 16 -> p20                                   // calibrating: follow directly
            p20 < noiseDb -> noiseDb + 0.30f * (p20 - noiseDb)   // quieter: adapt fast
            else -> noiseDb + 0.05f * (p20 - noiseDb)            // louder: adapt slowly
        }

        var mean = 0f
        for (i in 0 until count) mean += scratch[i]
        mean /= count
        var v = 0f
        for (i in 0 until count) { val d = scratch[i] - mean; v += d * d }
        stdDb = sqrt(v / count)
    }
}

/** Turns user sensitivity and measured noise into the VAD's working cut-offs. Pure functions, unit-tested. */
object AdaptiveThreshold {
    const val QUIET_DB = -60f      // a quiet room after the platform noise suppressor
    const val LOUD_DB = -30f       // busy café / street
    const val MIN = 0.30f
    const val MAX = 0.90f

    /** Sensitivity 0 (strict) .. 100 (very sensitive) -> Silero probability cut-off in a quiet room. */
    fun base(sensitivity: Int): Float = 0.75f - sensitivity.coerceIn(0, 100) / 100f * 0.40f

    /** Raise the cut-off as the room gets louder and noisier, so background chatter doesn't start a turn. */
    fun vad(base: Float, noiseDb: Float, stdDb: Float): Float {
        val loudness = ((noiseDb - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0f, 1f)
        val fluctuation = (stdDb / 8f).coerceIn(0f, 1f)
        return (base + 0.15f * loudness + 0.08f * fluctuation).coerceIn(MIN, MAX)
    }

    /** How far above the noise floor a frame must be to count as speech: 9 dB (strict) .. 3 dB (sensitive). */
    fun marginDb(sensitivity: Int): Float = 9f - sensitivity.coerceIn(0, 100) / 100f * 6f

    /** Barge-in over our own voice needs clearly stronger evidence than starting a turn. */
    fun bargeIn(vadThreshold: Float): Float = maxOf(0.75f, vadThreshold + 0.20f).coerceAtMost(0.95f)
}
