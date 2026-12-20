package com.localagent.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.localagent.log.FridayLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Voice front end on Android's default speech recognizer (usually Google), mixed Hindi + English.
 *
 * Listens in en-IN (main) with hi-IN as backup: on Android 14+ it also asks for automatic en-IN/hi-IN
 * detection and switching; if the recognizer says that is unsupported it drops to plain en-IN, and if
 * en-IN itself is unavailable it drops to hi-IN. Wake word is checked
 * on every alternative. The mic is paused while thinking or speaking, and listening restarts after
 * each result. Errors back off; the recognizer is recreated on ERROR_CLIENT or after 3 errors in a row.
 *
 * All SpeechRecognizer calls run on the main thread, as the API requires.
 */
class GoogleVoiceLoop(
    private val context: Context,
    private val reranker: ContextReranker,
    private val tts: PiperTts,
    private val contextProvider: ContextProvider,
    private val sink: IntentSink,
    private val settings: () -> VoiceSettings,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Barge-in on/off (Settings); read at the start of each reply. */
    private val bargeIn: () -> Boolean = { false }
) : VoiceEngine {
    private val _state = MutableStateFlow(VoiceEngine.State.IDLE); override val state: StateFlow<VoiceEngine.State> = _state
    private val _partial = MutableStateFlow(""); override val partial: StateFlow<String> = _partial
    private val _meter = MutableStateFlow(VoiceEngine.Meter(NoiseFloorEstimator.SILENCE_DB, -60f, 0.5f, true)); override val meter: StateFlow<VoiceEngine.Meter> = _meter

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var running = false
    private var listening = false
    private var thinkJob: Job? = null
    @Volatile private var followUpUntil = 0L
    private var errorsInRow = 0
    private var autoDetect = Build.VERSION.SDK_INT >= 34       // turned off if the recognizer rejects it
    private var lang = PRIMARY_LANG                              // en-IN main, hi-IN backup
    private var cachedCtx: ContextReranker.Context? = null
    private var barge: BargeInMonitor? = null
    private var speakSeq = 0
    @Volatile private var recognizerEndedAt = 0L

    // Timings for the log.
    private var tListen = 0L
    private var tSpeechStart = 0L
    private var tSpeechEnd = 0L

    override fun start() {
        running = true
        main.post {
            FridayLog.i("MIC", "engine start (Google STT, autoDetect=$autoDetect, available=${SpeechRecognizer.isRecognitionAvailable(context)})")
            createRecognizer()
            listen()
        }
    }

    override fun stop() {
        running = false
        thinkJob?.cancel(); tts.interrupt(); barge?.stop(); barge = null
        main.removeCallbacksAndMessages(null)
        main.post { destroyRecognizer(); _state.value = VoiceEngine.State.IDLE; _partial.value = ""; FridayLog.i("MIC", "engine stop") }
    }

    override fun recalibrate() { FridayLog.i("MIC", "recalibrate: not needed with Google STT (it handles noise itself)") }

    private fun createRecognizer() {
        destroyRecognizer()
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { it.setRecognitionListener(listener) }
        FridayLog.i("MIC", "recognizer created")
    }

    private fun destroyRecognizer() {
        recognizer?.let { r -> runCatching { r.cancel() }; runCatching { r.destroy() } }
        recognizer = null; listening = false
    }

    private fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, settings().silenceTimeoutMs.toLong())
        if (autoDetect && Build.VERSION.SDK_INT >= 34) {
            val langs = arrayListOf("en-IN", "hi-IN")
            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
            putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, langs)
            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
            putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, langs)
        }
    }

    /** Main thread. Starts one recognition session unless we're thinking, speaking or stopped. */
    private fun listen() {
        if (!running || listening) return
        if (_state.value == VoiceEngine.State.THINKING || _state.value == VoiceEngine.State.SPEAKING) return
        val r = recognizer ?: run { createRecognizer(); recognizer!! }
        // Refresh the re-ranking context (apps, contacts) off the main thread for the next result.
        scope.launch { runCatching { cachedCtx = contextProvider.current() } }
        tListen = clock(); tSpeechStart = 0L; tSpeechEnd = 0L
        listening = true
        _state.value = VoiceEngine.State.IDLE
        runCatching { r.startListening(intent()) }.onFailure {
            listening = false
            FridayLog.e("MIC", "startListening failed", it)
            onError(SpeechRecognizer.ERROR_CLIENT)
        }
        FridayLog.i("MIC", "listening ($lang${if (autoDetect && Build.VERSION.SDK_INT >= 34) " + auto en-IN/hi-IN" else ""})")
    }

    private fun listenSoon(delayMs: Long) { main.postDelayed({ listen() }, delayMs) }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { FridayLog.i("MIC", "ready in ${clock() - tListen} ms") }

        override fun onBeginningOfSpeech() {
            tSpeechStart = clock()
            _state.value = VoiceEngine.State.LISTENING
            FridayLog.i("MIC", "speech start (+${tSpeechStart - tListen} ms)")
        }

        override fun onRmsChanged(rmsdB: Float) {
            // The recognizer reports roughly -2..10; map it onto the orb's dB scale.
            _meter.value = VoiceEngine.Meter(-60f + rmsdB.coerceIn(-2f, 12f) * 4f, -60f, 0.5f, true)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            tSpeechEnd = clock()
            FridayLog.i("MIC", "speech end (spoke ${if (tSpeechStart > 0) tSpeechEnd - tSpeechStart else -1} ms)")
        }

        override fun onError(error: Int) { this@GoogleVoiceLoop.onError(error) }

        override fun onPartialResults(partialResults: Bundle?) {
            val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (p.isNotBlank()) _partial.value = p
        }

        override fun onResults(results: Bundle?) {
            listening = false
            recognizerEndedAt = clock()
            errorsInRow = 0
            val alts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
            val conf = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val since = if (tSpeechEnd > 0) clock() - tSpeechEnd else -1
            FridayLog.i("STT", "${alts.size} alt(s) in $since ms after speech end: " +
                alts.mapIndexed { i, a -> "[$i] \"$a\"" + (conf?.getOrNull(i)?.let { c -> " (%.2f)".format(c) } ?: "") }.joinToString(" "))
            _partial.value = ""
            handleResult(alts)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onError(error: Int) {
        listening = false
        _partial.value = ""
        if (!running) return
        val name = errorName(error)
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                // Normal while waiting for the wake word: nothing (understandable) was said.
                FridayLog.i("STT", "$name, listening again")
                if (_state.value == VoiceEngine.State.LISTENING) _state.value = VoiceEngine.State.IDLE
                listenSoon(150)
                return
            }
            ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE -> if (autoDetect) {
                autoDetect = false
                FridayLog.w("STT", "$name with language detection; falling back to plain $lang")
                listenSoon(200)
                return
            } else if (lang == PRIMARY_LANG) {
                lang = BACKUP_LANG
                FridayLog.w("STT", "$name for $PRIMARY_LANG; falling back to $BACKUP_LANG")
                listenSoon(200)
                return
            }
        }
        errorsInRow++
        val recreate = error == SpeechRecognizer.ERROR_CLIENT || errorsInRow >= 3
        val delay = (500L shl (errorsInRow - 1).coerceIn(0, 4)).coerceAtMost(5000L)
        FridayLog.w("STT", "error $name ($error), #$errorsInRow in a row; ${if (recreate) "recreating recognizer, " else ""}retry in $delay ms")
        if (_state.value == VoiceEngine.State.LISTENING) _state.value = VoiceEngine.State.IDLE
        if (recreate) { destroyRecognizer(); if (errorsInRow >= 3) errorsInRow = 0 }
        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) runCatching { recognizer?.cancel() }
        main.postDelayed({ if (running) { if (recognizer == null) createRecognizer(); listen() } }, delay)
    }

    private fun handleResult(alts: List<String>) {
        if (alts.isEmpty()) { _state.value = VoiceEngine.State.IDLE; listenSoon(100); return }
        val s = settings()
        val inFollowUp = clock() < followUpUntil
        var commands = alts
        if (s.wakeWordEnabled) {
            val matches = alts.map { WakeWord.matchAny(it, s.activeWakeWords) }
            val woke = matches.indexOfFirst { it != WakeWord.Match.None }
            if (woke < 0 && !inFollowUp) {
                FridayLog.i("WAKE", "no wake word (${s.activeWakeWords.joinToString("/")}) in any alternative, ignored")
                _state.value = VoiceEngine.State.IDLE; listenSoon(100); return
            }
            if (woke >= 0) {
                val withCommand = matches.filterIsInstance<WakeWord.Match.Command>().map { it.command }
                if (withCommand.isEmpty()) {
                    FridayLog.i("WAKE", "wake word only (alt $woke), answering")
                    val lang = SpeechLanguage.of(alts[woke])
                    openFollowUp()
                    say(Phrases.yes(lang), lang)
                    return
                }
                commands = withCommand.distinct()
                FridayLog.i("WAKE", "woke on alt $woke, command \"${commands[0]}\"")
            } else FridayLog.i("WAKE", "follow-up window, no wake word needed")
        }
        followUpUntil = 0L
        val lang = SpeechLanguage.of(commands[0])
        val ctx = cachedCtx ?: ContextReranker.Context(emptyMap())
        // Best alternative re-ranked against apps/contacts, then the other alternatives as they came.
        val cands = (reranker.rerank(AsrResult(commands[0]), ctx) +
            commands.drop(1).map { ContextReranker.Candidate(it, 0.5f, emptyList()) }).distinctBy { it.text }.take(5)
        FridayLog.i("ROUTE", "lang=$lang candidates=${cands.joinToString { "\"${it.text}\"" }}")
        _state.value = VoiceEngine.State.THINKING
        thinkJob = scope.launch {
            val t0 = clock()
            val reply = runCatching { sink.handle(cands, lang) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                FridayLog.e("ROUTE", "handler failed", it); Phrases.failed(lang)
            }
            FridayLog.i("ROUTE", "handled in ${clock() - t0} ms, reply=${reply?.let { "\"$it\"" } ?: "none"}")
            if (!isActive) return@launch
            main.post {
                if (reply.isNullOrBlank()) { _state.value = VoiceEngine.State.IDLE; listen() } else say(reply, lang)
            }
        }
    }

    private fun openFollowUp() {
        val sec = settings().followUpSec
        followUpUntil = if (sec > 0) clock() + sec * 1000L else 0L
    }

    /** Speak [text] from outside a turn (UI confirmation results, the Settings "Test voice" button). */
    fun announce(text: String, lang: SpeechLanguage = SpeechLanguage.of(text)) {
        main.post { if (running) say(text, lang) }
    }

    /**
     * 0.6.1: speaks a background answer (1.5B job, cloud) once Friday is free: it waits while the user is talking,
     * a command is being handled or another reply is playing (up to [ANNOUNCE_MAX_WAIT_MS]), and drops the line if
     * [stillValid] turns false meanwhile (the job was cancelled with "ruko"/"cancel").
     */
    fun announceWhenFree(text: String, lang: SpeechLanguage = SpeechLanguage.of(text), stillValid: () -> Boolean = { true }) {
        val t0 = clock()
        fun attempt() {
            if (!running) return
            if (!stillValid()) { FridayLog.i("TTS", "background answer dropped (cancelled)"); return }
            val st = _state.value
            val busy = st == VoiceEngine.State.LISTENING || st == VoiceEngine.State.THINKING || st == VoiceEngine.State.SPEAKING
            if (busy && clock() - t0 < ANNOUNCE_MAX_WAIT_MS) { main.postDelayed({ attempt() }, 250); return }
            FridayLog.i("TTS", "background answer ready after ${clock() - t0} ms wait")
            say(text, lang)
        }
        main.post { attempt() }
    }

    /**
     * Main thread. The mic stays off until the reply has been spoken.
     * If the recognizer was still running it is cancelled and playback waits [AFTER_CANCEL_MS], because on many
     * phones the recognizer still holds (and mutes) the audio path for a moment after cancel().
     */
    private fun say(text: String, lang: SpeechLanguage) {
        val wasListening = listening
        if (listening) { runCatching { recognizer?.cancel() }; listening = false }
        _state.value = VoiceEngine.State.SPEAKING
        val seq = ++speakSeq
        val wait = if (wasListening) AFTER_CANCEL_MS else (AFTER_CANCEL_MS - (clock() - recognizerEndedAt)).coerceIn(0L, AFTER_CANCEL_MS)
        if (wait > 0) {
            FridayLog.i("TTS", "recognizer ${if (wasListening) "cancelled" else "just stopped"}, waiting $wait ms before playback")
            main.postDelayed({ if (seq == speakSeq && running) speakNow(text, lang, seq) }, wait)
        } else speakNow(text, lang, seq)
    }

    private fun speakNow(text: String, lang: SpeechLanguage, seq: Int) {
        val t0 = clock()
        FridayLog.i("TTS", "speaking ($lang): \"$text\"")
        tts.speak(text, lang) {
            main.post {
                if (seq != speakSeq) return@post                 // superseded (barge-in or a newer reply)
                barge?.stop(); barge = null
                FridayLog.i("TTS", "done in ${clock() - t0} ms")
                if (_state.value == VoiceEngine.State.SPEAKING) { openFollowUp(); _state.value = VoiceEngine.State.IDLE }
                listen()
            }
        }
        if (bargeIn()) {
            barge?.stop()
            val m = BargeInMonitor { main.post { onBargeIn(seq) } }
            barge = m
            // Start after the first audio so the monitor's floor includes Friday's own voice.
            main.postDelayed({ if (seq == speakSeq && _state.value == VoiceEngine.State.SPEAKING) m.start() }, 250)
        }
    }

    /** Main thread: the user talked over the reply. Cut it and listen. */
    private fun onBargeIn(seq: Int) {
        if (seq != speakSeq || _state.value != VoiceEngine.State.SPEAKING) return
        speakSeq++
        barge?.stop(); barge = null
        tts.interrupt()
        FridayLog.i("TTS", "interrupted by barge-in, listening")
        _state.value = VoiceEngine.State.IDLE
        openFollowUp()                                          // talking over Friday is addressed to Friday
        listenSoon(BARGE_RESTART_MS)                            // let our AudioRecord release the mic first
    }

    private fun errorName(e: Int) = when (e) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS"
        10 -> "TOO_MANY_REQUESTS"
        11 -> "SERVER_DISCONNECTED"
        ERROR_LANGUAGE_NOT_SUPPORTED -> "LANGUAGE_NOT_SUPPORTED"
        ERROR_LANGUAGE_UNAVAILABLE -> "LANGUAGE_UNAVAILABLE"
        14 -> "CANNOT_CHECK_SUPPORT"
        15 -> "CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "UNKNOWN"
    }

    private companion object {
        // SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED / ERROR_LANGUAGE_UNAVAILABLE (API 31), as literals for older phones.
        const val PRIMARY_LANG = "en-IN"
        const val AFTER_CANCEL_MS = 200L
        const val BARGE_RESTART_MS = 250L
        const val ANNOUNCE_MAX_WAIT_MS = 30_000L
        const val BACKUP_LANG = "hi-IN"
        const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        const val ERROR_LANGUAGE_UNAVAILABLE = 13
    }
}
