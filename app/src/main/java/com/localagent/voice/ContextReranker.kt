package com.localagent.voice

/**
 * Domain-adaptive re-ranker. The ASR gives one best transcript; this builds alternatives by snapping
 * spans to entities the user can actually mean right now (installed apps, contacts, on-screen labels,
 * recent media, habit names), then scores each candidate. Cheap: pure Kotlin, no model.
 *
 * score = asrPrior + entityBoost + grammarFit - editPenalty
 */
class ContextReranker(private val maxCandidates: Int = 5) {

    data class Context(
        val entities: Map<String, Float>,          // entity text (lowercase) -> weight (recency/frequency, 0..1)
        val commandVerbs: Set<String> = DEFAULT_VERBS,
        val foregroundApp: String? = null
    )
    data class Candidate(val text: String, val score: Float, val snapped: List<String>)

    fun rerank(asr: AsrResult, ctx: Context): List<Candidate> {
        val words = asr.text.split(' ').filter { it.isNotBlank() }
        val cands = mutableListOf(Candidate(asr.text, score(asr.text, ctx, emptyList(), 0f), emptyList()))
        // Try snapping every 1-3 word span to the phonetically closest entity.
        for (len in 1..3) for (i in 0..words.size - len) {
            val span = words.subList(i, i + len).joinToString(" ")
            val best = ctx.entities.keys
                .map { it to similarity(span, it) }
                .filter { (e, sim) -> sim >= 0.72f && e != span }
                .maxByOrNull { it.second } ?: continue
            val text = (words.subList(0, i) + best.first + words.subList(i + len, words.size)).joinToString(" ")
            val penalty = (1f - best.second) * 1.5f
            cands += Candidate(text, score(text, ctx, listOf(best.first), penalty), listOf(best.first))
        }
        return cands.distinctBy { it.text }.sortedByDescending { it.score }.take(maxCandidates)
    }

    private fun score(text: String, ctx: Context, snapped: List<String>, penalty: Float): Float {
        var s = 1f   // ASR prior (single hypothesis; replace with path scores if your decoder exposes n-best)
        for ((e, w) in ctx.entities) if (text.contains(e)) s += 0.6f * w
        val first = text.substringBefore(' ')
        if (first in ctx.commandVerbs) s += 0.4f                          // looks like a command
        if (ctx.foregroundApp != null && text.contains(ctx.foregroundApp)) s += 0.2f
        return s - penalty
    }

    /** Blend of phonetic-key match and normalised edit distance. */
    fun similarity(a: String, b: String): Float {
        val ed = 1f - levenshtein(a, b).toFloat() / maxOf(a.length, b.length, 1)
        val ph = 1f - levenshtein(phoneticKey(a), phoneticKey(b)).toFloat() / maxOf(phoneticKey(a).length, phoneticKey(b).length, 1)
        return 0.4f * ed + 0.6f * ph
    }

    /** Lightweight English phonetic key (consonant skeleton with common sound merges). */
    private fun phoneticKey(s: String): String {
        var t = s.lowercase().replace(Regex("[^a-z ]"), "")
            .replace("ph", "f").replace("ck", "k").replace("qu", "kw").replace("x", "ks")
            .replace("wh", "w").replace("th", "0").replace("sh", "x").replace("ch", "x")
            .replace(Regex("[ckq]"), "k").replace(Regex("[sz]"), "s").replace(Regex("[dt]"), "t")
            .replace(Regex("[bp]"), "p").replace(Regex("[fv]"), "f").replace(Regex("[gj]"), "k")
        t = t.split(' ').joinToString(" ") { w -> if (w.isEmpty()) w else w[0] + w.drop(1).replace(Regex("[aeiouyhw]"), "") }
        return t.replace(Regex("(.)\\1+"), "$1")
    }

    private fun levenshtein(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    companion object {
        val DEFAULT_VERBS = setOf("open", "play", "call", "text", "send", "search", "set", "turn", "start",
            "stop", "pause", "show", "find", "navigate", "remind", "go", "close", "read")
    }
}
