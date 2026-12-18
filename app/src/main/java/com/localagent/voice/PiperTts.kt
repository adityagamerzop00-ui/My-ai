package com.localagent.voice

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.localagent.log.FridayLog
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
class PiperTts(context: Context, assets: AssetManager, voices: Map<SpeechLanguage, PiperVoice>, espeakDataDir: String, speed: Float = 1.0f) {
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
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    /** Media stream + speech content: plays on the media volume through the speaker (or the user's headset). */
    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus: AudioFocusRequest? = if (Build.VERSION.SDK_INT >= 26)
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener { }.build() else null
    private val fallback = SystemTts(context, attrs)
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)          // bumping it cancels everything queued or playing
    @Volatile private var track: AudioTrack? = null
    @Volatile var speaking = false; private set

    fun speak(text: String, language: SpeechLanguage? = null, onFirstAudio: () -> Unit = {}, onDone: () -> Unit = {}) {
        val gen = generation.get()
        worker.execute {
            speaking = true
            var t: AudioTrack? = null
            var played = false
            try {
                // Devanagari text always gets the Hindi voice; a Hindi turn keeps it even for a reply like "OK".
                val lang = if (SpeechLanguage.of(text) == SpeechLanguage.HINDI) SpeechLanguage.HINDI else language ?: SpeechLanguage.ENGLISH
                val tts = engines.getValue(lang)
                prepareRoute()
                t = openTrack(tts.sampleRate())
                if (t.state != AudioTrack.STATE_INITIALIZED || t.playState != AudioTrack.PLAYSTATE_PLAYING)
                    FridayLog.w("TTS", "track state=${t.state} playState=${t.playState}")
                var frames = 0L
                // Streaming: each sentence is synthesised with a callback, and every chunk is written to the track as
                // soon as Piper produces it, so audio starts before the sentence (or the reply) is fully generated.
                val chunker = SentenceChunker()
                for (sentence in chunker.push(text) + chunker.flush()) {
                    if (gen != generation.get()) break
                    val g0 = System.currentTimeMillis()
                    var peak = 0f; var count = 0
                    val track = t
                    tts.generateWithCallback(sentence, 0, speed.coerceIn(0.5f, 2f)) { chunk ->
                        if (gen != generation.get()) return@generateWithCallback 0      // stop synthesis on barge-in
                        for (x in chunk) peak = maxOf(peak, kotlin.math.abs(x))
                        count += chunk.size
                        if (peak >= 1e-4f) {
                            val n = track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                            if (n < 0) FridayLog.e("TTS", "AudioTrack.write error $n") else {
                                if (!played) onFirstAudio()
                                frames += n; played = true
                            }
                        }
                        if (gen == generation.get()) 1 else 0
                    }
                    FridayLog.i("TTS", "piper $lang $count samples, peak=${"%.3f".format(peak)}, ${System.currentTimeMillis() - g0} ms")
                    if (count == 0 || peak < 1e-4f) FridayLog.w("TTS", "piper produced silence for \"$sentence\"")
                }
                if (gen == generation.get()) drain(t, frames, gen)
                FridayLog.i("TTS", "played $frames frames, head=${t.playbackHeadPosition}, muted=${audio.isStreamMute(AudioManager.STREAM_MUSIC)}")
            } catch (e: Throwable) {
                FridayLog.e("TTS", "piper playback failed", e)
            } finally {
                t?.let { runCatching { if (gen == generation.get()) it.stop() }; it.release() }
                track = null
                abandonFocus()
            }
            // Piper gave nothing audible: say it with the phone's own TTS so the reply is never silent.
            if (!played && gen == generation.get()) fallback.speak(text, language) { speaking = false; onDone() }
            else { speaking = false; if (gen == generation.get()) onDone() }
        }
    }

    /** Barge-in: cut audio now and drop any queued sentences. */
    fun interrupt() {
        generation.incrementAndGet()
        // Silence first (pause + flush drops the buffered audio at once), then the slower clean-up.
        runCatching { track?.run { pause(); flush() } }
        speaking = false
        fallback.stop()
    }

    private fun openTrack(sampleRate: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(attrs)
        .setAudioFormat(AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 2)
        .setTransferMode(AudioTrack.MODE_STREAM).build().also { t ->
            t.setVolume(1f)
            // No headset or Bluetooth output connected: pin the built-in speaker so nothing routes to the earpiece.
            speaker()?.let { t.preferredDevice = it }
            track = t; t.play()
            FridayLog.i("TTS", "route usage=MEDIA device=${t.routedDevice?.type ?: "default"} " +
                "vol=${audio.getStreamVolume(AudioManager.STREAM_MUSIC)}/${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)} mode=${audio.mode}")
        }

    /** Normal audio mode, focus held while speaking, and an audible media volume. */
    private fun prepareRoute() {
        // Google's recognizer mutes the media stream on many phones to hide its beeps, and doesn't always restore it.
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) runCatching {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            FridayLog.w("TTS", "media stream was muted (speech recognizer), unmuted")
        }
        // The recognizer or another app can leave the phone in call/communication mode, which sends audio to the earpiece.
        if (audio.mode != AudioManager.MODE_NORMAL) runCatching {
            FridayLog.w("TTS", "audio mode ${audio.mode}, switching to NORMAL"); audio.mode = AudioManager.MODE_NORMAL
        }
        val r = if (focus != null) audio.requestAudioFocus(focus)
            else @Suppress("DEPRECATION") audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        if (r != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) FridayLog.w("TTS", "audio focus not granted ($r)")
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) runCatching {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.4f).toInt().coerceAtLeast(1), 0)
            FridayLog.w("TTS", "media volume was 0, raised to 40%")
        }
    }

    private fun abandonFocus() {
        if (focus != null) audio.abandonAudioFocusRequest(focus) else @Suppress("DEPRECATION") audio.abandonAudioFocus(null)
    }

    private fun speaker(): AudioDeviceInfo? {
        val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val external = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET)
        if (outs.any { it.type in external }) return null
        return outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    /** Wait until the last written frame has actually played, so short replies aren't cut off on release. */
    private fun drain(t: AudioTrack, frames: Long, gen: Int) {
        val deadline = System.currentTimeMillis() + 3000
        while (gen == generation.get() && System.currentTimeMillis() < deadline &&
            (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < frames) Thread.sleep(20)
    }


    fun release() { interrupt(); fallback.release(); worker.shutdownNow(); engines.values.forEach { it.release() } }
}
