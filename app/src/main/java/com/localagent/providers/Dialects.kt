package com.localagent.providers

import org.json.JSONArray
import org.json.JSONObject

/** A ready-to-send request (headers still templated; resolved by the client at dispatch). */
data class WireRequest(val url: String, val method: String, val body: String?, val headers: Map<String, String>)

/** Request building and response/stream parsing for each provider dialect. Pure; no network. */
object Dialects {
    fun build(p: Provider, prompt: String, stream: Boolean, system: String? = null): WireRequest {
        val vars = mapOf("model" to p.model, "prompt" to prompt, "system" to (system ?: ""))
        return when (p.dialect) {
            Dialect.OPENAI -> WireRequest("${p.baseUrl}${p.path ?: "/v1/chat/completions"}", "POST",
                JSONObject().put("model", p.model).put("stream", stream).put("max_tokens", p.maxTokens)
                    .put("messages", messages(prompt, system)).toString(),
                mapOf("Content-Type" to "application/json") + p.headers)
            Dialect.ANTHROPIC -> WireRequest("${p.baseUrl}${p.path ?: "/v1/messages"}", "POST",
                JSONObject().put("model", p.model).put("max_tokens", p.maxTokens).put("stream", stream)
                    .apply { if (system != null) put("system", system) }
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt))).toString(),
                mapOf("Content-Type" to "application/json", "anthropic-version" to "2023-06-01") + p.headers)
            Dialect.GEMINI -> {
                val op = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
                WireRequest("${p.baseUrl}${p.path ?: "/v1beta/models/${p.model}:$op"}", "POST",
                    JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                        .apply { if (system != null) put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))) }
                        .put("generationConfig", JSONObject().put("maxOutputTokens", p.maxTokens)).toString(),
                    mapOf("Content-Type" to "application/json") + p.headers)
            }
            Dialect.OLLAMA -> WireRequest("${p.baseUrl}${p.path ?: "/api/chat"}", "POST",
                JSONObject().put("model", p.model).put("stream", stream).put("messages", messages(prompt, system)).toString(),
                mapOf("Content-Type" to "application/json") + p.headers)
            Dialect.REST -> WireRequest("${p.baseUrl}${p.path ?: ""}", p.method,
                p.bodyTemplate?.let { Templates.resolve(it, vars, { null }, jsonEscape = true) },
                (if (p.bodyTemplate != null) mapOf("Content-Type" to "application/json") else emptyMap()) + p.headers)
        }
    }

    /**
     * Vision variant (Gemini only): prompt text plus one inline image (the screen photo) as parts.
     * Other dialects fall back to the plain text build — callers pass the screen dump as text anyway.
     */
    fun buildVision(p: Provider, prompt: String, system: String?, imageBase64: String, mimeType: String = "image/png"): WireRequest {
        if (p.dialect != Dialect.GEMINI) return build(p, prompt, stream = false, system = system)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", mimeType).put("data", imageBase64)))
        return WireRequest("${p.baseUrl}${p.path ?: "/v1beta/models/${p.model}:generateContent"}", "POST",
            JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .apply { if (system != null) put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))) }
                .put("generationConfig", JSONObject().put("maxOutputTokens", p.maxTokens)).toString(),
            mapOf("Content-Type" to "application/json") + p.headers)
    }

    /** Full (non-streaming) response -> text. */
    fun parse(p: Provider, body: String): String? = JsonPath.read(body, p.responsePath ?: when (p.dialect) {
        Dialect.OPENAI -> "choices[0].message.content"
        Dialect.ANTHROPIC -> "content[0].text"
        Dialect.GEMINI -> "candidates[0].content.parts[0].text"
        Dialect.OLLAMA -> "message.content"
        Dialect.REST -> "$"
    })

    /**
     * One streamed line -> text delta (null if none), or [DONE] when the stream says it's finished.
     * SSE for OpenAI / Anthropic / Gemini / REST ("data: {...}"), NDJSON for Ollama.
     */
    fun delta(p: Provider, line: String): String? {
        val l = line.trim()
        if (l.isEmpty() || l.startsWith(":") || l.startsWith("event:")) return null
        val data = if (p.dialect == Dialect.OLLAMA) l else if (l.startsWith("data:")) l.removePrefix("data:").trim() else return null
        if (data == "[DONE]") return DONE
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        p.streamPath?.let { return JsonPath.read(o, it) }
        return when (p.dialect) {
            Dialect.OPENAI -> JsonPath.read(o, "choices[0].delta.content")
            Dialect.ANTHROPIC -> if (o.optString("type") == "message_stop") DONE
                else if (o.optString("type") == "content_block_delta") JsonPath.read(o, "delta.text") else null
            Dialect.GEMINI -> JsonPath.read(o, "candidates[0].content.parts[0].text")
            Dialect.OLLAMA -> if (o.optBoolean("done")) (JsonPath.read(o, "message.content")?.takeIf { it.isNotEmpty() } ?: DONE)
                else JsonPath.read(o, "message.content")
            Dialect.REST -> p.responsePath?.let { JsonPath.read(o, it) }
        }
    }

    const val DONE = "\u0000[DONE]"

    private fun messages(prompt: String, system: String?) = JSONArray().apply {
        if (system != null) put(JSONObject().put("role", "system").put("content", system))
        put(JSONObject().put("role", "user").put("content", prompt))
    }
}
