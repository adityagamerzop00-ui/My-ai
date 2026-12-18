package com.localagent.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.*
import com.localagent.log.FridayLog

/**
 * Always-on wake word through the sherpa-onnx keyword spotter (zipformer gigaspeech 3.3M, int8, about 5 MB, a few
 * percent of one core). Presets (Friday, Jarvis, Tommy) and any custom word are tokenised on the device with the
 * model's own bpe.model ([SentencePieceBpe], Viterbi), so a new word works without retraining or a keywords file.
 */
class KwsWakeSpotter(private val assets: AssetManager, private val modelDir: String = DIR) {
    private val spotter = KeywordSpotter(assets, KeywordSpotterConfig(
        featConfig = FeatureConfig(sampleRate = AudioIn.SR, featureDim = 80),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = "$modelDir/encoder.int8.onnx",
                decoder = "$modelDir/decoder.onnx",
                joiner = "$modelDir/joiner.int8.onnx"),
            tokens = "$modelDir/tokens.txt",
            numThreads = 1, provider = "cpu", modelType = "zipformer2"),
        maxActivePaths = 4,
        keywordsFile = "$modelDir/keywords.txt",
        keywordsScore = 1.5f,
        keywordsThreshold = 0.25f,
        numTrailingBlanks = 1))
    private val bpe: SentencePieceBpe = assets.open("$modelDir/bpe.model").use { SentencePieceBpe.fromModel(it) }
    private var stream: OnlineStream? = null
    var word: String = ""; private set

    /** Listens for [wakeWord] from now on. Returns false when the word can't be tokenised (unknown characters). */
    fun setWord(wakeWord: String, sensitivity: Int = 50): Boolean {
        val tokens = bpe.encode(wakeWord)
        if (tokens.isEmpty() || !bpe.knows(tokens)) { FridayLog.w("WAKE", "kws can't spell \"$wakeWord\": ${tokens.joinToString(" ")}"); return false }
        // Higher sensitivity -> lower trigger threshold and more boost.
        val threshold = (0.35f - sensitivity.coerceIn(0, 100) * 0.0025f).coerceIn(0.08f, 0.35f)
        val boost = 1.0f + sensitivity.coerceIn(0, 100) / 50f
        val line = bpe.keywordLine(wakeWord, boost, threshold)
        stream?.release()
        stream = spotter.createStream(line)
        word = wakeWord
        FridayLog.i("WAKE", "kws keyword: $line")
        return true
    }

    /** Feeds one frame; returns the keyword when it was just spotted. */
    fun accept(frame: FloatArray): String? {
        val s = stream ?: return null
        s.acceptWaveform(frame, AudioIn.SR)
        while (spotter.isReady(s)) {
            spotter.decode(s)
            val kw = spotter.getResult(s).keyword
            if (kw.isNotBlank()) { spotter.reset(s); return kw }
        }
        return null
    }

    fun release() { stream?.release(); stream = null; spotter.release() }

    companion object {
        const val DIR = "kws"
        fun present(assets: AssetManager): Boolean {
            val have = assets.list(DIR)?.toSet().orEmpty()
            return listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt", "bpe.model", "keywords.txt").all { it in have }
        }
    }
}
