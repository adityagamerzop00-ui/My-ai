package com.localagent.voice

import com.localagent.log.FridayLog
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fully on-device, full-duplex voice loop (Settings › Speech engine › On-device). The mic stays open while Friday
 * speaks, so the user can talk over a reply.
 *
 * Mic (16 kHz PCM, AEC/NS/AGC) -> keyword spotter (custom wake word, sherpa KWS) and Silero VAD
 * -> streaming zipformer (first pass, live partials) -> Whisper-tiny second pass when the first is unsure or Hindi
 * ([AsrArbiter]) -> re-ranker -> intent sink -> streaming Piper TTS. Barge-in ([BargeInDetector]) cuts TTS after
 * 64 ms of confident speech over the echo. Every turn logs its stage latencies ([LoopLatency]).
 *
 * All audio work runs on one dispatcher thread, so the ASR and KWS streams need no locking.
 */
class DuplexVoiceLoop(
    private val detector: SpeechDetector,
    private val vad: SileroVad,
    private val kws: KwsWakeSpotter?,
    private val asr: StreamingAsr,
    private val whisper: WhisperHindi?,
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
    private val arbiter = AsrArbiter()
    private val barge = BargeInDetector()
    private val latency = LoopLatency(clock)
    private val preRoll = ArrayDeque<FloatArray>()
    private val utterance = ArrayList<FloatArray>()
    private var cachedCtx: ContextReranker.Context? = null
    private var thinkJob: Job? = null
    private var kwsWord = ""
    private var kwsSensitivity = -1
    private var wokeByKws = false
    private var speechMs = 0
    private var frameCount = 0
    @Volatile private var followUpUntil = 0L
    @Volatile private var recalibrateRequested = false
    @Volatile private var playbackStarted = false

    override fun start() {
        scope.launch(audioDispatcher) { for (f in frames) runCatching { onFrame(f) }.onFailure { FridayLog.e("MIC", "duplex frame failed", it) } }
        mic.start()
        FridayLog.i("MIC", "duplex loop started (${mic.effects}, kws=${kws != null}, whisper=${whisper != null}, barge-in ${barge.detectionMs()} ms)")
    }

    override fun stop() { mic.stop(); tts.interrupt(); thinkJob?.cancel(); frames.close(); _state.value = VoiceEngine.State.IDLE }

    override fun recalibrate() { recalibrateRequested = true }

    private fun syncKeyword(s: VoiceSettings) {
        val k = kws ?: return
        if (s.wakeWord != kwsWord || s.sensitivity != kwsSensitivity) {
            kwsWord = s.wakeWord; kwsSensitivity = s.sensitivity
            if (!k.setWord(s.wakeWord, s.sensitivity)) FridayLog.w("WAKE", "falling back to transcript wake-word check")
        }
    }

    private suspend fun onFrame(f: FloatArray) {
        if (recalibrateRequested) { recalibrateRequested = false; detector.recalibrate() }
        val s = settings()
        when (_state.value) {
            VoiceEngine.State.SPEAKING, VoiceEngine.State.THINKING -> {
                remember(f)
                if (_state.value == VoiceEngine.State.SPEAKING && !playbackStarted) { playbackStarted = true; barge.startPlayback() }
                val p = vad.prob(f)
                if (barge.accept(p, NoiseFloorEstimator.levelDb(f))) {
                    val t0 = clock()
                    tts.interrupt(); thinkJob?.cancel()
                    // The decision needed barge.detectionMs() of audio; the rest is the time to silence the track.
                    FridayLog.i("LATENCY", latency.bargeIn(barge.detectionMs() + (clock() - t0)))
                    openFollowUp()                      // talking over us is addressed to us
                    detector.reset(); beginUtterance(fromKws = false)
                }
            }
            VoiceEngine.State.IDLE -> {
                remember(f)
                val needWake = s.wakeWordEnabled && clock() >= followUpUntil
                if (needWake && kws != null) syncKeyword(s)
                val spotting = needWake && kws != null && kws.word.isNotEmpty()
                val ev = detector.accept(f)                // always fed, so the noise floor keeps learning
                if (spotting) {
                    val kw = kws!!.accept(f)
                    if (kw != null) {
                        FridayLog.i("WAKE", "kws spotted $kw")
                        detector.reset(); detector.accept(f)   // speech is already in progress
                        beginUtterance(fromKws = true)
                    }
                } else if (ev == SpeechDetector.Event.Start) beginUtterance(fromKws = false)
            }
            VoiceEngine.State.LISTENING -> {
                if (utterance.size < MAX_FRAMES) utterance.add(f)
                speechMs += FRAME_MS
                _partial.value = asr.feed(f)
                val ev = detector.accept(f)
                if (ev == SpeechDetector.Event.End || speechMs >= MAX_FRAMES * FRAME_MS) endUtterance()
            }
        }
        if (++frameCount % 3 == 0) _meter.value = VoiceEngine.Meter(detector.levelDb, detector.noise.noiseDb, detector.threshold, detector.noise.calibrated)
    }

    private fun remember(f: FloatArray) { preRoll.addLast(f); while (preRoll.size > 10) preRoll.removeFirst() }

    private suspend fun beginUtterance(fromKws: Boolean) {
        val ctx = context.current().also { cachedCtx = it }
        asr.begin(hotwords = ctx.entities.entries.sortedByDescending { it.value }.take(200).map { it.key })
        utterance.clear(); speechMs = 0; wokeByKws = fromKws
        // After a KWS hit the wake word is already in the past; only a short pre-roll keeps the first syllable of the command.
        val keep = if (fromKws) preRoll.toList().takeLast(3) else preRoll.toList()
        keep.forEach { asr.feed(it); utterance.add(it) }; preRoll.clear()
        _state.value = VoiceEngine.State.LISTENING
    }

    private fun openFollowUp() {
        val sec = settings().followUpSec
        followUpUntil = if (sec > 0) clock() + sec * 1000L else 0L
    }

    private fun endUtterance() {
        latency.begin()
        val first = asr.finish()
        latency.mark(LoopLatency.Stage.ASR_FINAL)
        _partial.value = ""
        val audio = concat(utterance); utterance.clear()
        val s = settings()
        val inFollowUp = clock() < followUpUntil
        val woke = wokeByKws
        val spokenMs = speechMs
        _state.value = VoiceEngine.State.THINKING
        playbackStarted = false
        val ctx = cachedCtx ?: ContextReranker.Context(emptyMap())
        thinkJob = scope.launch {
            val decision = arbiter.decide(first, spokenMs, AsrArbiter.hindiLikely(first.text, preferHindi = false))
            val second = if (decision.pass == AsrArbiter.Pass.WHISPER && whisper != null)
                withContext(Dispatchers.Default) { runCatching { whisper.hear(audio) }.getOrNull() }.also { latency.mark(LoopLatency.Stage.SECOND_PASS) }
            else null
            if (!isActive) return@launch
            val heard = arbiter.merge(first, second)
            FridayLog.i("STT", "duplex ${heard.source} (${decision.reason}): \"${heard.text}\" conf=${"%.2f".format(first.confidence)}")
            var command = heard.text
            if (s.wakeWordEnabled && !woke) {
                // No KWS (model missing or word not spellable): check the transcript, as the Google loop does.
                when (val m = WakeWord.match(command, s.wakeWord)) {
                    is WakeWord.Match.Command -> command = m.command
                    WakeWord.Match.WakeOnly -> { say(Phrases.yes(heard.language), heard.language); return@launch }
                    WakeWord.Match.None -> if (!inFollowUp) { _state.value = VoiceEngine.State.IDLE; return@launch }
                }
            } else if (woke) {
                // KWS fired; the transcript may still begin with the wake word.
                (WakeWord.match(command, s.wakeWord) as? WakeWord.Match.Command)?.let { command = it.command }
            }
            if (command.isBlank()) {
                if (woke) { say(Phrases.yes(heard.language), heard.language) } else _state.value = VoiceEngine.State.IDLE
                return@launch
            }
            followUpUntil = 0L
            val cands = if (heard.language == SpeechLanguage.HINDI)
                listOf(ContextReranker.Candidate(command, 1f, emptyList())) + (if (first.text.isBlank()) emptyList() else reranker.rerank(first, ctx).take(2))
            else reranker.rerank(AsrResult(command, first.tokens, first.confidence), ctx)
            val reply = sink.handle(cands, heard.language, audio)
            latency.mark(LoopLatency.Stage.INTENT_DONE)
            if (!isActive) return@launch
            if (reply.isNullOrBlank()) { latency.summary()?.let { FridayLog.i("LATENCY", it) }; _state.value = VoiceEngine.State.IDLE; return@launch }
            say(reply, heard.language)
        }
    }

    private fun concat(frames: List<FloatArray>): FloatArray {
        val out = FloatArray(frames.sumOf { it.size }); var i = 0
        for (f in frames) { f.copyInto(out, i); i += f.size }
        return out
    }

    private fun say(text: String, lang: SpeechLanguage) {
        _state.value = VoiceEngine.State.SPEAKING
        tts.speak(text, lang, onFirstAudio = {
            latency.mark(LoopLatency.Stage.TTS_FIRST_AUDIO)
            latency.summary()?.let { FridayLog.i("LATENCY", it) }
        }) {
            if (_state.value == VoiceEngine.State.SPEAKING) { openFollowUp(); _state.value = VoiceEngine.State.IDLE }
        }
    }

    companion object {
        private const val FRAME_MS = AudioIn.FRAME * 1000 / AudioIn.SR
        private const val MAX_FRAMES = 15 * AudioIn.SR / AudioIn.FRAME

        /** Model folders the duplex engine needs (fetched by CI into assets). KWS and Whisper are optional. */
        const val ASR_DIR = "asr"; const val WHISPER_DIR = "whisper"; const val VAD_PATH = "vad/silero_vad.onnx"

        fun requiredPresent(list: (String) -> Array<String>?): Boolean {
            val asr = list(ASR_DIR)?.toSet().orEmpty()
            val vad = list("vad")?.toSet().orEmpty()
            return listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt").all { it in asr } && "silero_vad.onnx" in vad
        }

        fun whisperPresent(list: (String) -> Array<String>?): Boolean {
            val w = list(WHISPER_DIR)?.toSet().orEmpty()
            return listOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt").all { it in w }
        }
    }
}
