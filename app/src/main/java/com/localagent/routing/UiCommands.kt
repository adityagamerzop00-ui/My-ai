package com.localagent.routing

import com.localagent.intent.AppCatalog

/**
 * Pure-Kotlin mapping from words (English / Hindi Devanagari / Hinglish) to physical-touch steps.
 * Stage B ([IntentDispatcher]) executes these steps on the foreground app through the accessibility
 * service: launch the named editor via [AppCatalog], then tap/scroll/navigate. Video editing is
 * always done this way — taps in the real app — never by generating or running a script.
 *
 * Two producers feed it:
 *  - the 0.5B parser's params (action/app/command/text), normalised here, and
 *  - a deterministic text scan (lexicon below) used when the parser's params are thin, and as the
 *    rescue path when the parser times out or is not confident, so an actionable command in any of
 *    the three languages is executed instead of dissolving into chat.
 */
sealed interface UiStep {
    /** Bring [spoken] (app name as the user said it) to the foreground first. */
    data class OpenApp(val spoken: String) : UiStep
    data class Tap(val label: String) : UiStep
    object ScrollDown : UiStep
    object ScrollUp : UiStep
    object Back : UiStep
    object Home : UiStep
    object Recents : UiStep
    object Notifications : UiStep
}

object UiCommands {
    /** Confidence stamped on a lexicon rescue: above the parser floor, below a real parse. */
    const val RESCUE_CONFIDENCE = 0.6
    private const val MAX_TEXT_STEPS = 5
    private const val MAX_STEPS = 6

    fun normText(s: String): String =
        // \\p{M} keeps Devanagari vowel signs / nukta attached to their consonants.
        s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")

    /**
     * The known app named in [text] (spoken form as written), searching 1–3 word windows longest-first
     * through [AppCatalog] (exact aliases, then its conservative fuzzy match for STT mishearings).
     */
    fun appMention(text: String): String? {
        val words = normText(text).split(' ').filter { it.isNotEmpty() }
        for (len in 3 downTo 1) {
            for (i in 0..words.size - len) {
                val w = words.subList(i, i + len).joinToString(" ")
                if (AppCatalog.lookup(w) != null) return w
            }
        }
        return null
    }

    private val OPEN_VERBS = setOf("open", "launch", "start", "kholo", "khol", "khul", "shuru", "खोलो", "खोल", "शुरू")

    private fun hasOpenVerb(norm: String): Boolean = norm.split(' ').any { it in OPEN_VERBS }

    /** Editing phrases (EN/HI/Hinglish) -> taps in order. Matched on word boundaries in normalised text. */
    private data class Lex(val phrases: List<String>, val steps: List<UiStep>)

    private val LEXICON: List<Lex> = listOf(
        Lex(listOf("new project", "naya project", "new video banao", "naya video", "नया प्रोजेक्ट", "नया वीडियो"),
            listOf(UiStep.Tap("New project"))),
        Lex(listOf("import video", "import the video", "import a video", "add video", "add a video",
            "video import karo", "video add karo", "वीडियो इंपोर्ट करो", "वीडियो डालो"),
            listOf(UiStep.Tap("New project"))),
        Lex(listOf("add text", "text add", "text lagao", "text jodo", "text daalo", "text likho",
            "caption add", "caption lagao", "subtitle add", "upar likho",
            "टेक्स्ट जोड़ो", "टेक्स्ट लगाओ", "टेक्स्ट ऐड करो", "टेक्स्ट डालो", "कैप्शन जोड़ो", "ऊपर लिखो"),
            listOf(UiStep.Tap("Text"), UiStep.Tap("Add text"))),
        Lex(listOf("add sticker", "add stickers", "sticker lagao", "sticker add", "स्टिकर लगाओ", "स्टिकर जोड़ो"),
            listOf(UiStep.Tap("Stickers"))),
        Lex(listOf("add music", "music lagao", "music add", "music jodo", "गाना लगाओ", "म्यूज़िक जोड़ो", "म्यूजिक लगाओ"),
            listOf(UiStep.Tap("Audio"), UiStep.Tap("Music"))),
        Lex(listOf("add effect", "add effects", "effect lagao", "effects lagao", "इफेक्ट लगाओ"),
            listOf(UiStep.Tap("Effects"))),
        Lex(listOf("apply filter", "add filter", "filter lagao", "फिल्टर लगाओ"),
            listOf(UiStep.Tap("Filters"))),
        Lex(listOf("trim karo", "trim lagao", "trim", "ट्रिम करो"),
            listOf(UiStep.Tap("Trim"))),
        Lex(listOf("split karo", "split lagao", "बीच से काटो", "स्प्लिट करो"),
            listOf(UiStep.Tap("Split"))),
        Lex(listOf("add overlay", "overlay lagao", "ओवरले जोड़ो"),
            listOf(UiStep.Tap("Overlay"))),
        Lex(listOf("clip delete karo", "video delete karo", "क्लिप डिलीट करो"),
            listOf(UiStep.Tap("Delete"))),
        Lex(listOf("preview karo", "preview dikhao", "वीडियो चलाओ", "प्रीव्यू करो"),
            listOf(UiStep.Tap("Play"))),
        Lex(listOf("undo karo", "undo", "अनडू करो"),
            listOf(UiStep.Tap("Undo"))),
        Lex(listOf("export karo", "export kar", "video export", "export", "एक्सपोर्ट करो", "सेव करो", "एक्सपोर्ट"),
            listOf(UiStep.Tap("Export")))
    )

    private data class Hit(val idx: Int, val phraseLen: Int, val order: Int, val steps: List<UiStep>)

    /** Lexicon steps found in already-normalised [norm], in spoken order, de-duplicated. */
    private fun lexiconSteps(norm: String): List<UiStep> {
        if (norm.isEmpty()) return emptyList()
        val padded = " $norm "
        val hits = mutableListOf<Hit>()
        LEXICON.forEachIndexed { order, lex ->
            for (ph in lex.phrases) {
                val idx = padded.indexOf(" $ph ")
                if (idx >= 0) hits += Hit(idx, ph.length, order, lex.steps)
            }
        }
        return hits.sortedWith(compareBy<Hit> { it.idx }.thenByDescending { it.phraseLen }.thenBy { it.order })
            .flatMap { it.steps }.distinct().take(MAX_TEXT_STEPS)
    }

    /**
     * Steps implied by the bare text: an app to bring forward (when the user opens it or edits in it)
     * followed by the lexicon taps in spoken order. Empty when nothing actionable is recognised.
     */
    fun textSteps(text: String): List<UiStep> {
        val norm = normText(text)
        val lex = lexiconSteps(norm)
        // 0.6.3: bare "edit video on/in X" (0.5B timeout rescue): open X if it resolves,
        // else the default editor — an STT-garbled name ("kepard") must not dissolve to chat.
        val editVideo = EDIT_VIDEO.containsMatchIn(norm)
        val app = appMention(text) ?: if (editVideo) editVideoApp(norm) else null
        val open = app != null && (lex.isNotEmpty() || hasOpenVerb(norm) || editVideo)
        return ((if (open) listOf(UiStep.OpenApp(app!!)) else emptyList()) + lex).take(MAX_TEXT_STEPS)
    }

    private val EDIT_VIDEO = Regex("\\b(?:edit|make|create|banao|banau)\\s+(?:a\\s+)?(?:video|reel)\\b|\\b(?:video|reel)\\s+(?:edit|banao|banau)\\b|\\b(?:वीडियो|रील)\\s+(?:बनाओ|एडिट)\\b|\\bएडिट\\s+(?:करो\\s+)?(?:वीडियो|रील)\\b")

    /** App for a bare edit-video request: the trailing in/on word if it resolves in the catalog, else CapCut. */
    private fun editVideoApp(norm: String): String {
        val cand = Regex("\\b(?:in|on)\\s+([\\p{L}]+)$").find(norm)?.groupValues?.get(1)
            ?: norm.split(' ').lastOrNull()
        return if (cand != null && AppCatalog.lookup(cand) != null) cand else "capcut"
    }

    /**
     * Steps for a parsed intent: params normalised (synonyms, Hinglish/Devanagari verbs), the named
     * app brought to the foreground first (except for pure navigation like a bare Back), then taps.
     * Falls back to scanning the original text when the params carry no usable command.
     */
    fun stepsFor(intent: ParsedIntent, text: String): List<UiStep> {
        val p = intent.params
        fun s(vararg keys: String) = keys.firstNotNullOfOrNull { k -> p[k]?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
        val app = s("app", "name", "package")
        val cmdRaw = normText(s("command", "action", "op") ?: "")
        val cmd = cmdRaw.replace(' ', '_')
        val target = s("text", "target", "label")

        val nav: UiStep? = when {
            cmd == "back" || cmd == "go_back" || cmdRaw == "peeche jao" || cmdRaw == "वापस जाओ" || cmdRaw == "पीछे जाओ" -> UiStep.Back
            cmd == "home" || cmd == "go_home" || cmdRaw == "होम जाओ" -> UiStep.Home
            "recent" in cmd -> UiStep.Recents
            "notification" in cmd -> UiStep.Notifications
            cmd == "scroll_down" || cmd == "scrolldown" || cmd == "swipe_up" || cmdRaw == "neeche scroll karo" ||
                cmdRaw == "नीचे स्क्रॉल करो" || ("scroll" in cmd && "down" in cmd) -> UiStep.ScrollDown
            cmd == "scroll_up" || cmd == "scrollup" || cmd == "swipe_down" || cmdRaw == "upar scroll karo" ||
                cmdRaw == "ऊपर स्क्रॉल करो" || ("scroll" in cmd && "up" in cmd) -> UiStep.ScrollUp
            else -> null
        }
        if (nav != null && intent.action == "ui_action") {
            val openApp = app ?: appMention(text)
            return if (openApp != null && app == null && !hasOpenVerb(normText(text)) && lexiconSteps(normText(text)).isEmpty())
                listOf(nav)   // app only mentioned in passing: a bare Back stays a bare Back
            else if (openApp != null) listOf(UiStep.OpenApp(openApp), nav) else listOf(nav)
        }

        val out = mutableListOf<UiStep>()
        if (app != null && intent.action == "ui_action") out += UiStep.OpenApp(app)
        out += lexiconSteps(cmdRaw)
        val tapLike = "tap" in cmd || "click" in cmd || "press" in cmd || cmdRaw.isEmpty()
        if (target != null && (tapLike || out.none { it is UiStep.Tap })) out += UiStep.Tap(target)
        if (out.none { it is UiStep.Tap } && cmdRaw.isNotEmpty() &&
            cmdRaw in KNOWN_VERB_LABELS) out += UiStep.Tap(KNOWN_VERB_LABELS.getValue(cmdRaw))
        // A launch_app that reached here (dispatcher routing) still needs its app opened.
        if (intent.action == "launch_app" && app != null && out.none { it is UiStep.OpenApp })
            out.add(0, UiStep.OpenApp(app))
        // Preserve the full request: append any lexicon steps the user's own words carry that the
        // (single-command) params did not. The params' app wins over a second app from the text scan.
        val fromParams = out.distinct()
        val fromTextAll = textSteps(text)
        val fromText = if (fromParams.any { it is UiStep.OpenApp }) fromTextAll.filterNot { it is UiStep.OpenApp } else fromTextAll
        return (fromParams + fromText).distinct().take(MAX_STEPS)
    }

    private val KNOWN_VERB_LABELS = mapOf(
        "delete" to "Delete", "export" to "Export", "undo" to "Undo", "split" to "Split",
        "trim" to "Trim", "save" to "Save", "share" to "Share", "send" to "Send", "play" to "Play"
    )

    /**
     * Deterministic rescue intent from the text alone (parser timeout / unknown / low confidence /
     * a cloud route for work that is plainly local). Null when the text is negated — a negated
     * command is never rescued into action — or when nothing actionable is recognised.
     */
    fun rescueIntent(text: String): ParsedIntent? {
        if (NegationGuard.isNegated(text)) return null
        val steps = textSteps(text)
        if (steps.isEmpty()) return null
        val params = LinkedHashMap<String, Any?>()
        appMention(text)?.let { params["app"] = it }
        // 0.6.3: appMention misses STT-garbled editor names; take the app from the steps instead.
        if (params["app"] == null) (steps.firstOrNull { it is UiStep.OpenApp } as? UiStep.OpenApp)?.let { params["app"] = it.spoken }
        val first = steps.first()
        return if (steps.size == 1 && first is UiStep.OpenApp) {
            ParsedIntent("launch_app", params, "local", false, RESCUE_CONFIDENCE)
        } else {
            params["command"] = "tap"
            (steps.firstOrNull { it is UiStep.Tap } as? UiStep.Tap)?.let { params["text"] = it.label }
            ParsedIntent("ui_action", params, "local", false, RESCUE_CONFIDENCE)
        }
    }

    /** True when [text] is a local touch/app command the lexicon can act on (used to keep parser
     *  "cloud_gemini" answers for plainly local work local instead of handing them to chat). */
    fun isLocalActionable(text: String): Boolean = rescueIntent(text) != null
}
