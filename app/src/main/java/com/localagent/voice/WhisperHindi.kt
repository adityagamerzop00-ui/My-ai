package com.localagent.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.*

/** Language of a finished utterance, and its Hindi transcript (Devanagari) when it was Hindi. */
data class HeardLanguage(val language: SpeechLanguage, val hindiText: String = "", val englishText: String = "")

/**
 * Hears whether the user spoke Hindi or English, using multilingual Whisper Tiny (int8, ~104 MB) via sherpa-onnx.
 * Detection is limited to "en,hi" (per-stream language_candidates), so Hindi is never mistaken for Urdu,
 * and a Hindi utterance comes back transcribed in Devanagari in the same pass.
 * The streaming English model still drives live partials; this runs once per utterance, off the audio thread.
 */
class WhisperHindi(assets: AssetManager, modelDir: String) {
    private val recognizer = OfflineRecognizer(assets, OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = AudioIn.SR, featureDim = 80),
        modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = "$modelDir/tiny-encoder.int8.onnx",
                decoder = "$modelDir/tiny-decoder.int8.onnx",
                language = "",                 // auto-detect, restricted per stream below
                task = "transcribe"),
            tokens = "$modelDir/tiny-tokens.txt",
            numThreads = 2, provider = "cpu", modelType = "whisper")))

    @Synchronized
    fun hear(samples: FloatArray): HeardLanguage {
        if (samples.size < AudioIn.SR / 4) return HeardLanguage(SpeechLanguage.ENGLISH)   // under 250 ms: too short to judge
        val s = recognizer.createStream()
        try {
            s.setOption("language_candidates", "en,hi")
            s.acceptWaveform(samples, AudioIn.SR)
            recognizer.decode(s)
            val r = recognizer.getResult(s)
            val text = r.text.trim()
            val hindi = r.lang.trim('<', '|', '>', ' ') == "hi" && SpeechLanguage.of(text) == SpeechLanguage.HINDI
            return if (hindi) HeardLanguage(SpeechLanguage.HINDI, text) else HeardLanguage(SpeechLanguage.ENGLISH, englishText = text.lowercase())
        } finally { s.release() }
    }

    fun release() = recognizer.release()
}
