package com.localagent.research

/**
 * Removes personal identifiers before anything leaves the device. Two layers:
 *  1. Patterns: phone, email, Aadhaar, PAN, card numbers (Luhn-checked), UPI IDs, IFSC, IPs, long digit runs.
 *  2. Known personal terms from Module A and the device: the user's name, contact names, saved places, habit names.
 * Each hit becomes a placeholder like [PERSON_1]; the mapping stays on the device so answers can be re-personalised locally.
 */
class PiiScrubber(private val personalTerms: () -> Map<String, Kind>) {

    enum class Kind { PERSON, PLACE, ORG, PHONE, EMAIL, ID, CARD, UPI, IP, NUMBER }
    data class Result(val text: String, val placeholders: Map<String, String>) {
        val redactions get() = placeholders.size
        /** Put the real values back into text that came back from the network (local only). */
        fun restore(s: String) = placeholders.entries.fold(s) { acc, (k, v) -> acc.replace(k, v) }
    }

    /** Common function words that double as rare first names ("Can", "Will"): never mask these in
     *  commands/logs, or a plain request reads as masked gibberish (0.6.3 phone-log fix). */
    private val COMMON_WORDS = setOf(
        "can", "will", "may", "must", "shall", "should", "could", "would", "you", "your", "yours",
        "aur", "hai", "hain", "kya", "tum", "aap", "yeh", "woh", "kab", "kyun", "kaise", "kahan",
        "mera", "meri", "mujhe", "tera", "teri", "tujhe", "bhai", "yaar", "sir", "madam", "the", "and")

    private val patterns: List<Pair<Kind, Regex>> = listOf(
        Kind.EMAIL to Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
        Kind.UPI to Regex("\\b[A-Za-z0-9._-]{2,}@(?:ok)?[a-z]{2,}\\b"),                    // after email, so a@b.com isn't UPI
        Kind.CARD to Regex("\\b(?:\\d[ -]?){13,19}\\b"),                                       // before phone/Aadhaar so a card isn't split
        Kind.PHONE to Regex("(?:\\+?91[\\s-]?)?\\b[6-9]\\d{4}[\\s-]?\\d{5}\\b"),             // Indian mobile
        Kind.PHONE to Regex("\\+\\d{1,3}[\\s-]?\\(?\\d{2,4}\\)?[\\s-]?\\d{3,4}[\\s-]?\\d{3,4}"), // international
        Kind.ID to Regex("\\b\\d{4}\\s?\\d{4}\\s?\\d{4}\\b"),                                 // Aadhaar
        Kind.ID to Regex("\\b[A-Z]{5}\\d{4}[A-Z]\\b"),                                        // PAN
        Kind.ID to Regex("\\b[A-Z]{4}0[A-Z0-9]{6}\\b"),                                       // IFSC
        Kind.IP to Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"),
        Kind.NUMBER to Regex("\\b\\d{9,}\\b"),                                                // account numbers etc.
    )

    fun scrub(input: String): Result {
        var text = input
        val map = LinkedHashMap<String, String>()
        val counters = HashMap<Kind, Int>()
        fun tag(kind: Kind, value: String): String {
            map.entries.firstOrNull { it.value.equals(value, true) }?.let { return it.key }
            val n = (counters[kind] ?: 0) + 1; counters[kind] = n
            return "[${kind.name}_$n]".also { map[it] = value }
        }

        for ((kind, re) in patterns) {
            text = re.replace(text) { m ->
                if (kind == Kind.CARD && !luhn(m.value.filter(Char::isDigit))) m.value else tag(kind, m.value)
            }
        }
        // Longest terms first so "Rahul Sharma" wins over "Rahul".
        personalTerms().entries.map { it.key.trim() to it.value }
            .filter { it.first.length >= 3 && it.first.lowercase() !in COMMON_WORDS }
            .sortedByDescending { it.first.length }.forEach { (term, kind) ->
            text = Regex("(?i)\\b${Regex.escape(term)}\\b").replace(text) { tag(kind, it.value) }
        }
        return Result(text, map)
    }

    private fun luhn(d: String): Boolean {
        if (d.length !in 13..19) return false
        var sum = 0; var alt = false
        for (i in d.length - 1 downTo 0) {
            var n = d[i] - '0'
            if (alt) { n *= 2; if (n > 9) n -= 9 }
            sum += n; alt = !alt
        }
        return sum % 10 == 0
    }
}
