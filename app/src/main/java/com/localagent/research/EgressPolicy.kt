package com.localagent.research

/**
 * Decides whether a scrubbed query may leave the device at all.
 * Queries about the user's own data are answered locally or refused, never sent out.
 */
object EgressPolicy {
    sealed interface Verdict { object Allow : Verdict; data class Block(val reason: String) : Verdict }

    private val SELF_REFERENCE = Regex("(?i)\\b(my|mera|meri|mere)\\s+(messages?|chats?|contacts?|photos?|bank|account|password|otp|location|address|health|medical|salary)\\b")
    private val SECRETS = Regex("(?i)\\b(otp|password|pin|cvv|passcode)\\b")

    fun check(original: String, scrubbed: PiiScrubber.Result): Verdict {
        if (SECRETS.containsMatchIn(original)) return Verdict.Block("contains a secret")
        if (SELF_REFERENCE.containsMatchIn(original)) return Verdict.Block("about your own data")
        val words = scrubbed.text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val tagged = words.count { it.startsWith("[") && it.endsWith("]") }
        if (words.isEmpty() || tagged * 2 >= words.size) return Verdict.Block("mostly personal details")
        if (scrubbed.text.length > 300) return Verdict.Block("too long to send safely")
        return Verdict.Allow
    }
}
