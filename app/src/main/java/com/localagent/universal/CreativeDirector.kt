package com.localagent.universal

import com.localagent.providers.Dialect
import com.localagent.providers.ProviderRegistry
import org.json.JSONArray
import org.json.JSONObject

fun interface CreativeGeneration { suspend fun generate(command: String, durationSeconds: Int, language: String): JSONObject }

/** Uses the repository's vault-backed configured Gemini provider only. No credentials are embedded here. */
class GeminiCreativeDirector(private val providers: ProviderRegistry, private val maxAttempts: Int = 2) : CreativeGeneration {
    init { require(maxAttempts in 1..3) }
    override suspend fun generate(command: String, durationSeconds: Int, language: String): JSONObject {
        require(command.isNotBlank() && command.length <= 1000)
        require(durationSeconds in 180..300)
        val schema = "Return ONLY JSON: {\"title\":string,\"concept\":string,\"language\":string,\"durationSeconds\":integer,\"characters\":[{\"id\":string,\"name\":string,\"species\":string,\"description\":string,\"personality\":string}],\"environments\":[{\"id\":string,\"description\":string}],\"scenes\":[{\"id\":string,\"startSeconds\":integer,\"endSeconds\":integer,\"description\":string,\"dialogue\":[string],\"narration\":string,\"camera\":string,\"action\":string,\"soundEffect\":string,\"musicMood\":string,\"continuity\":string}]}. Original age-appropriate fiction. No code. Use scene intervals contiguous from 0 to durationSeconds. Camera must be one of static, wide, medium, close_up, pan, zoom, tracking, dolly. Action must be one of idle, walk, run, jump, turn, blink, talk, look_around, happy, sad, surprised, follow_path. Keep scene descriptions concise."
        var correction: String? = null
        var last: Throwable? = null
        repeat(maxAttempts) {
            val prompt = buildString {
                append("Create an original animated story plan. User request: ").append(command)
                append("\nLanguage: ").append(language).append("\nTarget duration: ").append(durationSeconds).append(" seconds.")
                if (correction != null) append("\nCorrect the previous response: ").append(correction!!.take(600))
            }
            val response = providers.completeForDialects(prompt, schema, setOf(Dialect.GEMINI))
            val raw = response.getOrElse { throw IllegalStateException("Gemini provider unavailable: ${it.message}") }.second
            try { return validate(JSONObject(com.localagent.providers.ProviderLlmEngine.extractJson(raw)), durationSeconds, language) }
            catch (e: Exception) { last = e; correction = e.message ?: "invalid structured response" }
        }
        throw IllegalArgumentException("Gemini creative response failed validation after $maxAttempts attempts: ${last?.message}", last)
    }

    internal fun validate(plan: JSONObject, duration: Int, language: String): JSONObject {
        require(plan.optString("title").isNotBlank()) { "missing title" }
        require(plan.optString("concept").isNotBlank()) { "missing concept" }
        val characters = plan.optJSONArray("characters") ?: JSONArray()
        val scenes = plan.optJSONArray("scenes") ?: JSONArray()
        require(characters.length() > 0 && scenes.length() in 1..60) { "characters/scenes count invalid" }
        val charIds = mutableSetOf<String>()
        for (i in 0 until characters.length()) {
            val c = characters.getJSONObject(i)
            require(c.optString("id").isNotBlank() && c.optString("name").isNotBlank() && c.optString("species").isNotBlank()) { "invalid character $i" }
            require(charIds.add(c.getString("id"))) { "duplicate character id" }
        }
        var cursor = 0
        for (i in 0 until scenes.length()) {
            val s = scenes.getJSONObject(i)
            require(s.optString("id").isNotBlank() && s.optString("description").isNotBlank()) { "invalid scene $i" }
            require(s.optInt("startSeconds", -1) == cursor) { "scene $i is not contiguous" }
            val end = s.optInt("endSeconds", -1)
            require(end > cursor && end <= duration) { "scene $i timing invalid" }
            val action = s.optString("action").lowercase()
            val camera = s.optString("camera").lowercase()
            require(action in setOf("idle", "walk", "run", "jump", "turn", "blink", "talk", "look_around", "happy", "sad", "surprised", "follow_path")) { "unsupported action in scene $i" }
            require(camera in setOf("static", "wide", "medium", "close_up", "pan", "zoom", "tracking", "dolly")) { "unsupported camera in scene $i" }
            cursor = end
        }
        require(cursor == duration) { "scene timeline must end at requested duration" }
        plan.put("schemaVersion", 1).put("durationSeconds", duration).put("language", language)
        return plan
    }
}
