package com.localagent.routing

/**
 * "Continue where you stopped" in English / Hindi / Hinglish. Deliberately short-command only:
 * a mid-sentence mention ("continue playing music please") must never resume a stored task, and
 * the caller only consults this when a task is actually pending (see TaskJournal).
 */
object ResumePhrases {
    private val EXACT = setOf(
        "continue", "resume", "carry on", "go on", "retry", "try again",
        "continue karo", "aage badhao", "aage karo", "aage badho", "phir se shuru karo", "phir se karo",
        "ek baar aur", "dobara karo",
        "फिर से शुरू करो", "फिर से करो", "आगे बढ़ाओ", "आगे करो", "जारी रखो", "एक बार और", "दोबारा करो")

    private val KEYWORDS = listOf("continue", "resume", "aage badhao", "phir se shuru", "आगे बढ़ाओ", "जारी रखो", "फिर से शुरू")

    fun matches(text: String): Boolean {
        val t = text.lowercase().trim().trimEnd('.', '!', '?', '।')
        if (t in EXACT) return true
        val words = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.size <= 4 && KEYWORDS.any { t.contains(it) }
    }
}
