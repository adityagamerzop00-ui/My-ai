package com.localagent.intent

import com.localagent.routing.NegationGuard
import com.localagent.routing.ScheduleTimeParser

/**
 * Fast path: deterministic patterns for the commands people say most. Handles them in ~1 ms
 * without waking the LLM. Returns raw tool args (same shape as the LLM output) or null.
 * English + common Hinglish phrasing.
 */
class RuleRouter {
    data class Hit(val tool: String, val args: Map<String, Any>)

    private val number = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40,
        "fifty" to 50, "sixty" to 60, "a" to 1, "an" to 1, "ek" to 1, "do" to 2, "teen" to 3, "paanch" to 5, "das" to 10)

    private data class Rule(val re: Regex, val build: (MatchResult) -> Hit?)

    private val rules = listOf(
        Rule(Regex("^(?:open|launch|start|kholo|khol do|खोलो|खोल दो|शुरू करो) (?:the )?(.+?)(?: app)?$")) { m -> openAppHit(m.groupValues[1]) },
        Rule(Regex("^(.+?) (?:kholo|khol do|open karo|खोलो|खोल दो)$")) { m -> openAppHit(m.groupValues[1]) },
        // Physical-touch UI commands (EN/HI/Hinglish): tap/scroll/navigate inside the foreground app,
        // e.g. CapCut editing steps. Validator + confirmation gate judge every tap like any tool call.
        Rule(Regex("^(?:tap|click|press) (?:on )?(?:the )?(.+)$")) { Hit("ui_action", mapOf("command" to "tap", "text" to it.groupValues[1])) },
        Rule(Regex("^(.+?) (?:par|pe) (?:tap|click) (?:karo|kar do|dabao)$")) { Hit("ui_action", mapOf("command" to "tap", "text" to it.groupValues[1])) },
        Rule(Regex("^(.+?) (?:dabao|daba do|दबाओ)$")) { Hit("ui_action", mapOf("command" to "tap", "text" to it.groupValues[1])) },
        Rule(Regex("^(?:scroll|swipe) (down|up|neeche|upar)$|^neeche scroll karo$|^upar scroll karo$")) { m ->
            val w = m.groupValues[1]
            Hit("ui_action", mapOf("command" to if (w == "down" || w == "neeche" || m.value.startsWith("neeche")) "scroll_down" else "scroll_up"))
        },
        Rule(Regex("^(?:go )?back$|^back karo$|^peeche jao$|^वापस जाओ$|^पीछे जाओ$")) { Hit("ui_action", mapOf("command" to "back")) },
        Rule(Regex("^(?:go )?home$|^home (?:jao|jayo)$|^होम जाओ$")) { Hit("ui_action", mapOf("command" to "home")) },
        Rule(Regex("^(?:call|phone|dial) (.+)$")) { Hit("call", mapOf("contact" to it.groupValues[1])) },
        Rule(Regex("^(.+?) ko call (?:karo|kar do|lagao)$")) { Hit("call", mapOf("contact" to it.groupValues[1])) },
        Rule(Regex("^(?:set (?:a )?)?timer (?:for )?(\\S+) (second|minute|hour)s?$")) { m ->
            val n = toInt(m.groupValues[1]) ?: return@Rule null
            val mult = when (m.groupValues[2]) { "second" -> 1; "minute" -> 60; else -> 3600 }
            Hit("set_timer", mapOf("seconds" to n * mult))
        },
        Rule(Regex("^(?:set (?:an )?)?alarm (?:for |at )?(\\d{1,2})(?::(\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)?$")) { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val ap = m.groupValues[3]
            if (h > 23 || min > 59) return@Rule null
            if (ap.startsWith("p") && h < 12) h += 12
            if (ap.startsWith("a") && h == 12) h = 0
            Hit("set_alarm", mapOf("hour" to h, "minute" to min))
        },
        Rule(Regex("^(?:cancel|remove|delete) (?:scheduled|schedule|reminder)(?: task)?(?: (.+))?$")) { m ->
            Hit("cancel_schedule", mapOf("label" to m.groupValues[2]))
        },
        Rule(Regex("^scheduled (?:task|reminder) (?:hata do|cancel karo|band karo|hatao)$")) {
            Hit("cancel_schedule", mapOf("label" to ""))
        },
        Rule(Regex("^(?:turn |switch )?(on|off) (?:the )?(wifi|wi-fi|bluetooth|flashlight|torch|dnd|do not disturb|airplane mode)$")) { m ->
            setting(m.groupValues[2])?.let { Hit("toggle_setting", mapOf("setting" to it, "on" to (m.groupValues[1] == "on"))) }
        },
        Rule(Regex("^(?:turn |switch )?(?:the )?(wifi|wi-fi|bluetooth|flashlight|torch|dnd|do not disturb|airplane mode) (on|off)$")) { m ->
            setting(m.groupValues[1])?.let { Hit("toggle_setting", mapOf("setting" to it, "on" to (m.groupValues[2] == "on"))) }
        },
    )

    /** Keyword app-launch only when the name actually resolves (catalog/fuzzy or a package);
     *  otherwise the words likely carry an intent ("start learning") — fall through to the 0.5B. */
    private fun openAppHit(app: String): Hit? {
        val a = app.trim()
        return if (AppCatalog.lookup(a) != null || a.contains('.')) Hit("open_app", mapOf("app" to a)) else null
    }

    fun route(text: String): Hit? {
        val t = text.lowercase().trim().trimEnd('.', '!', '?').replace(Regex("^(?:please |hey |ok |okay )+"), "")
        // 0.6.0 scheduler first: "kal 8 baje whatsapp kholo" must not be read as "open the app
        // named 'kal 8 baje whatsapp'". Negated commands never schedule (deterministic guard).
        if (!NegationGuard.isNegated(t)) {
            ScheduleTimeParser.parse(t)?.let { p ->
                return Hit("schedule_task", mapOf("command" to p.command, "at" to (p.atMillis / 1000).toInt(), "label" to p.command.take(24)))
            }
            // Links (0.6.1): extracted from the ORIGINAL text — reel/video ids are case-sensitive,
            // and the normalized copy above is lowercased for matching. Opens in the owning app
            // (Instagram reel -> Instagram, YouTube watch -> YouTube) via ACTION_VIEW.
            extractUrl(text)?.let { u -> return Hit("open_link", mapOf("url" to u)) }
        }
        for (r in rules) r.re.matchEntire(t)?.let { m -> r.build(m)?.let { return it } }
        return null
    }

    private val urlExplicit = Regex("https?://[^\\s\"']+")
    private val urlBare = Regex("\\b(?:www\\.)?[\\w-]+(?:\\.[\\w-]+)+(/\\S*)?")
    private val fileExt = Regex("\\.(?:png|jpe?g|gif|mp3|mp4|pdf|zip|txt|html)$", RegexOption.IGNORE_CASE)

    /** First http(s) URL or bare domain in [text], https-prefixed if needed, sentence punctuation trimmed. */
    private fun extractUrl(text: String): String? {
        val m = (urlExplicit.find(text) ?: urlBare.find(text))?.value ?: return null
        val u = m.trimEnd('.', ',', '!', '?', ')', ']', '"', '\'')
        val full = if (u.contains("://")) u else "https://$u"
        // A bare domain ending in a common file extension is likely a filename ("photo.png"), not a link.
        if (!u.contains("://") && fileExt.containsMatchIn(u.substringBefore('/'))) return null
        return full.takeIf { it.substringAfter("://").contains('.') }
    }

    private fun toInt(s: String) = s.toIntOrNull() ?: number[s]
    private fun setting(s: String) = when (s) {
        "wifi", "wi-fi" -> "wifi"; "bluetooth" -> "bluetooth"; "flashlight", "torch" -> "flashlight"
        "dnd", "do not disturb" -> "dnd"; "airplane mode" -> "airplane"; else -> null
    }
}
