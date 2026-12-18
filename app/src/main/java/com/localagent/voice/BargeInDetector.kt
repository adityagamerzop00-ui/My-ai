package com.localagent.voice

/**
 * Barge-in while Friday speaks: the user talking over the reply must cut TTS in under 70 ms.
 * Frames are 32 ms, so the decision is made on [framesNeeded] = 2 consecutive frames (64 ms of audio) that are
 * both confident speech (Silero probability) and clearly louder than the echo of our own voice that survives AEC.
 * The echo level is learned while we speak and no user speech is detected.
 */
class BargeInDetector(
    private val probThreshold: Float = 0.80f,
    private val echoMarginDb: Float = 6f,
    private val framesNeeded: Int = 2
) {
    private var run = 0
    /** Smoothed level of residual echo (our TTS heard by the mic after AEC). */
    var echoDb = -90f; private set
    private var learned = 0

    fun reset() { run = 0 }

    /** Call when TTS starts, so a new reply re-learns the echo quickly. */
    fun startPlayback() { run = 0; learned = 0; echoDb = -90f }

    /** One mic frame during playback; true means: interrupt now. */
    fun accept(prob: Float, levelDb: Float): Boolean {
        val speech = prob >= probThreshold && levelDb >= echoDb + echoMarginDb
        if (speech) run++ else {
            run = 0
            // Learn echo from frames that don't look like the user; fast at first, then slow.
            val a = if (learned < 8) 0.5f else 0.05f
            echoDb = if (learned == 0) levelDb else echoDb + a * (levelDb - echoDb)
            learned++
        }
        return if (run >= framesNeeded) { run = 0; true } else false
    }

    /** Audio needed before a barge-in fires, in milliseconds. */
    fun detectionMs(frameMs: Int = AudioIn.FRAME * 1000 / AudioIn.SR) = framesNeeded * frameMs
}
