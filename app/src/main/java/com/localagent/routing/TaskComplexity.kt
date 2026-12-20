package com.localagent.routing

import java.util.Locale

/** Deterministic, privacy-safe routing heuristic. Scores are policy signals, not model confidence. */
object TaskComplexity {
    const val SMALL_MODEL_MAX = 0.38

    private val multiStep = Regex("\\b(and then|after that|then|first|next|finally|step by step|multiple|several)\\b", RegexOption.IGNORE_CASE)
    private val reasoning = Regex("\\b(why|compare|分析|explain|reason|summari[sz]e|plan|debug|code|implement|design|research|analy[sz]e|calculate|recommend)\\b", RegexOption.IGNORE_CASE)
    private val conjunctions = Regex("\\b(and|or|but|while|after|before)\\b", RegexOption.IGNORE_CASE)

    /** Returns a stable value in [0, 1]; transcript contents are never logged by this class. */
    fun score(text: String): Double {
        val normalized = text.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return 0.0
        var score = (normalized.length / 180.0).coerceAtMost(0.25)
        score += (multiStep.findAll(normalized).count() * 0.18).coerceAtMost(0.36)
        score += (reasoning.findAll(normalized).count() * 0.22).coerceAtMost(0.44)
        score += (conjunctions.findAll(normalized).count() * 0.07).coerceAtMost(0.21)
        val questionCount = normalized.count { it == '?' }
        score += (questionCount * 0.05).coerceAtMost(0.15)
        if (normalized.count { it == ',' || it == ';' } >= 2) score += 0.10
        return score.coerceIn(0.0, 1.0)
    }

    fun prefersSmall(text: String): Boolean = score(text) <= SMALL_MODEL_MAX
}
