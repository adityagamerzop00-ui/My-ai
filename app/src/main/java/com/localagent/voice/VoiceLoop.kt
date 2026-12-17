package com.localagent.voice

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Module C plugs in here: takes the re-ranked candidates, returns what to say back (or null for silence). */
interface IntentSink { suspend fun handle(candidates: List<ContextReranker.Candidate>): String? }

/** Supplies the live context for hotwords and re-ranking (apps, contacts, screen labels; from Module A/D). */
interface ContextProvider { suspend fun current(): ContextReranker.Context }

/**
 * VAD -> streaming ASR -> re-ranker -> intent sink -> Piper TTS, with barge-in.
 * All audio work runs on one dispatcher thread, so there is no locking around the ASR stream.
 */
class VoiceLoop(
    private val vad: SileroVad,
    private val asr: StreamingAsr,
    private val reranker: ContextReranker,
    private val tts: PiperTts,
    private val context: ContextProvider,
    private val sink: IntentSink,
    private val scope: CoroutineScope
) {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }
    private val _state = MutableStateFlow(State.IDLE); val state: StateFlow<State> = _state
    private val _partial = MutableStateFlow(""); val partial: StateFlow<String> = _partial

    private val frames = Channel<FloatArray>(capacity = 64, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val audioDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val mic = AudioIn { frames.trySend(it) }
    private val preRoll = ArrayDeque<FloatArray>()           // ~320 ms kept so the first syllable isn't clipped
    private var cachedCtx: ContextReranker.Context? = null
    private var thinkJob: Job? = null

    // Barge-in needs stronger evidence than normal listening: the speaker can leak past AEC.
    private val bargeInThreshold = 0.75f
    private val bargeInFrames = 6                             // ~190 ms of confident speech
    private var bargeRun = 0

    fun start() {
        scope.launch(audioDispatcher) { for (f in frames) onFrame(f) }
        mic.start()
    }

    fun stop() { mic.stop(); tts.interrupt(); thinkJob?.cancel(); frames.close(); _state.value = State.IDLE }

    private suspend fun onFrame(f: FloatArray) {
        when (_state.value) {
            State.SPEAKING, State.THINKING -> {
                // Barge-in: user talks over the reply (or over the wait). Cut TTS and start a new turn.
                val p = vad.prob(f)
                bargeRun = if (p >= bargeInThreshold) bargeRun + 1 else 0
                remember(f)
                if (bargeRun >= bargeInFrames) {
                    bargeRun = 0
                    tts.interrupt(); thinkJob?.cancel()
                    vad.reset(); beginUtterance()
                }
            }
            State.IDLE -> {
                remember(f)
                if (vad.accept(f) == SileroVad.Event.Start) beginUtterance()
            }
            State.LISTENING -> {
                _partial.value = asr.feed(f)
                if (vad.accept(f) == SileroVad.Event.End) endUtterance()
            }
        }
    }

    private fun remember(f: FloatArray) { preRoll.addLast(f); while (preRoll.size > 10) preRoll.removeFirst() }

    private suspend fun beginUtterance() {
        val ctx = context.current().also { cachedCtx = it }
        asr.begin(hotwords = ctx.entities.entries.sortedByDescending { it.value }.take(200).map { it.key })
        preRoll.forEach { asr.feed(it) }; preRoll.clear()
        _state.value = State.LISTENING
    }

    private fun endUtterance() {
        val result = asr.finish()
        _partial.value = ""
        if (result.text.isBlank()) { _state.value = State.IDLE; return }
        _state.value = State.THINKING
        val ctx = cachedCtx ?: ContextReranker.Context(emptyMap())
        thinkJob = scope.launch {
            val reply = sink.handle(reranker.rerank(result, ctx))
            if (!isActive) return@launch
            if (reply.isNullOrBlank()) { _state.value = State.IDLE; return@launch }
            _state.value = State.SPEAKING
            tts.speak(reply) { if (_state.value == State.SPEAKING) _state.value = State.IDLE }
        }
    }
}
