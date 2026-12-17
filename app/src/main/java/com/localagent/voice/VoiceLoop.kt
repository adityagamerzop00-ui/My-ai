package com.localagent.voice

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Module C plugs in here: takes the re-ranked candidates, returns what to say back (or null for silence). */
interface IntentSink { suspend fun handle(candidates: List<ContextReranker.Candidate>): String? }

/** Supplies the live context for hotwords and re-ranking (apps, contacts, screen labels; from Module A/D). */
interface ContextProvider { suspend fun current(): ContextReranker.Context }

/**
 * Mic -> adaptive VAD ([SpeechDetector]) -> streaming ASR -> wake word -> re-ranker -> intent sink -> Piper TTS,
 * with barge-in. All audio work runs on one dispatcher thread, so there is no locking around the ASR stream.
 */
class VoiceLoop(
    private val detector: SpeechDetector,
    private val asr: StreamingAsr,
    private val reranker: ContextReranker,
    private val tts: PiperTts,
    private val context: ContextProvider,
    private val sink: IntentSink,
    private val settings: () -> VoiceSettings,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    /** Live levels for the UI (orb ripples, settings meter). */
    data class Meter(val levelDb: Float, val noiseDb: Float, val threshold: Float, val calibrated: Boolean)

    private val _state = MutableStateFlow(State.IDLE); val state: StateFlow<State> = _state
    private val _partial = MutableStateFlow(""); val partial: StateFlow<String> = _partial
    private val _meter = MutableStateFlow(Meter(NoiseFloorEstimator.SILENCE_DB, -60f, 0.5f, false)); val meter: StateFlow<Meter> = _meter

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

    fun start() {
        scope.launch(audioDispatcher) { for (f in frames) onFrame(f) }
        mic.start()
    }

    fun stop() { mic.stop(); tts.interrupt(); thinkJob?.cancel(); frames.close(); _state.value = State.IDLE }

    /** Forget the learned noise floor and re-measure the room (from Settings). */
    fun recalibrate() { recalibrateRequested = true }

    private suspend fun onFrame(f: FloatArray) {
        if (recalibrateRequested) { recalibrateRequested = false; detector.recalibrate() }
        when (_state.value) {
            State.SPEAKING, State.THINKING -> {
                // Barge-in: the user talks over the reply (or over the wait). Cut TTS and start a new turn.
                remember(f)
                if (detector.bargeIn(f)) {
                    tts.interrupt(); thinkJob?.cancel()
                    openFollowUp()                            // talking over us is addressed to us
                    detector.reset(); beginUtterance()
                }
            }
            State.IDLE -> {
                remember(f)
                if (detector.accept(f) == SpeechDetector.Event.Start) beginUtterance()
            }
            State.LISTENING -> {
                _partial.value = asr.feed(f)
                if (detector.accept(f) == SpeechDetector.Event.End) endUtterance()
            }
        }
        if (++frameCount % 3 == 0) _meter.value = Meter(detector.levelDb, detector.noise.noiseDb, detector.threshold, detector.noise.calibrated)
    }

    private fun remember(f: FloatArray) { preRoll.addLast(f); while (preRoll.size > 10) preRoll.removeFirst() }

    private suspend fun beginUtterance() {
        val ctx = context.current().also { cachedCtx = it }
        asr.begin(hotwords = ctx.entities.entries.sortedByDescending { it.value }.take(200).map { it.key })
        preRoll.forEach { asr.feed(it) }; preRoll.clear()
        _state.value = State.LISTENING
    }

    private fun openFollowUp() {
        val sec = settings().followUpSec
        followUpUntil = if (sec > 0) clock() + sec * 1000L else 0L
    }

    private fun endUtterance() {
        val raw = asr.finish()
        _partial.value = ""
        if (raw.text.isBlank()) { _state.value = State.IDLE; return }

        val s = settings()
        val inFollowUp = clock() < followUpUntil
        val text: String = if (!s.wakeWordEnabled) raw.text else when (val m = WakeWord.match(raw.text, s.wakeWord)) {
            is WakeWord.Match.Command -> m.command
            WakeWord.Match.WakeOnly -> { say("Yes?"); return }
            WakeWord.Match.None -> if (inFollowUp) raw.text else { _state.value = State.IDLE; return }
        }
        followUpUntil = 0L

        _state.value = State.THINKING
        val ctx = cachedCtx ?: ContextReranker.Context(emptyMap())
        val result = raw.copy(text = text)
        thinkJob = scope.launch {
            val reply = sink.handle(reranker.rerank(result, ctx))
            if (!isActive) return@launch
            if (reply.isNullOrBlank()) { _state.value = State.IDLE; return@launch }
            say(reply)
        }
    }

    private fun say(text: String) {
        _state.value = State.SPEAKING
        tts.speak(text) {
            if (_state.value == State.SPEAKING) { openFollowUp(); _state.value = State.IDLE }
        }
    }
}
