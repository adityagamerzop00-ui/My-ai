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
    private var silentStreak = 0                  // consecutive sentences Piper rendered as silence (single worker thread)
    @Volatile private var piperBroken = false     // after repeated silence: go straight to the system TTS
    private var probed = false                    // one-shot engine probe done (worker thread)
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)          // bumping it cancels everything queued or playing
    @Volatile private var track: AudioTrack? = null
    @Volatile var speaking = false; private set

    /** Last output path, for the Settings "Test voice" button and the log. */
    @Volatile var lastRoute: String = "none"; private set

    fun speak(text: String, language: SpeechLanguage? = null, onDone: () -> Unit = {}) {
        val gen = generation.get()
        worker.execute {
            speaking = true
            if (piperBroken) {
                FridayLog.i("TTS", "piper skipped (repeated silence), using system TTS")
                fallback.speak(text, language) { speaking = false; onDone() }
                return@execute
            }
            if (!probed) {
                // 0.6.3: one-shot diagnostic — a healthy engine renders this immediately; an empty
                // result pins the phone-log silence (0 samples) to engine setup, not per-reply luck.
                probed = true
                val probeBroken = runCatching {
                    val probe = engines.getValue(SpeechLanguage.ENGLISH).generate("test", 0, 1f)
                    FridayLog.i("TTS", "piper probe en: ${probe.samples.size} samples @${probe.sampleRate()} Hz")
                    probe.samples.isEmpty()
                }.getOrElse { FridayLog.w("TTS", "piper probe failed: ${it.message}"); true }
                if (probeBroken) {
                    piperBroken = true
                    FridayLog.w("TTS", "piper probe silent; using system TTS for the rest of this session")
                    fallback.speak(text, language) { speaking = false; onDone() }
                    return@execute
                }
            }
            var t: AudioTrack? = null
            var played = false
            var reason: String? = null                     // why we fall back to the system TTS
            try {
                // Devanagari text always gets the Hindi voice; a Hindi turn keeps it even for a reply like "OK".
                // Hinglish (Roman Hindi) uses the English voice, which reads Latin script correctly.
                val rawLang = if (SpeechLanguage.of(text) == SpeechLanguage.HINDI) SpeechLanguage.HINDI else language ?: SpeechLanguage.ENGLISH
                val lang = if (rawLang == SpeechLanguage.HINGLISH) SpeechLanguage.ENGLISH else rawLang
                val tts = engines.getValue(lang)
                if (!prepareRoute()) reason = "audio focus not granted"
                else {
                    t = openTrack(tts.sampleRate())
                    if (t.state != AudioTrack.STATE_INITIALIZED || t.playState != AudioTrack.PLAYSTATE_PLAYING)
                        FridayLog.w("TTS", "track state=${t.state} playState=${t.playState}")
                    val watch = Watch(stallMs())
                    var frames = 0L
                    for (sentence in splitSentences(text)) {
                        if (gen != generation.get()) break
                        val g0 = System.currentTimeMillis()
                        val pcm = tts.generate(sentence, 0, speed.coerceIn(0.5f, 2f))
                        val peak = pcm.samples.fold(0f) { m, x -> maxOf(m, kotlin.math.abs(x)) }
                        FridayLog.i("TTS", "piper $lang ${pcm.samples.size} samples @${pcm.sampleRate} Hz, peak=${"%.3f".format(peak)}, ${System.currentTimeMillis() - g0} ms")
                        if (pcm.samples.isEmpty() || peak < 1e-4f) {
                            FridayLog.w("TTS", "piper produced silence for \"$sentence\"")
                            if (++silentStreak >= 2 && !piperBroken) {
                                piperBroken = true
                                FridayLog.w("TTS", "piper silent repeatedly; using system TTS for the rest of this session")
                            }
                            continue
                        }
                        if (gen != generation.get()) break
                        when (writeWatched(t, pcm.samples, gen, watch)) {
                            Write.OK -> { frames += pcm.samples.size; silentStreak = 0 }
                            Write.CANCELLED -> break
                            Write.ERROR -> { reason = "AudioTrack write error"; break }
                            Write.STALLED -> { reason = "AudioTrack head stuck at 0 for ${watch.limitMs} ms"; break }
                        }
                    }
                    if (reason == null && frames > 0 && gen == generation.get()) {
                        // Pad with silence so a short reply fills the buffer and the track starts on every phone.
                        writeWatched(t, FloatArray(t.bufferSizeInFrames.coerceAtLeast(1)), gen, watch)
                        if (!drain(t, frames, gen, watch)) reason = "AudioTrack head stuck at 0 for ${watch.limitMs} ms"
                    }
                    played = watch.advanced
                    FridayLog.i("TTS", "played $frames frames, head=${t.playbackHeadPosition}, advanced=${watch.advanced}, muted=${audio.isStreamMute(AudioManager.STREAM_MUSIC)}")
                    if (played) lastRoute = "piper → ${deviceName(t.routedDevice?.type)}"
                }
            } catch (e: Throwable) {
                FridayLog.e("TTS", "piper playback failed", e)
                reason = "piper error ${e.javaClass.simpleName}"
            } finally {
                t?.let { runCatching { if (gen == generation.get()) { it.pause(); it.flush(); it.stop() } }; it.release() }
                track = null
                abandonFocus()
            }
            // Piper gave nothing audible: say it with the phone's own TTS so the reply is never silent.
            if (!played && gen == generation.get()) {
                FridayLog.w("TTS", "falling back to system TTS: ${reason ?: "nothing audible from piper"}")
                lastRoute = "system TTS (${reason ?: "piper silent"})"
                fallback.speak(text, language) { speaking = false; onDone() }
            } else { speaking = false; if (gen == generation.get()) onDone() }
        }
    }

    private enum class Write { OK, CANCELLED, ERROR, STALLED }

    /** Detects a track that takes data but never plays it (head stays at 0). */
    private class Watch(val limitMs: Long) {
        var firstWriteAt = 0L
        var advanced = false
        fun stalled(t: AudioTrack): Boolean {
            if (advanced) return false
            if (t.playbackHeadPosition != 0) { advanced = true; return false }
            return firstWriteAt > 0 && System.currentTimeMillis() - firstWriteAt > limitMs
        }
    }

    /** 500 ms on the speaker/wired; Bluetooth links take longer to start, so they get 1.5 s. */
    private fun stallMs(): Long = if (speaker() == null && audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) 1500L else STALL_MS

    /** Non-blocking writes in a loop, so a track that never drains can't hang the worker forever. */
    private fun writeWatched(t: AudioTrack, samples: FloatArray, gen: Int, w: Watch): Write {
        var off = 0
        while (off < samples.size) {
            if (gen != generation.get()) return Write.CANCELLED
            val n = t.write(samples, off, samples.size - off, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) { FridayLog.e("TTS", "AudioTrack.write error $n"); return Write.ERROR }
            if (n > 0 && w.firstWriteAt == 0L) w.firstWriteAt = System.currentTimeMillis()
            off += n
            if (w.stalled(t)) return Write.STALLED
            if (n == 0) Thread.sleep(10)
        }
        return Write.OK
    }

    private fun deviceName(type: Int?) = when (type) {
        null -> "default"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth"
        else -> "type $type"
    }

    /** Barge-in: cut audio now and drop any queued sentences. */
    fun interrupt() {
        generation.incrementAndGet()
        fallback.stop()
        track?.run { pause(); flush() }
        speaking = false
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

    /** Normal audio mode, focus held while speaking, and an audible media volume. Returns whether focus was granted. */
    private fun prepareRoute(): Boolean {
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
        val focusName = when (r) { AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "GRANTED"; AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "FAILED"; 2 -> "DELAYED"; else -> "?" }
        FridayLog.i("TTS", "audio focus request -> $focusName ($r)")
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) runCatching {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.4f).toInt().coerceAtLeast(1), 0)
            FridayLog.w("TTS", "media volume was 0, raised to 40%")
        }
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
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

    /** Wait until the last written frame has actually played, so short replies aren't cut off. False = head never moved. */
    private fun drain(t: AudioTrack, frames: Long, gen: Int, w: Watch): Boolean {
        val deadline = System.currentTimeMillis() + 3000 + frames * 1000 / t.sampleRate.coerceAtLeast(1)
        while (gen == generation.get() && System.currentTimeMillis() < deadline &&
            (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < frames) {
            if (w.stalled(t)) return false
            Thread.sleep(20)
        }
        if (gen != generation.get()) return true          // interrupted (barge-in / new reply), not a stall
        return w.advanced || t.playbackHeadPosition != 0   // false = the head never left 0
    }

    private fun splitSentences(s: String) =
        s.split(Regex("(?<=[.!?;:\u0964\u0965])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    companion object { const val STALL_MS = 500L }

    fun release() { interrupt(); fallback.release(); worker.shutdownNow(); engines.values.forEach { it.release() } }
}
