package com.localagent.providers

import org.json.JSONObject

enum class Dialect { OPENAI, ANTHROPIC, GEMINI, OLLAMA, REST }

/**
 * One endpoint from providers.json. Header values are templates resolved at dispatch time:
 * "{{vault:openai_key}}" reads the secret vault, "{{model}}" the model name. Example:
 *
 *   {"id":"openai","dialect":"openai","baseUrl":"https://api.openai.com","model":"gpt-4o-mini",
 *    "headers":{"Authorization":"Bearer {{vault:openai_key}}"},"priority":10}
 *
 * REST dialect: "path", "method", "bodyTemplate" (with {{prompt}} / {{model}}, JSON-escaped) and
 * "responsePath" (JSONPath-style, e.g. "$.data.answer" or "choices[0].text"); "streamPath" for SSE deltas.
 */
data class Provider(
    val id: String,
    val dialect: Dialect,
    val baseUrl: String,
    val model: String = "",
    val headers: Map<String, String> = emptyMap(),
    val path: String? = null,
    val method: String = "POST",
    val bodyTemplate: String? = null,
    val responsePath: String? = null,
    val streamPath: String? = null,
    val priority: Int = 100,
    val enabled: Boolean = true,
    val timeoutMs: Long = 30_000,
    val maxTokens: Int = 512
) {
    companion object {
        fun decode(o: JSONObject): Provider? = runCatching {
            val h = o.optJSONObject("headers")
            Provider(
                id = o.getString("id"),
                dialect = Dialect.valueOf(o.optString("dialect", "rest").uppercase()),
                baseUrl = o.getString("baseUrl").trimEnd('/'),
                model = o.optString("model"),
                headers = h?.keys()?.asSequence()?.associateWith { h.getString(it) } ?: emptyMap(),
                path = o.optString("path").ifEmpty { null },
                method = o.optString("method", "POST").uppercase(),
                bodyTemplate = o.optString("bodyTemplate").ifEmpty { null },
                responsePath = o.optString("responsePath").ifEmpty { null },
                streamPath = o.optString("streamPath").ifEmpty { null },
                priority = o.optInt("priority", 100),
                enabled = o.optBoolean("enabled", true),
                timeoutMs = o.optLong("timeoutMs", 30_000),
                maxTokens = o.optInt("maxTokens", 512))
        }.getOrNull()
    }
}
