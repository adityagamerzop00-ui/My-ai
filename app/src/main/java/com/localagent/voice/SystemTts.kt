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
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        FridayLog.i("TTS", "system TTS ready=$ready")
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
        if (!ready) { FridayLog.e("TTS", "system TTS not ready, reply not spoken"); onDone(); return }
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
}
