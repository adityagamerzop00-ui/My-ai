package com.localagent.research

/**
 * Decides whether a scrubbed query may leave the device at all.
 * Queries about the user's own data are answered locally or refused, never sent out.
 */
object EgressPolicy {
    sealed interface Verdict { object Allow : Verdict; data class Block(val reason: String) : Verdict }

    private val SELF_REFERENCE = Regex("(?i)\\b(my|mera|meri|mere|apna|apni|apne)\\s+(?:\\w+\\s+)?(messages?|chats?|contacts?|photos?|pictures?|bank|account|password|otp|pin|location|address|health|medical|salary|" +
        "notes?|emails?|mails?|inbox|files?|documents?|screen|calendar|schedule|phone|number|aadhaar|aadhar|pan|card|upi|balance|history|passwords?)\\b")
    /** 0.6.1: questions about the user's own life ("what's my…", "who am I", "where do I live", "did I…", Hindi मेरा/मेरी/मेरे). */
    private val SELF_QUESTION = Regex("(?i)\\b(what'?s my|what is my|where (?:do|did|is|was) (?:i|my)|who am i|did i|have i|when (?:did|do|is) (?:i|my)|mera naam|meri location)\\b|मेरा|मेरी|मेरे|मुझे क्या")
    private val SECRETS = Regex("(?i)\\b(otp|o\\.t\\.p|password|passwd|pin|cvv|passcode|pass code|mpin|upi pin)\\b|ओटीपी|पासवर्ड|पिन|सीवीवी")

    fun check(original: String, scrubbed: PiiScrubber.Result): Verdict {
        if (SECRETS.containsMatchIn(original)) return Verdict.Block("contains a secret")
        if (SELF_REFERENCE.containsMatchIn(original) || SELF_QUESTION.containsMatchIn(original)) return Verdict.Block("about your own data")
        val words = scrubbed.text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val tagged = words.count { it.startsWith("[") && it.endsWith("]") }
        if (words.isEmpty() || tagged * 2 >= words.size) return Verdict.Block("mostly personal details")
        if (scrubbed.text.length > 300) return Verdict.Block("too long to send safely")
        return Verdict.Allow
    }
}
