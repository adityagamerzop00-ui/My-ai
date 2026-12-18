package com.localagent.voice

/**
 * Splits text that arrives in pieces (a streamed reply) into speakable chunks as soon as each is complete, so TTS can
 * start on the first sentence while the rest is still being produced. A long run without punctuation is cut at the
 * last comma or space after [softLimit] characters, so the first audio is never held back by a run-on sentence.
 */
class SentenceChunker(private val softLimit: Int = 120, private val firstChunkLimit: Int = 60) {
    private val buf = StringBuilder()
    private var emitted = 0

    fun push(text: String): List<String> {
        buf.append(text)
        val out = ArrayList<String>()
        while (true) {
            val cut = nextCut() ?: break
            val chunk = buf.substring(0, cut).trim()
            buf.delete(0, cut)
            if (chunk.isNotEmpty()) { out += chunk; emitted++ }
        }
        return out
    }

    /** End of the reply: whatever is left. */
    fun flush(): List<String> { val rest = buf.toString().trim(); buf.setLength(0); return if (rest.isEmpty()) emptyList() else listOf(rest).also { emitted++ } }

    private fun nextCut(): Int? {
        for (i in buf.indices) {
            val c = buf[i]
            // A sentence ender counts once the next character (a space) has arrived, so "3.5" or "U.S." mid-stream don't split.
            if (c in ENDERS && i + 1 < buf.length && buf[i + 1].isWhitespace()) return i + 1
            if (c in HARD_ENDERS) return i + 1
        }
        val limit = if (emitted == 0) firstChunkLimit else softLimit
        if (buf.length > limit) {
            val window = buf.substring(0, limit)
            val comma = window.lastIndexOfAny(charArrayOf(',', ';', ':', '\u2014'))
            if (comma >= limit / 3) return comma + 1
            val space = window.lastIndexOf(' ')
            if (space > 0) return space + 1
        }
        return null
    }

    private companion object {
        val ENDERS = setOf('.', '!', '?', ';')
        val HARD_ENDERS = setOf('\u0964', '\u0965', '\n')   // Devanagari danda, double danda, newline
    }
}
