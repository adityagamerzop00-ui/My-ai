package com.localagent.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.localagent.log.FridayLog
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The phone's own TextToSpeech, used only when Piper produces no audible audio. */
class SystemTts(context: Context, attrs: AudioAttributes) {
    @Volatile private var ready = false
    private val pending = ConcurrentHashMap<String, () -> Unit>()
    private val ids = AtomicInteger(0)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** A reply that arrived before the engine finished initialising; spoken as soon as it is ready. */
    @Volatile private var waiting: Triple<String, SpeechLanguage?, () -> Unit>? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        FridayLog.i("TTS", "system TTS ready=$ready")
        val w = synchronized(this) { waiting.also { waiting = null } }
        if (w != null) { if (ready) speak(w.first, w.second, w.third) else w.third() }
    }

    init {
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { pending.remove(id)?.invoke() }
            @Deprecated("Deprecated in Java") override fun onError(id: String) { FridayLog.e("TTS", "system TTS error"); pending.remove(id)?.invoke() }
            override fun onError(id: String, code: Int) { FridayLog.e("TTS", "system TTS error $code"); pending.remove(id)?.invoke() }
            override fun onStop(id: String, interrupted: Boolean) { pending.remove(id)?.invoke() }
        })
    }

    fun speak(text: String, language: SpeechLanguage?, onDone: () -> Unit) {
        if (!ready) {
            // Wait briefly for the engine (it initialises asynchronously), then give up without blocking.
            synchronized(this) { waiting?.third?.invoke(); waiting = Triple(text, language, onDone) }
            FridayLog.w("TTS", "system TTS not ready yet, waiting up to $READY_WAIT_MS ms")
            main.postDelayed({
                val w = synchronized(this) { waiting?.takeIf { it.first == text }?.also { waiting = null } }
                if (w != null) { FridayLog.e("TTS", "system TTS still not ready, reply not spoken"); w.third() }
            }, READY_WAIT_MS)
            return
        }
        val hindi = language == SpeechLanguage.HINDI || SpeechLanguage.of(text) == SpeechLanguage.HINDI
        tts.language = if (hindi) Locale("hi", "IN") else Locale("en", "IN")
        val id = "f" + ids.incrementAndGet()
        pending[id] = onDone
        FridayLog.w("TTS", "falling back to system TTS (${tts.language})")
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            FridayLog.e("TTS", "system TTS speak failed"); pending.remove(id)?.invoke()
        }
    }

    fun stop() { runCatching { tts.stop() } }
    fun release() { runCatching { tts.shutdown() } }

    val isReady: Boolean get() = ready

    private companion object { const val READY_WAIT_MS = 2500L }
}
