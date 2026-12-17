package com.localagent.intent

/**
 * Compact prompt (~350 tokens) so prefill stays under ~1 s on mid-range phones.
 * The static part (rules + tools) is constant, so llama.cpp can reuse its KV cache across turns;
 * only the context and transcript lines change.
 */
class PromptBuilder(tools: List<ToolSpec> = Tools.ALL) {
    private val static: String = buildString {
        appendLine("<|im_start|>system")
        appendLine("You map a voice command to exactly one tool call in JSON. Rules:")
        appendLine("- The transcripts are speech-recognition guesses, best first. Set \"pick\" to the one that makes sense.")
        appendLine("- Use only the user's words and the context. Never invent contacts, numbers or message text.")
        appendLine("- If a required detail is missing, use clarify. If no device action is needed, use reply (one short sentence).")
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
        val timeOfDay: String? = null,
        val pendingClarify: String? = null,      // the question we asked last turn, if any
        val prefs: Map<String, String> = emptyMap(), // e.g. "music_app" -> "spotify", from Module A
        val hindi: Boolean = false                 // the user spoke Hindi: reply/clarify text in Hindi
    )

    fun build(c: Ctx): String = buildString {
        append(static)
        append("<|im_start|>user\n")
        if (c.foregroundApp != null) appendLine("Screen: ${c.foregroundApp}")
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
