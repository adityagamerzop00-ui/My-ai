package com.localagent.routing

import org.json.JSONObject

/** One parsed command from the stage-1 intent parser (Qwen2.5-0.5B-Instruct). Pure Kotlin, unit-tested. */
data class ParsedIntent(
    val action: String,
    val params: Map<String, Any?>,
    val route: String,
    val negated: Boolean,
    val confidence: Double
) {
    val isUnknown get() = action == IntentParser.UNKNOWN || confidence < IntentParser.MIN_CONFIDENCE

    companion object { val UNKNOWN = ParsedIntent(IntentParser.UNKNOWN, emptyMap(), "local", false, 0.0) }
}

object IntentParser {
    const val UNKNOWN = "unknown"
    const val MIN_CONFIDENCE = 0.5
    val ACTIONS = setOf("launch_app", "close_app", "media_control", "call", "message", "setting", "ui_action", "query_gemini", UNKNOWN)
    val ROUTES = setOf("local", "cloud_gemini")

    const val SYSTEM_PROMPT = """You are Friday's intent parser. Read the user's command (English, Hindi or Hinglish) and output one JSON object only, no other text.
Rules:
1. Check negatives first (don't, mat, band mat karo, stay, rehne do). If present, never output a close, remove or delete action.
2. Pick one action: launch_app, close_app, media_control, call, message, setting, ui_action, query_gemini, unknown.
3. Use route "local" for phone actions. Use route "cloud_gemini" only for questions needing reasoning or web data. Video editing and in-app steps (CapCut etc.) are always local ui_action or launch_app, never cloud_gemini.
4. If unsure, use action "unknown" and confidence below 0.5. Never guess an app name. But if a known app name or a clear on-screen target is present, use confidence 0.7 or higher, in any language.
5. Keep the user's app name in params.app and the exact on-screen label to tap in params.text.
Format:
{"action": "", "params": {}, "route": "local", "negated": false, "confidence": 0.0}
Example:
User: YouTube band mat karo, volume badhao
{"action": "media_control", "params": {"app": "YouTube", "command": "volume_up"}, "route": "local", "negated": true, "confidence": 0.9}
User: CapCut mein text add karo aur export karo
{"action": "ui_action", "params": {"app": "CapCut", "command": "add_text", "text": "Text"}, "route": "local", "negated": false, "confidence": 0.9}
User: कैपकट खोलो
{"action": "launch_app", "params": {"app": "CapCut"}, "route": "local", "negated": false, "confidence": 0.9}
User: water cycle samjhao
{"action": "query_gemini", "params": {"query": "water cycle samjhao"}, "route": "cloud_gemini", "negated": false, "confidence": 0.9}"""

    /** GBNF for llama.cpp: exactly the format above, flat string/number/bool params. */
    val GRAMMAR: String = """
root   ::= "{" ws "\"action\":" ws action "," ws "\"params\":" ws params "," ws "\"route\":" ws route "," ws "\"negated\":" ws bool "," ws "\"confidence\":" ws num ws "}"
action ::= "\"launch_app\"" | "\"close_app\"" | "\"media_control\"" | "\"call\"" | "\"message\"" | "\"setting\"" | "\"ui_action\"" | "\"query_gemini\"" | "\"unknown\""
route  ::= "\"local\"" | "\"cloud_gemini\""
params ::= "{" ws ( kv ( "," ws kv )* )? "}"
kv     ::= str ws ":" ws ( str | num | bool ) ws
str    ::= "\"" [^"\\]* "\""
num    ::= "-"? [0-9]+ ( "." [0-9]+ )?
bool   ::= "true" | "false"
ws     ::= [ ]?
""".trim()

    /** Qwen chat template; the system part is constant so llama.cpp can keep it in the KV cache. */
    fun prompt(command: String): String =
        "<|im_start|>system\n$SYSTEM_PROMPT<|im_end|>\n<|im_start|>user\n${command.trim().take(300)}<|im_end|>\n<|im_start|>assistant\n"

    /** Parses the first JSON object in [raw]. Anything malformed becomes [ParsedIntent.UNKNOWN]. */
    fun parse(raw: String?): ParsedIntent {
        val json = firstObject(raw ?: return ParsedIntent.UNKNOWN) ?: return ParsedIntent.UNKNOWN
        return runCatching {
            val o = JSONObject(json)
            val action = o.optString("action").trim().lowercase()
            if (action !in ACTIONS) return ParsedIntent.UNKNOWN
            val p = o.optJSONObject("params")
            val params = LinkedHashMap<String, Any?>()
            p?.keys()?.forEach { k -> params[k] = p.opt(k).takeUnless { it == JSONObject.NULL } }
            val route = o.optString("route", "local").trim().lowercase().let { if (it in ROUTES) it else "local" }
            val conf = o.optDouble("confidence", 0.0).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }
            ParsedIntent(action, params, route, o.optBoolean("negated", false), conf)
        }.getOrDefault(ParsedIntent.UNKNOWN)
    }

    /** Brace-matched first {...}, aware of strings and escapes. */
    internal fun firstObject(s: String): String? {
        val start = s.indexOf('{'); if (start < 0) return null
        var depth = 0; var inStr = false; var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
        }
        return null
    }
}

/**
 * Deterministic negation check (English, Hindi, Hinglish). Prompts can't enforce safety, so this runs on every
 * parser result: when the user's words are negated, close / remove / delete actions are blocked whatever the model said.
 */
object NegationGuard {
    private val PATTERNS = listOf(
        // English
        "\\bdon'?t\\b", "\\bdo not\\b", "\\bnever\\b", "\\bnot\\b", "\\bstay\\b", "\\bkeep\\b", "\\bleave it\\b", "\\blet it\\b",
        // Hinglish (romanised)
        "\\bmat\\b", "\\bmatt\\b", "\\bna karo\\b", "\\bnaa karo\\b", "\\bnahi\\b", "\\bnahin\\b", "\\bnhi\\b",
        "\\brehne do\\b", "\\brahne do\\b", "\\brehne de\\b", "\\brahne de\\b", "\\bmat karo\\b", "\\bband mat\\b",
        // Devanagari (no \b: it doesn't work for Indic letters)
        "मत", "नहीं", "नही", "रहने दो", "रहने दे", "ना करो"
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val DESTRUCTIVE = Regex("(?i)close|remove|delete|uninstall|clear|erase|wipe|kill|force.?stop|band|बंद|हटा|डिलीट|मिटा")

    fun isNegated(text: String): Boolean = PATTERNS.any { it.containsMatchIn(text.replace('’', '\'')) }

    /** True for close/remove/delete style actions (including a ui_action or media_control whose command is one). */
    fun isDestructive(action: String, params: Map<String, Any?>): Boolean {
        if (action == "close_app") return true
        val words = listOfNotNull(params["command"], params["action"], params["op"]).joinToString(" ") { it.toString() }
        return words.isNotEmpty() && DESTRUCTIVE.containsMatchIn(words)
    }

    /** True when [intent] must not run because the user's own words say not to. */
    fun blocks(text: String, intent: ParsedIntent): Boolean =
        isDestructive(intent.action, intent.params) && (intent.negated || isNegated(text))
}

/** Only instruct-tuned GGUFs are loaded (base models ignore the format and ramble). */
object ModelGuard {
    fun isInstruct(fileName: String): Boolean = fileName.contains("instruct", ignoreCase = true)
}
