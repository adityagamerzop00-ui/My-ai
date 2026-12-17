package com.localagent.voice

/**
 * Silero VAD plus dynamic thresholding. Each 32 ms frame is judged against a cut-off that follows the
 * room's measured noise ([NoiseFloorEstimator]) and the user's sensitivity setting, and must also be
 * louder than the noise floor by a margin, so steady fans and distant chatter don't start a turn.
 * Debounced start/end events use the user's end-of-speech wait; a turn is force-ended after [maxUtteranceMs].
 */
class SpeechDetector(
    private val vad: SileroVad,
    private val settings: () -> VoiceSettings,
    private val minSpeechMs: Int = 160,
    private val maxUtteranceMs: Int = 15_000
) {
    sealed interface Event { object Start : Event; object End : Event }

    private data class Frame(val prob: Float, val speech: Boolean, val quiet: Boolean)

    val noise = NoiseFloorEstimator()
    @Volatile var threshold = 0.5f; private set
    @Volatile var levelDb = NoiseFloorEstimator.SILENCE_DB; private set
    private val frameMs = AudioIn.FRAME * 1000 / AudioIn.SR   // 32
    private var speechRun = 0; private var silenceRun = 0; private var utteranceMs = 0
    private var bargeRun = 0
    var inSpeech = false; private set

    fun reset() { vad.reset(); speechRun = 0; silenceRun = 0; utteranceMs = 0; bargeRun = 0; inSpeech = false }
    fun recalibrate() = noise.reset()

    private fun judge(f: FloatArray, learn: Boolean, extraMarginDb: Float = 0f, cutoff: ((Float) -> Float)? = null): Frame {
        val s = settings()
        val p = vad.prob(f)
        val db = NoiseFloorEstimator.levelDb(f).also { levelDb = it }
        val base = AdaptiveThreshold.base(s.sensitivity)
        val thr = if (s.adaptiveNoise) AdaptiveThreshold.vad(base, noise.noiseDb, noise.stdDb) else base
        threshold = thr
        val loudEnough = !s.adaptiveNoise || db >= noise.noiseDb + AdaptiveThreshold.marginDb(s.sensitivity) + extraMarginDb
        val cut = cutoff?.invoke(thr) ?: thr
        if (learn) noise.update(db, speechLikely = inSpeech || p >= 0.30f)
        return Frame(p, speech = p >= cut && loudEnough, quiet = p < cut - 0.15f || !loudEnough)
    }

    /** Normal listening: returns Start/End when a turn begins or ends. */
    fun accept(f: FloatArray): Event? {
        val fr = judge(f, learn = true)
        if (fr.speech) { speechRun += frameMs; silenceRun = 0 } else if (fr.quiet) { silenceRun += frameMs; speechRun = 0 }
        if (inSpeech) utteranceMs += frameMs
        if (!inSpeech && speechRun >= minSpeechMs) { inSpeech = true; utteranceMs = speechRun; return Event.Start }
        if (inSpeech && (silenceRun >= settings().silenceTimeoutMs || utteranceMs >= maxUtteranceMs)) {
            inSpeech = false; utteranceMs = 0; speechRun = 0; silenceRun = 0; return Event.End
        }
        return null
    }

    /** While we speak or think: true after ~190 ms of confident, loud speech over our own voice. Doesn't teach the noise floor. */
    fun bargeIn(f: FloatArray): Boolean {
        val fr = judge(f, learn = false, extraMarginDb = 3f, cutoff = AdaptiveThreshold::bargeIn)
        bargeRun = if (fr.speech) bargeRun + 1 else 0
        return if (bargeRun >= 6) { bargeRun = 0; true } else false
    }
}
