package com.localagent.voice

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Module C plugs in here: takes the re-ranked candidates, returns what to say back (or null for silence). */
interface IntentSink {
    /**
     * [language] is the language the user spoke; the reply should be in it. [audio] is the utterance's 16 kHz PCM
     * when the engine captures it itself (on-device duplex mode), used for speaker verification; null in Google STT mode.
     */
    suspend fun handle(candidates: List<ContextReranker.Candidate>, language: SpeechLanguage = SpeechLanguage.ENGLISH,
                       audio: FloatArray? = null): String?
}

/** Supplies the live context for hotwords and re-ranking (apps, contacts, screen labels; from Module A/D). */
interface ContextProvider { suspend fun current(): ContextReranker.Context }

/**
 * Legacy fully on-device engine (not used since 0.4.0, see [GoogleVoiceLoop]).
 * Mic -> adaptive VAD ([SpeechDetector]) -> streaming ASR (+ Whisper Hindi check) -> wake word -> re-ranker
 * -> intent sink -> Piper TTS in the language the user spoke, with barge-in. All audio work runs on one dispatcher thread, so there is no locking around the ASR stream.
 */
class VoiceLoop(
    private val detector: SpeechDetector,
    private val asr: StreamingAsr,
    private val hindi: WhisperHindi,
    private val reranker: ContextReranker,
    private val tts: PiperTts,
    private val context: ContextProvider,
    private val sink: IntentSink,
    private val settings: () -> VoiceSettings,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) : VoiceEngine {
    private val _state = MutableStateFlow(VoiceEngine.State.IDLE); override val state: StateFlow<VoiceEngine.State> = _state
    private val _partial = MutableStateFlow(""); override val partial: StateFlow<String> = _partial
    private val _meter = MutableStateFlow(VoiceEngine.Meter(NoiseFloorEstimator.SILENCE_DB, -60f, 0.5f, false)); override val meter: StateFlow<VoiceEngine.Meter> = _meter

    private val frames = Channel<FloatArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val audioDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val mic = AudioIn { frames.trySend(it) }
    private val preRoll = ArrayDeque<FloatArray>()           // ~320 ms kept so the first syllable isn't clipped
    private var cachedCtx: ContextReranker.Context? = null
    private var thinkJob: Job? = null
    @Volatile private var followUpUntil = 0L                  // wake word not needed before this time
    @Volatile private var recalibrateRequested = false
    private var frameCount = 0
    private val utterance = ArrayList<FloatArray>()           // this turn's audio, for the Hindi check

    override fun start() {
        scope.launch(audioDispatcher) { for (f in frames) onFrame(f) }
        mic.start()
    }

    override fun stop() { mic.stop(); tts.interrupt(); thinkJob?.cancel(); frames.close(); _state.value = VoiceEngine.State.IDLE }

    /** Forget the learned noise floor and re-measure the room (from Settings). */
    override fun recalibrate() { recalibrateRequested = true }

    private suspend fun onFrame(f: FloatArray) {
        if (recalibrateRequested) { recalibrateRequested = false; detector.recalibrate() }
        when (_state.value) {
            VoiceEngine.State.SPEAKING, VoiceEngine.State.THINKING -> {
                // Barge-in: the user talks over the reply (or over the wait). Cut TTS and start a new turn.
                remember(f)
                if (detector.bargeIn(f)) {
                    tts.interrupt(); thinkJob?.cancel()
                    openFollowUp()                            // talking over us is addressed to us
                    detector.reset(); beginUtterance()
                }
            }
            VoiceEngine.State.IDLE -> {
                remember(f)
                if (detector.accept(f) == SpeechDetector.Event.Start) beginUtterance()
            }
            VoiceEngine.State.LISTENING -> {
                if (utterance.size < MAX_FRAMES) utterance.add(f)
                _partial.value = asr.feed(f)
                if (detector.accept(f) == SpeechDetector.Event.End) endUtterance()
            }
        }
        if (++frameCount % 3 == 0) _meter.value = VoiceEngine.Meter(detector.levelDb, detector.noise.noiseDb, detector.threshold, detector.noise.calibrated)
    }

    private fun remember(f: FloatArray) { preRoll.addLast(f); while (preRoll.size > 10) preRoll.removeFirst() }

    private suspend fun beginUtterance() {
        val ctx = context.current().also { cachedCtx = it }
        asr.begin(hotwords = ctx.entities.entries.sortedByDescending { it.value }.take(200).map { it.key })
        utterance.clear()
        preRoll.forEach { asr.feed(it); utterance.add(it) }; preRoll.clear()
        _state.value = VoiceEngine.State.LISTENING
    }

    private fun openFollowUp() {
        val sec = settings().followUpSec
        followUpUntil = if (sec > 0) clock() + sec * 1000L else 0L
    }

    private fun endUtterance() {
        val raw = asr.finish()
        _partial.value = ""
        val audio = concat(utterance); utterance.clear()
        val s = settings()
        val inFollowUp = clock() < followUpUntil
        // Whisper runs off the audio thread, so barge-in keeps working while it listens for Hindi.
        _state.value = VoiceEngine.State.THINKING
        val ctx = cachedCtx ?: ContextReranker.Context(emptyMap())
        thinkJob = scope.launch {
            val heard = withContext(Dispatchers.Default) { runCatching { hindi.hear(audio) }.getOrDefault(HeardLanguage(SpeechLanguage.ENGLISH)) }
            if (!isActive) return@launch
            val lang = heard.language
            val english = raw.text
            if (english.isBlank() && heard.hindiText.isBlank()) { _state.value = VoiceEngine.State.IDLE; return@launch }

            var command = if (lang == SpeechLanguage.HINDI) heard.hindiText else english
            var englishCommand = english
            if (s.wakeWordEnabled) {
                val mEn = WakeWord.match(english, s.wakeWord)
                val mHi = if (lang == SpeechLanguage.HINDI) WakeWord.match(heard.hindiText, s.wakeWord) else WakeWord.Match.None
                val woke = mEn != WakeWord.Match.None || mHi != WakeWord.Match.None
                if (!woke && !inFollowUp) { _state.value = VoiceEngine.State.IDLE; return@launch }
                if (woke) {
                    if (mEn !is WakeWord.Match.Command && mHi !is WakeWord.Match.Command) { say(Phrases.yes(lang), lang); return@launch }
                    if (mEn is WakeWord.Match.Command) englishCommand = mEn.command
                    command = when {
                        lang == SpeechLanguage.HINDI && mHi is WakeWord.Match.Command -> mHi.command
                        lang == SpeechLanguage.HINDI -> heard.hindiText
                        mEn is WakeWord.Match.Command -> mEn.command
                        else -> english
                    }
                }
            }
            followUpUntil = 0L

            // On a Hindi turn the Devanagari transcript goes first, then the English model's guesses
            // (they catch app and contact names, and Hinglish like "youtube kholo" for the rule fast path).
            val englishCands = if (englishCommand.isBlank()) emptyList() else reranker.rerank(raw.copy(text = englishCommand), ctx)
            val cands = if (lang == SpeechLanguage.HINDI)
                listOf(ContextReranker.Candidate(command, 1f, emptyList())) + englishCands.take(2)
            else reranker.rerank(raw.copy(text = command), ctx)
            val reply = sink.handle(cands, lang)
            if (!isActive) return@launch
            if (reply.isNullOrBlank()) { _state.value = VoiceEngine.State.IDLE; return@launch }
            say(reply, lang)
        }
    }

    private fun concat(frames: List<FloatArray>): FloatArray {
        val out = FloatArray(frames.sumOf { it.size }); var i = 0
        for (f in frames) { f.copyInto(out, i); i += f.size }
        return out
    }

    /** Hindi replies are spoken by the Hindi voice; Devanagari text picks it on its own, [lang] keeps English-only words on it too. */
    private fun say(text: String, lang: SpeechLanguage) {
        _state.value = VoiceEngine.State.SPEAKING
        tts.speak(text, lang) {
            if (_state.value == VoiceEngine.State.SPEAKING) { openFollowUp(); _state.value = VoiceEngine.State.IDLE }
        }
    }

    private companion object { const val MAX_FRAMES = 15 * AudioIn.SR / AudioIn.FRAME }   // 15 s, the turn cap
}
