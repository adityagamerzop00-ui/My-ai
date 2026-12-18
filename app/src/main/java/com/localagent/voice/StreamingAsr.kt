package com.localagent.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.*

/** On-device streaming ASR. Swap implementations without touching the voice loop. */
interface StreamingAsr {
    fun begin(hotwords: List<String> = emptyList())
    fun feed(frame: FloatArray): String          // returns the current partial transcript
    fun finish(): AsrResult
    fun release()
}

data class AsrResult(val text: String, val tokens: List<String> = emptyList(), val confidence: Float = 1f)

/**
 * sherpa-onnx streaming zipformer (e.g. sherpa-onnx-streaming-zipformer-en-20M, int8, ~45 MB, real-time on 4 GB phones).
 * Hotwords bias decoding toward active context (app names, contacts) and need modified_beam_search.
 * Built against the sherpa-onnx 2.0.4 AAR.
 */
class SherpaStreamingAsr(assets: AssetManager, modelDir: String) : StreamingAsr {
    private val recognizer = OnlineRecognizer(
        assets,
        OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = AudioIn.SR, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$modelDir/encoder.int8.onnx",
                    decoder = "$modelDir/decoder.onnx",
                    joiner = "$modelDir/joiner.int8.onnx"),
                tokens = "$modelDir/tokens.txt",
                numThreads = 2, provider = "cpu", modelType = "zipformer"),
            enableEndpoint = false,               // Silero decides utterance end
            decodingMethod = "modified_beam_search",
            maxActivePaths = 4,
            hotwordsScore = 1.8f)
    )
    private var stream: OnlineStream? = null

    override fun begin(hotwords: List<String>) {
        stream?.release()
        // sherpa expects hotwords as newline-separated text; ASR tokens are upper-case for the en zipformer models.
        // Hotword biasing needs the model's bpe.vocab, which the 20M mobile model doesn't ship;
        // contact and app names are matched by ContextReranker after decoding instead.
        stream = recognizer.createStream()
    }

    override fun feed(frame: FloatArray): String {
        val s = stream ?: return ""
        s.acceptWaveform(frame, AudioIn.SR)
        while (recognizer.isReady(s)) recognizer.decode(s)
        return recognizer.getResult(s).text
    }

    override fun finish(): AsrResult {
        val s = stream ?: return AsrResult("")
        s.acceptWaveform(FloatArray(AudioIn.SR * 3 / 10), AudioIn.SR)   // 300 ms tail padding flushes the last word
        s.inputFinished()
        while (recognizer.isReady(s)) recognizer.decode(s)
        val r = recognizer.getResult(s)
        s.release(); stream = null
        return AsrResult(r.text.trim().lowercase(), r.tokens.toList(), AsrArbiter.confidence(r.tokens.size, r.ysProbs))
    }

    override fun release() { stream?.release(); recognizer.release() }
}
