package com.localagent.voice

/**
 * Per-turn latency of the duplex loop. Stages are marked as they happen; [summary] gives one log line
 * (e.g. "end->asr 120ms, asr->intent 300ms, intent->tts 180ms, total 600ms") and running p50/p95 over recent turns.
 */
class LoopLatency(private val clock: () -> Long = System::currentTimeMillis, private val keep: Int = 50) {
    enum class Stage { SPEECH_END, ASR_FINAL, SECOND_PASS, INTENT_DONE, TTS_FIRST_AUDIO }

    private val marks = LinkedHashMap<Stage, Long>()
    private val totals = ArrayDeque<Long>()
    private val bargeIns = ArrayDeque<Long>()

    fun begin() { marks.clear(); marks[Stage.SPEECH_END] = clock() }
    fun mark(stage: Stage) { if (Stage.SPEECH_END in marks) marks[stage] = clock() }
    fun has(stage: Stage) = stage in marks

    /** Closes the turn and returns its log line (null when the turn never started). */
    fun summary(): String? {
        val start = marks[Stage.SPEECH_END] ?: return null
        val parts = ArrayList<String>()
        var prev = Stage.SPEECH_END to start
        for ((stage, t) in marks) {
            if (stage == Stage.SPEECH_END) continue
            parts += "${short(prev.first)}->${short(stage)} ${t - prev.second}ms"
            prev = stage to t
        }
        val total = prev.second - start
        if (marks.size > 1) { totals.addLast(total); while (totals.size > keep) totals.removeFirst() }
        marks.clear()
        return (parts + "total ${total}ms" + "p50 ${percentile(totals, 50)}ms p95 ${percentile(totals, 95)}ms").joinToString(", ")
    }

    /** Records how long a barge-in took from the first speech frame to silenced audio. */
    fun bargeIn(ms: Long): String {
        bargeIns.addLast(ms); while (bargeIns.size > keep) bargeIns.removeFirst()
        return "barge-in ${ms}ms (p95 ${percentile(bargeIns, 95)}ms, target <$BARGE_IN_TARGET_MS)"
    }

    companion object {
        const val BARGE_IN_TARGET_MS = 70L
        fun percentile(values: Collection<Long>, p: Int): Long {
            if (values.isEmpty()) return 0
            val s = values.sorted()
            val idx = ((p / 100.0) * (s.size - 1)).let { Math.round(it).toInt() }.coerceIn(0, s.size - 1)
            return s[idx]
        }
        private fun short(s: Stage) = when (s) {
            Stage.SPEECH_END -> "end"; Stage.ASR_FINAL -> "asr"; Stage.SECOND_PASS -> "whisper"
            Stage.INTENT_DONE -> "intent"; Stage.TTS_FIRST_AUDIO -> "tts"
        }
    }
}
