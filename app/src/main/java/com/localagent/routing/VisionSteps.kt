package com.localagent.routing

import com.localagent.accessibility.NodeSnap
import com.localagent.intent.FastResult
import org.json.JSONObject

/**
 * Pure core of the Gemini vision planner (0.5.4): screen-dump formatting, the prompt sent to the
 * cloud model, and parsing of its one-step answer. No Android, no network — unit-tested.
 *
 * The loop itself lives in app/VisionRunner: dump the screen (the eyes), ask Gemini (with the user's
 * API key) for the next touch, execute it locally through the accessibility service, re-dump, repeat.
 * Execution is always physical touches on this phone; Gemini only decides what to tap.
 */
object VisionSteps {
    const val SYSTEM = "You operate an Android phone by tapping what is on screen. Reply with exactly one JSON object and nothing else."

    /** Onecloud-model decision for the current screen. Coordinates are 0..1000 relative to the screen. */
    data class Step(
        val action: String,               // tap | type | scroll | back | home | done | fail
        val label: String? = null,        // tap: on-screen label to tap
        val x: Int? = null, val y: Int? = null,
        val text: String? = null,         // type: text to enter into the focused field
        val direction: String? = null,    // scroll: up | down
        val say: String? = null           // done/fail: what Friday should say
    )

    private val ACTIONS = setOf("tap", "type", "scroll", "back", "home", "done", "fail", "reply")

    /** A screen dump: package, the formatted element list Friday (and Gemini) can read, and its size. */
    data class ScreenDump(val pkg: String, val text: String, val width: Int, val height: Int)

    /**
     * Formats visible nodes as numbered lines with labels and 0..1000-relative tap points, so the model
     * can answer by label (preferred, robust) or by coordinates. Capped so the prompt stays small.
     */
    fun formatDump(pkg: String, nodes: List<NodeSnap>, width: Int, height: Int): ScreenDump {
        val w = width.coerceAtLeast(1); val h = height.coerceAtLeast(1)
        val lines = nodes
            .filter { it.text.isNotBlank() || it.desc.isNotBlank() || it.clickable || it.editable || it.scrollable }
            .take(90)
            .mapIndexed { i, n ->
                val label = (n.text.ifBlank { n.desc }).replace(Regex("[\\n|]+"), " ").trim().take(40)
                val flags = buildList {
                    if (n.clickable) add("clickable"); if (n.editable) add("editable"); if (n.scrollable) add("scrollable")
                }.joinToString(",")
                val nx = (n.bounds.centerX * 1000 / w).coerceIn(0, 1000)
                val ny = (n.bounds.centerY * 1000 / h).coerceIn(0, 1000)
                "#$i \"$label\"${if (flags.isNotEmpty()) " [$flags]" else ""} @($nx,$ny)"
            }
        val body = if (lines.isEmpty()) "(no visible elements)" else lines.joinToString("\n")
        return ScreenDump(pkg, "App package: $pkg\nScreen ${w}x$h (coordinates below are 0..1000 relative).\nElements:\n$body", w, h)
    }

    /** The user prompt for one step: task, what the screen shows, what was already done. */
    fun buildPrompt(task: String, dumpText: String, history: List<String>, hasImage: Boolean): String = buildString {
        appendLine("Task: $task")
        appendLine()
        appendLine("Screen${if (hasImage) " (photo attached first, element list below)" else ""}:")
        appendLine(dumpText)
        if (history.isNotEmpty()) { appendLine(); appendLine("Already done:"); history.forEach { appendLine("- $it") } }
        appendLine()
        appendLine("For CapCut-style editors: start with \"New project\", use the bottom toolbar (Text, Audio, Stickers, Effects, Filters, Canvas), trim/split on the timeline, and Export at the top-right to finish.")
        appendLine("If the task is a question or an information request rather than a device action, answer it with \"reply\" and tap nothing.")
        appendLine("Reply with exactly one JSON object, no other text:")
        appendLine("""{"action":"tap","label":"<visible label>","x":500,"y":500}""")
        appendLine("""{"action":"type","text":"<text for the focused field>"}""")
        appendLine("""{"action":"scroll","direction":"down"}  or {"action":"back"} / {"action":"home"}""")
        appendLine("""{"action":"reply","say":"<the answer, when the user asked a question or wants information>"}""")
        appendLine("""{"action":"done","say":"<short confirmation>"}  or {"action":"fail","say":"<why>"}""")
        append("Prefer \"label\" when the element is listed above; otherwise give x,y (0..1000). Choose only the NEXT single step.")
    }

    /** Parses the model's one-step JSON (first {...} object; fences/noise tolerated). Null = undecodable. */
    fun parseStep(raw: String?): Step? {
        val json = IntentParser.firstObject(raw ?: return null) ?: return null
        return runCatching {
            val o = JSONObject(json)
            val action = o.optString("action").trim().lowercase()
            if (action !in ACTIONS) return null
            fun coord(k: String): Int? = if (o.has(k)) o.optInt(k, -1).takeIf { it >= 0 }?.coerceAtMost(1000) else null
            fun str(k: String): String? = o.optString(k).trim().takeIf { it.isNotEmpty() }
            Step(
                action = action,
                label = str("label") ?: str("target"),
                x = coord("x"), y = coord("y"),
                text = str("text")?.take(500),
                direction = str("direction")?.lowercase(),
                say = (str("say") ?: str("reason"))?.take(300)
            )
        }.getOrNull()
    }

    private val TOUCH_HINTS = setOf(
        "tap", "click", "press", "edit", "video", "photo", "caption", "subtitle", "trim", "split",
        "export", "sticker", "stickers", "filter", "filters", "effect", "effects", "overlay", "music",
        "slow", "speed", "thumbnail", "cover", "project", "clip", "timeline",
        "banao", "banado", "lagao", "jodo", "hatao", "kaato", "chalao", "dikhao",
        "बनाओ", "जोड़ो", "लगाओ", "हटाओ", "काटो", "चलाओ", "दिखाओ"
    )

    /** Cheap pre-gate so plain questions never spend a vision call: a named app, a known touch verb
     *  phrase ([UiCommands]), or an edit-flavoured word in EN/HI/Hinglish. */
    fun looksLikeTouchTask(text: String): Boolean {
        if (UiCommands.isLocalActionable(text) || UiCommands.appMention(text) != null) return true
        val toks = UiCommands.normText(text).split(' ').filter { it.isNotEmpty() }
        return toks.any { it in TOUCH_HINTS }
    }

    private val QUESTION_WORDS = setOf(
        "what", "why", "how", "when", "where", "who", "which", "whose", "whom", "what's", "whats", "how's", "hows",
        "kya", "kyun", "kaise", "kaisa", "kaisi", "kab", "kahan", "kaun", "kitna", "kitni", "kitne", "kis",
        "क्या", "क्यों", "कैसे", "कैसा", "कैसी", "कब", "कहाँ", "कौन", "कितना", "कितनी", "कितने")
    private val DEICTIC_WORDS = setOf(
        "yeh", "ye", "this", "that", "screen", "button", "option", "dikh", "wale", "wala", "wali",
        "यह", "वह", "स्क्रीन", "बटन")
    private val DEICTIC_PHRASES = listOf("jo dikh", "on screen", "on the screen", "is wale", "us wale", "screen pe", "screen par")

    /**
     * True only for a likely pure information question: a question word among the first few tokens,
     * no action hints ([looksLikeTouchTask] false) and no reference to what is on the screen.
     * Conservative by design — when in doubt it returns false and the vision loop engages (it can
     * still simply answer with "reply"). Pure questions skip vision so the 1.5B chat / web-search
     * path handles them instead of spending a screen look.
     */
    fun looksLikePureQuestion(text: String): Boolean {
        val t = UiCommands.normText(text).trim()
        if (t.length < 3) return false
        val toks = t.split(' ').filter { it.isNotEmpty() }
        if (toks.take(4).none { it in QUESTION_WORDS }) return false
        if (looksLikeTouchTask(text)) return false
        if (toks.any { it in DEICTIC_WORDS }) return false
        if (DEICTIC_PHRASES.any { t.contains(it) }) return false
        return true
    }
}

/** Stage invoked by ControlPlane after rules and before the 1.5B model: see the screen, ask the cloud
 *  model (Gemini, user's API key) for the next touch, execute it locally. Null = not applicable/failed. */
fun interface VisionStage {
    suspend fun run(task: String, trace: RouterTrace?): FastResult?
}
