package com.localagent.providers

import com.localagent.intent.LlmEngine
import com.localagent.log.FridayLog

/**
 * Uses a configured cloud/LAN provider as the control plane's model when no local model is available (opt-in).
 * Remote models can't take a GBNF grammar, so the prompt asks for the same single-line JSON tool call and the
 * first {...} object is extracted; the validator rejects anything malformed.
 */
class ProviderLlmEngine(private val registry: ProviderRegistry) : LlmEngine {
    override val isLoaded = true
    override suspend fun load() {}
    override fun unload() {}

    override suspend fun complete(prompt: String, grammar: String, maxTokens: Int): String {
        val sys = "Answer with exactly one JSON object of the form {\"pick\":0,\"tool\":\"...\",\"args\":{...}} and nothing else."
        val r = registry.complete(prompt, sys)
        val text = r.getOrElse { FridayLog.w("PROV", "cloud LLM failed: ${it.message}"); return "" }.second
        return extractJson(text)
    }

    companion object {
        fun extractJson(s: String): String {
            val start = s.indexOf('{')
            if (start < 0) return ""
            var depth = 0; var inStr = false; var esc = false
            for (i in start until s.length) {
                val c = s[i]
                if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
                when (c) { '"' -> inStr = true; '{' -> depth++; '}' -> { depth--; if (depth == 0) return s.substring(start, i + 1) } }
            }
            return ""
        }
    }
}
