package com.localagent.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Silero VAD v5 (silero_vad.onnx, ~2 MB) through sherpa-onnx, which already bundles ONNX Runtime,
 * so the app ships one runtime instead of two. [prob] gives the raw speech probability per 512-sample frame;
 * [accept] adds debounced speech start/end events on top.
 */
class SileroVad(assets: AssetManager, modelPath: String,
                var threshold: Float = 0.5f,
                private val minSpeechMs: Int = 160,
                private val minSilenceMs: Int = 480) {
    private val vad = Vad(assets, VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(model = modelPath, threshold = threshold, windowSize = AudioIn.FRAME),
        sampleRate = AudioIn.SR, numThreads = 1))
    private val frameMs = AudioIn.FRAME * 1000 / AudioIn.SR   // 32
    private var speechRun = 0; private var silenceRun = 0
    var inSpeech = false; private set
    var lastProb = 0f; private set

    sealed interface Event { object Start : Event; object End : Event }

    fun reset() { vad.reset(); speechRun = 0; silenceRun = 0; inSpeech = false }

    fun prob(frame: FloatArray): Float = vad.compute(frame).also { lastProb = it }

    /** Feed one 512-sample frame; returns an event when speech starts or ends. */
    fun accept(frame: FloatArray): Event? {
        val p = prob(frame)
        if (p >= threshold) { speechRun += frameMs; silenceRun = 0 }
        else if (p < threshold - 0.15f) { silenceRun += frameMs; speechRun = 0 }   // hysteresis
        if (!inSpeech && speechRun >= minSpeechMs) { inSpeech = true; return Event.Start }
        if (inSpeech && silenceRun >= minSilenceMs) { inSpeech = false; return Event.End }
        return null
    }

    fun close() { vad.release() }
}
