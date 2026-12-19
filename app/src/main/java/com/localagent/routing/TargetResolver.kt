package com.localagent.routing

import com.localagent.data.kb.HashingEmbedder

/**
 * Deterministic target resolution for remove / cancel / delete / uninstall / forget: scores every candidate
 * against what was said and either picks one, asks which one (2+ close candidates), or says nothing matched.
 * The same input always gives the same answer (ties broken by label).
 */
object TargetResolver {
    data class Candidate(val id: String, val label: String)

    sealed interface Resolution {
        data class One(val c: Candidate, val score: Float) : Resolution
        data class Ambiguous(val options: List<Candidate>, val question: String) : Resolution
        object None : Resolution
    }

    fun resolve(spoken: String, candidates: List<Candidate>, minScore: Float = 0.55f, margin: Float = 0.1f): Resolution {
        val scored = candidates.map { it to score(spoken, it.label) }
            .filter { it.second >= minScore }
            .sortedWith(compareByDescending<Pair<Candidate, Float>> { it.second }.thenBy { it.first.label })
        if (scored.isEmpty()) return Resolution.None
        val top = scored[0]
        val close = scored.filter { top.second - it.second < margin }
        // An exact label match wins outright unless another candidate has the very same label.
        if (close.size >= 2 && !(top.second >= 0.999f && close.count { it.second >= 0.999f } == 1)) {
            val opts = close.take(3).map { it.first }
            val q = "Which one: " + opts.joinToString(", ", limit = 3) { it.label }.replaceLastSep() + "?"
            return Resolution.Ambiguous(opts, q)
        }
        return Resolution.One(top.first, top.second)
    }

    /** 1.0 exact; token-set overlap plus character similarity otherwise. */
    fun score(spoken: String, label: String): Float {
        val a = norm(spoken); val b = norm(label)
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val ta = HashingEmbedder.tokens(a).toSet(); val tb = HashingEmbedder.tokens(b).toSet()
        val jacc = if (ta.isEmpty() || tb.isEmpty()) 0f else ta.intersect(tb).size.toFloat() / ta.union(tb).size
        val contain = if (b.contains(a) || a.contains(b)) 0.8f * minOf(a.length, b.length) / maxOf(a.length, b.length) + 0.15f else 0f
        return maxOf(jacc * 0.9f, contain, ratio(a, b) * 0.85f).coerceAtMost(0.99f)
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
        .removePrefix("the ").removeSuffix(" app").trim()

    private fun String.replaceLastSep(): String { val i = lastIndexOf(", "); return if (i < 0) this else substring(0, i) + " or " + substring(i + 2) }

    private fun ratio(a: String, b: String): Float {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) { val t = dp[j]; dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return 1f - dp[b.length].toFloat() / maxOf(a.length, b.length)
    }
}
