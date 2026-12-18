package com.localagent.voice

import kotlin.math.exp

/**
 * Dual-pass ASR policy. The streaming zipformer always runs first (live partials, ~real time). Whisper-tiny
 * runs a second pass on the whole utterance only when it can help:
 *  - the first pass is not confident (mean token probability below [minConfidence]), or
 *  - the user is likely speaking Hindi (the English-only zipformer can't transcribe it), or
 *  - the first pass is empty although the VAD heard [minSpeechMs] of speech.
 */
class AsrArbiter(
    val minConfidence: Float = 0.62f,
    private val minSpeechMs: Int = 400
) {
    enum class Pass { STREAMING_ONLY, WHISPER }

    data class Decision(val pass: Pass, val reason: String)

    data class Final(val text: String, val language: SpeechLanguage, val source: String, val confidence: Float)

    fun decide(first: AsrResult, speechMs: Int, hindiLikely: Boolean): Decision = when {
        hindiLikely -> Decision(Pass.WHISPER, "hindi")
        first.text.isBlank() && speechMs >= minSpeechMs -> Decision(Pass.WHISPER, "empty first pass")
        first.text.isNotBlank() && first.confidence < minConfidence -> Decision(Pass.WHISPER, "low confidence %.2f".format(first.confidence))
        else -> Decision(Pass.STREAMING_ONLY, "confident %.2f".format(first.confidence))
    }

    /** Picks the transcript to act on. Whisper's Hindi wins; otherwise Whisper only replaces a low-confidence or empty first pass. */
    fun merge(first: AsrResult, second: HeardLanguage?): Final {
        if (second != null && second.language == SpeechLanguage.HINDI && second.hindiText.isNotBlank())
            return Final(second.hindiText, SpeechLanguage.HINDI, "whisper", 1f)
        val w = second?.englishText.orEmpty()
        if (w.isNotBlank() && (first.text.isBlank() || first.confidence < minConfidence))
            return Final(w, SpeechLanguage.ENGLISH, "whisper", first.confidence)
        return Final(first.text, SpeechLanguage.ENGLISH, "zipformer", first.confidence)
    }

    companion object {
        /**
         * Confidence of a streaming result from sherpa's per-token log-probabilities (ysProbs): the geometric mean
         * token probability. No tokens -> 0; no probabilities reported -> 1 (trust the first pass).
         */
        fun confidence(tokens: Int, logProbs: FloatArray?): Float {
            if (tokens == 0) return 0f
            if (logProbs == null || logProbs.isEmpty()) return 1f
            val mean = logProbs.fold(0.0) { a, x -> a + x } / logProbs.size
            return exp(mean).toFloat().coerceIn(0f, 1f)
        }

        /** Hindi hint from a partial transcript: Devanagari, or Hinglish verbs the English model spells out. */
        private val HINGLISH = setOf("karo", "kholo", "chalao", "bajao", "lagao", "batao", "kya", "hai", "mujhe", "bhejo", "band", "kar", "do", "nahi")
        fun hindiLikely(partial: String, preferHindi: Boolean): Boolean {
            if (preferHindi) return true
            if (partial.any { it in '\u0900'..'\u097F' }) return true
            val words = partial.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
            return words.size >= 2 && words.count { it in HINGLISH } * 2 >= words.size
        }
    }
}
