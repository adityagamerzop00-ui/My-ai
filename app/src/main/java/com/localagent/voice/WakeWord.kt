package com.localagent.voice

/**
 * Wake-word check on the finished transcript. The word must open the utterance (after an optional
 * "hey"/"ok"), so "set an alarm for friday" never wakes the assistant but "friday, set an alarm" does.
 * Fuzzy, because streaming ASR spells names loosely ("jervis", "fry day").
 */
object WakeWord {
    val PRESETS = listOf("friday", "jarvis", "tommy")

    private val ALIASES = mapOf(
        "friday" to setOf("friday", "fryday", "fri day", "fry day", "frieday", "फ्राइडे", "फ्राईडे", "फ्रायडे", "फ्राइडेय", "फ्राइ डे"),
        "jarvis" to setOf("jarvis", "jervis", "jarvas", "jarves", "jar vis", "जार्विस", "जारविस", "जर्विस"),
        "tommy" to setOf("tommy", "tomy", "tommie", "टॉमी", "टोमी", "टामी"))
    private val FILLERS = setOf("hey", "hi", "ok", "okay", "yo", "hello", "oh", "o", "हे", "हाय", "ओके", "अरे", "हेलो")

    sealed interface Match {
        /** Wake word plus a command; [command] is the rest of the utterance. */
        data class Command(val command: String) : Match
        /** Only the wake word was said: acknowledge and listen for the command. */
        object WakeOnly : Match
        object None : Match
    }

    /** Lower-case letters, digits, Devanagari (Hindi transcripts) and single spaces only. */
    fun normalize(s: String) = s.lowercase().replace(Regex("[^a-z0-9\u0900-\u0963\u0966-\u097F ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** A usable custom wake word: one or two words, 3-20 letters in total. */
    fun isValid(word: String): Boolean { val n = normalize(word).replace(Regex("[^a-z0-9 ]"), "").trim(); return n.replace(" ", "").length in 3..20 && n.split(' ').size <= 2 && n.none { it.isDigit() } }

    fun match(transcript: String, wakeWord: String): Match {
        val target = normalize(wakeWord)
        if (target.isEmpty()) return Match.None
        val words = normalize(transcript).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return Match.None
        var start = 0
        while (start < words.size && start < 2 && words[start] in FILLERS) start++
        val aliases = ALIASES[target] ?: setOf(target)
        val targetLen = target.split(' ').size
        // Try spans of 1..(target words + 1), so "fry day" and "jar vis" are caught too.
        for (len in 1..minOf(targetLen + 1, words.size - start)) {
            val span = words.subList(start, start + len).joinToString(" ")
            val compact = span.replace(" ", "")
            if (span in aliases || ratio(compact, target.replace(" ", "")) >= 0.75f ||
                aliases.any { it.any { c -> c in '\u0900'..'\u097F' } && ratio(compact, it.replace(" ", "")) >= 0.75f }) {
                val rest = words.subList(start + len, words.size).joinToString(" ")
                return if (rest.isBlank()) Match.WakeOnly else Match.Command(rest)
            }
        }
        return Match.None
    }

    /** Check every configured wake word; a match with a command beats a bare wake word. */
    fun matchAny(transcript: String, words: List<String>): Match {
        var best: Match = Match.None
        for (w in words) when (val m = match(transcript, w)) {
            is Match.Command -> return m
            Match.WakeOnly -> best = m
            Match.None -> {}
        }
        return best
    }

    /** 1 - normalised Levenshtein distance. */
    fun ratio(a: String, b: String): Float {
        if (a.isEmpty() && b.isEmpty()) return 1f
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return 1f - dp[b.length].toFloat() / maxOf(a.length, b.length)
    }
}
