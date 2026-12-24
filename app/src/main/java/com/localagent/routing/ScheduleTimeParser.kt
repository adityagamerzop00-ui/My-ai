package com.localagent.routing

import java.util.Calendar

/**
 * Parses the *when* part of a scheduled command (English / Hindi / Hinglish) and returns the
 * trigger time plus the leftover command to run then:
 *   "kal subah 8 baje WhatsApp kholo" -> tomorrow 08:00, "whatsapp kholo"
 *   "tomorrow at 8 am call mom"       -> tomorrow 08:00, "call mom"
 *   "in 5 minutes open maps"          -> now + 5 min,  "open maps"
 *   "5 minute baad music chalao"      -> now + 5 min,  "music chalao"
 *   "shaam 6 baje dost ko call karo"  -> today 18:00,  "dost ko call karo"
 * Null when there is no clear time or nothing left to run. Deliberately conservative: a bare
 * clock time next to alarm/timer words is left to the alarm/timer rules, and relative phrases
 * need an explicit "in …" / "… baad" so "timer 5 minute" never becomes a schedule.
 */
object ScheduleTimeParser {
    data class Parsed(val atMillis: Long, val command: String)

    private val NUMWORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
        "ek" to 1, "do" to 2, "teen" to 3, "chaar" to 4, "paanch" to 5, "chhah" to 6, "saat" to 7, "aath" to 8,
        "nau" to 9, "das" to 10, "gyaarah" to 11, "baarah" to 12)
    private val NUM = "(?:\\d+|" + NUMWORDS.keys.joinToString("|") + ")"
    private val UNIT = "(seconds?|minutes?|mins?|hours?|hrs?|ghante|ghanton|minute|second|sekand|min)"

    private val REL_IN = Regex("""\b(?:in|after)\s+($NUM)\s+$UNIT\b""")
    private val REL_BAAD = Regex("""\b($NUM)\s+$UNIT\s+(?:baad|ke\s+baad)\b""")

    private val DAY = Regex("""\b(day\s+after\s+tomorrow|parso|परसों|kal|कल|tomorrow|aaj|आज|today)\b""")
    private val DAYPART = Regex("""\b(subah|dopahar|shaam|raat|सुबह|दोपहर|शाम|रात)\b""")
    private val CLOCK_COLON = Regex("""\b(\d{1,2})[:.](\d{2})\s*(am|pm|a\.m\.|p\.m\.)?\b""")
    private val CLOCK_BAJE = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(?:baje|bajey|o'clock|oclock|बजे)\s*(am|pm|a\.m\.|p\.m\.)?""")
    private val CLOCK_AMPM = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s+(am|pm|a\.m\.|p\.m\.)\b""")

    private const val MAX_FUTURE_MS = 7L * 24 * 3600 * 1000

    fun parse(text: String, now: Long = System.currentTimeMillis()): Parsed? {
        val t = text.lowercase().trim().trimEnd('.', '!', '?', '।')
        if (t.isEmpty()) return null
        val spans = mutableListOf<IntRange>()

        // 1) Relative: "in 5 minutes" / "5 minute baad".
        val rel = REL_IN.find(t) ?: REL_BAAD.find(t)
        var at: Long? = null
        if (rel != null) {
            val n = rel.groupValues[1].toIntOrNull() ?: NUMWORDS[rel.groupValues[1]] ?: return null
            val unitMs = when {
                rel.groupValues[2].contains("second") || rel.groupValues[2].contains("sekand") -> 1_000L
                rel.groupValues[2].startsWith("h") || rel.groupValues[2].contains("ghant") -> 3_600_000L
                else -> 60_000L
            }
            val delta = n * unitMs
            if (delta <= 0 || delta > MAX_FUTURE_MS) return null
            at = now + delta
            spans += rel.range
        }

        // 2) Day word / daypart / clock (absolute times).
        val dayOffset: Int? = DAY.find(t)?.let { m ->
            spans += m.range
            when (m.groupValues[1]) {
                "parso", "परसों", "day after tomorrow" -> 2
                "kal", "कल", "tomorrow" -> 1
                else -> 0 // aaj / today / आज
            }
        }
        val daypart: String? = DAYPART.find(t)?.let { spans += it.range; it.groupValues[1] }
        var hour: Int? = null; var minute = 0; var ampm: String? = null
        if (at == null) {
            val clock = CLOCK_COLON.find(t) ?: CLOCK_BAJE.find(t) ?: CLOCK_AMPM.find(t)
            if (clock != null) {
                val h = clock.groupValues[1].toIntOrNull() ?: return null
                val mi = clock.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
                val ap = clock.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }
                if (mi > 59 || (!ap.isNullOrEmpty() && h !in 1..12) || h > 23) return null
                hour = h; minute = mi; ampm = ap
                spans += clock.range
            }
        }
        if (at == null && dayOffset == null && daypart == null && hour == null) return null

        // 3) Leftover command (time phrases stripped, connectors trimmed). Alarm/timer belong to their own rules.
        val command = leftover(t, spans)
        if (command.length < 2) return null
        if (command.startsWith("alarm") || command.startsWith("timer") || command.startsWith("set alarm") || command.startsWith("set timer")) return null

        // 4) Compose the absolute time.
        if (at == null) {
            var h = hour
            if (h == null) {
                val dflt = when (daypart) {
                    "subah", "सुबह" -> 7; "dopahar", "दोपहर" -> 13; "shaam", "शाम" -> 18; "raat", "रात" -> 21; else -> 8
                }
                h = dflt; minute = 0
            } else if (ampm != null) {
                if (ampm.startsWith("p") && h < 12) h += 12
                if (ampm.startsWith("a") && h == 12) h = 0
            } else {
                when (daypart) {
                    "shaam", "शाम", "raat", "रात" -> if (h in 1..11) h += 12
                    "subah", "सुबह" -> if (h == 12) h = 0
                }
                if ((daypart == "raat" || daypart == "रात") && h == 12) h = 0
            }
            val cal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (dayOffset != null) add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, minute)
            }
            var millis = cal.timeInMillis
            if (millis <= now + 30_000 && (dayOffset == null || dayOffset == 0)) {
                cal.add(Calendar.DAY_OF_YEAR, 1); millis = cal.timeInMillis  // today's time already passed -> tomorrow
            }
            at = millis
        }
        if (at <= now || at > now + MAX_FUTURE_MS) return null
        return Parsed(at, command)
    }

    private fun leftover(t: String, spans: List<IntRange>): String {
        val sb = StringBuilder(t)
        for (r in spans.sortedByDescending { it.first }) sb.replace(r.first, r.last + 1, " ")
        var s = sb.toString().replace(Regex("\\s+"), " ").trim()
        val lead = Regex("^(?:at|on|ko|to|par|pe|toh|please)\\s+")
        while (true) { val m = lead.find(s) ?: break; s = s.removePrefix(m.value) }
        return s.trim().trimEnd(',', ':', '-').trim()
    }
}
