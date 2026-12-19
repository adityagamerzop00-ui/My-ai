package com.localagent.security

/**
 * Masks personal identifiers and secrets in log lines before they reach logcat, the log file or the Logs screen.
 * Deliberately narrower than the research scrubber: timings and sample counts in logs must survive.
 */
object PiiRedactor {
    private val rules: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        // Secrets first: bearer tokens, API keys, "password=..." style pairs.
        Regex("(?i)\\b(bearer)\\s+[A-Za-z0-9._~+/=-]{8,}") to { m -> "${m.groupValues[1]} [SECRET]" },
        Regex("\\b(sk|pk|rk)-[A-Za-z0-9_-]{12,}") to { _ -> "[SECRET]" },
        Regex("\\bAIza[0-9A-Za-z_-]{20,}") to { _ -> "[SECRET]" },
        Regex("(?i)\\b(api[_-]?key|token|password|passwd|secret|otp|pin)\\b(\\s*[:=]\\s*|\\s+(?:is\\s+)?)([^\\s,;]{3,})") to
            { m -> "${m.groupValues[1]}${m.groupValues[2]}[SECRET]" },
        Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") to { _ -> "[EMAIL]" },
        Regex("\\b[A-Za-z0-9._-]{2,}@(?:ok)?[a-z]{2,}\\b") to { _ -> "[UPI]" },
        Regex("\\b(?:\\d[ -]?){13,19}\\b") to { m -> if (luhn(m.value.filter(Char::isDigit))) "[CARD]" else m.value },
        Regex("\\b\\d{4}\\s\\d{4}\\s\\d{4}\\b") to { _ -> "[AADHAAR]" },
        Regex("\\b[A-Z]{5}\\d{4}[A-Z]\\b") to { _ -> "[PAN]" },
        Regex("(?:\\+?91[\\s-]?)?(?<!\\d)[6-9]\\d{4}[\\s-]?\\d{5}(?!\\d)") to { _ -> "[PHONE]" },
        Regex("\\+\\d{1,3}[\\s-]?\\(?\\d{2,4}\\)?[\\s-]?\\d{3,4}[\\s-]?\\d{3,4}") to { _ -> "[PHONE]" },
    )

    fun redact(s: String): String {
        if (s.isEmpty()) return s
        var out = s
        for ((re, repl) in rules) out = re.replace(out, repl)
        return out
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
