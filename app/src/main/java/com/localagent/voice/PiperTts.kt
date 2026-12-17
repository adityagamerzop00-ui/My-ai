package com.localagent.voice

import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** One fixed Piper voice: the .onnx and its tokens.txt live in [modelDir] under assets. */
data class PiperVoice(val modelDir: String, val onnxName: String)

/**
 * Piper (VITS) voices via sherpa-onnx OfflineTts: one native voice per language, never switched by the user.
 * English: vits-piper-en_US-amy-low (~16 kHz). Hindi: vits-piper-hi_IN-priyamvada-medium (~22 kHz).
 * Each reply is spoken by the voice of its language ([SpeechLanguage.of]), sentence by sentence so the
 * first audio starts fast, and stops instantly on barge-in.
 */
/** [espeakDataDir] must be a real filesystem path (copy espeak-ng-data out of assets first); models and tokens load from assets. */
class PiperTts(assets: AssetManager, voices: Map<SpeechLanguage, PiperVoice>, espeakDataDir: String, speed: Float = 1.0f) {
    /** Speaking rate, applied from the next sentence on (changed live from Settings). */
    @Volatile var speed: Float = speed
    private val engines: Map<SpeechLanguage, OfflineTts> = voices.mapValues { (_, v) ->
        OfflineTts(assets, OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = "${v.modelDir}/${v.onnxName}",
                    tokens = "${v.modelDir}/tokens.txt",
                    dataDir = espeakDataDir),
                numThreads = 2, provider = "cpu")))
    }
    init { require(SpeechLanguage.ENGLISH in engines && SpeechLanguage.HINDI in engines) { "Both English and Hindi voices are required" } }
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)          // bumping it cancels everything queued or playing
    @Volatile private var track: AudioTrack? = null
    @Volatile var speaking = false; private set

    fun speak(text: String, language: SpeechLanguage? = null, onDone: () -> Unit = {}) {
        val gen = generation.get()
        worker.execute {
            speaking = true
            // Devanagari text always gets the Hindi voice; a Hindi turn keeps it even for a reply like "OK".
            val lang = if (SpeechLanguage.of(text) == SpeechLanguage.HINDI) SpeechLanguage.HINDI else language ?: SpeechLanguage.ENGLISH
            val tts = engines.getValue(lang)
            val t = openTrack(tts.sampleRate())
            try {
                for (sentence in splitSentences(text)) {
                    if (gen != generation.get()) break
                    val audio = tts.generate(sentence, 0, speed)
                    if (gen != generation.get()) break
                    t.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING)
                }
            } finally {
                if (gen == generation.get()) { t.stop() }
                t.release(); track = null; speaking = false
                if (gen == generation.get()) onDone()
            }
        }
    }

    /** Barge-in: cut audio now and drop any queued sentences. */
    fun interrupt() {
        generation.incrementAndGet()
        track?.run { pause(); flush() }
        speaking = false
    }

    private fun openTrack(sampleRate: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 2)
        .setTransferMode(AudioTrack.MODE_STREAM).build().also { track = it; it.play() }

    private fun splitSentences(s: String) =
        s.split(Regex("(?<=[.!?;:\u0964\u0965])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    fun release() { interrupt(); worker.shutdownNow(); engines.values.forEach { it.release() } }
}
