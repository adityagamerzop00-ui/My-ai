package com.localagent.intent

/**
 * Compact prompt (~1,000 tokens incl. the app map) so prefill stays under ~1 s on mid-range phones.
 * The static part (rules + tools) is constant, so llama.cpp can reuse its KV cache across turns;
 * only the context and transcript lines change.
 */
class PromptBuilder(tools: List<ToolSpec> = Tools.ALL) {
    private val static: String = buildString {
        appendLine("<|im_start|>system")
        appendLine("You map a voice command to exactly one tool call in JSON. Rules:")
        appendLine("- The transcripts are speech-recognition guesses, best first. Set \"pick\" to the one that makes sense.")
        appendLine("- Use only the user's words and the context. Never invent contacts, numbers or message text.")
        appendLine("- First decide: does the user explicitly ask for a device action (open an app, call, message, alarm, settings...)? Only then pick that tool.")
        appendLine("- If no tool is required by the explicit request (greetings, chat, questions, opinions), do not call any device tool: use reply with a short, natural conversational answer.")
        appendLine("- If a device action is asked but a required detail is missing, use clarify.")
        appendLine("- App map (phrase -> Android package): " + AppCatalog.promptJson())
        appendLine("- Before web_search or any fallback, check the App map. If the user names or implies an app there (\"timer\"/\"alarm\" -> clock), use open_app with its package name, or search_media with that app. Use web_search only for information, never to open an app.")
        appendLine("- Video editing and other in-app steps are device actions done by physical touches in the foreground app: use open_app for the editor (e.g. CapCut), then ui_action taps (\"New project\", \"Text\", \"Export\"...). Never reply with how-to editing instructions, and never use web_search, when the user asked you to do it. You are Friday (package com.localagent), already running: never open_app yourself or the app named friday; open_app takes an app name from the App map, and if the user asks to edit a video with no resolvable editor, open CapCut.")
        appendLine("- Commands may be English, Hindi (Devanagari) or Hinglish (Roman Hindi, e.g. \"capcut mein text add karo\"). Treat all three the same and keep the full request: an explicit device action must become its tool call, not a conversational reply.")
        appendLine("- If a visible-screen list is given below, choose ui_action tap labels exactly as they appear there, and prefer the tool that matches what is actually on screen.")
        appendLine("Tools:")
        tools.forEach { t ->
            val ps = t.params.joinToString(", ") { p -> p.name + (if (p.required) "" else "?") + typeHint(p.type) }
            appendLine("${t.name}($ps): ${t.description}")
        }
        append("<|im_end|>\n")
    }

    data class Ctx(
        val transcripts: List<String>,
        val foregroundApp: String? = null,
        val screenSummary: String? = null,       // visible on-screen labels/content (local model only), null when screen control is off
        val timeOfDay: String? = null,
        val pendingClarify: String? = null,      // the question we asked last turn, if any
        val prefs: Map<String, String> = emptyMap(), // e.g. "music_app" -> "spotify", from Module A
        val hindi: Boolean = false                 // the user spoke Hindi: reply/clarify text in Hindi
    )

    fun build(c: Ctx): String = buildString {
        append(static)
        append("<|im_start|>user\n")
        if (c.foregroundApp != null) appendLine("Screen: ${c.foregroundApp}")
        if (!c.screenSummary.isNullOrBlank()) appendLine("Visible on screen:\n" + c.screenSummary!!.take(1200))
        if (c.timeOfDay != null) appendLine("Time: ${c.timeOfDay}")
        if (c.prefs.isNotEmpty()) appendLine("Prefs: " + c.prefs.entries.joinToString("; ") { "${it.key}=${it.value}" })
        if (c.pendingClarify != null) appendLine("You asked: ${c.pendingClarify}")
        // Kept out of the static part so the cached system prompt is reused for both languages.
        if (c.hindi) appendLine("The user spoke Hindi. Write any reply or clarify text in Hindi, in Devanagari script. Keep app and contact names as in the context.")
        c.transcripts.forEachIndexed { i, t -> appendLine("$i: $t") }
        append("<|im_end|>\n<|im_start|>assistant\n")
    }

    private fun typeHint(t: ParamType) = when (t) {
        ParamType.Str -> ""
        is ParamType.IntRange -> ":int"
        ParamType.Bool -> ":bool"
        is ParamType.Enum -> ":" + t.values.joinToString("|")
    }
}
