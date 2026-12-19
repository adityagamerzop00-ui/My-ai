package com.localagent.skills

import com.localagent.exec.StepCodec
import com.localagent.intent.Step
import org.json.JSONArray
import org.json.JSONObject

/** A learned or bundled skill: how to do one task, with typed slots and checks before and after. */
data class Skill(
    val id: String,
    val name: String,
    val triggers: List<String>,
    val slots: List<SlotSpec> = emptyList(),
    val preconditions: List<Condition> = emptyList(),
    val steps: List<SkillStep>,
    val postconditions: List<Condition> = emptyList(),
    val version: Int = 1,
    val hlc: String = "",
    val source: String = "learned"
)

data class SlotSpec(val name: String, val type: SlotType = SlotType.TEXT, val required: Boolean = true, val default: String? = null)
enum class SlotType { TEXT, NUMBER, APP, CONTACT }

/** type: app_installed | foreground | text_visible; value may use {{slot}}. */
data class Condition(val type: String, val value: String)

sealed interface SkillStep {
    /** A typed tool call (same tools as the LLM), args may contain {{slot}} templates. */
    data class Tool(val tool: String, val args: Map<String, Any?>) : SkillStep
    /** A recorded executor step (intent / accessibility / internal), replayed with verification. */
    data class Raw(val step: Step) : SkillStep
}

object SkillCodec {
    fun decode(o: JSONObject): Skill? = runCatching {
        val id = o.getString("id")
        Skill(
            id = id,
            name = o.optString("name", id),
            triggers = strings(o.optJSONArray("triggers")).ifEmpty { listOf(o.optString("name", id)) },
            slots = objects(o.optJSONArray("slots")).map {
                SlotSpec(it.getString("name"), runCatching { SlotType.valueOf(it.optString("type", "text").uppercase()) }.getOrDefault(SlotType.TEXT),
                    it.optBoolean("required", true), it.optString("default").ifEmpty { null })
            },
            preconditions = conditions(o.optJSONArray("preconditions")),
            steps = objects(o.optJSONArray("steps")).map(::decodeStep),
            postconditions = conditions(o.optJSONArray("postconditions")),
            version = o.optInt("version", 1),
            hlc = o.optString("hlc"),
            source = o.optString("source", "learned"))
    }.getOrNull()

    fun encode(s: Skill): JSONObject = JSONObject().apply {
        put("id", s.id); put("name", s.name); put("version", s.version); put("hlc", s.hlc); put("source", s.source)
        put("triggers", JSONArray(s.triggers))
        put("slots", JSONArray(s.slots.map { sl ->
            JSONObject().put("name", sl.name).put("type", sl.type.name.lowercase()).put("required", sl.required).apply { sl.default?.let { put("default", it) } }
        }))
        put("preconditions", JSONArray(s.preconditions.map { JSONObject().put("type", it.type).put("value", it.value) }))
        put("steps", JSONArray(s.steps.map(::encodeStep)))
        put("postconditions", JSONArray(s.postconditions.map { JSONObject().put("type", it.type).put("value", it.value) }))
    }

    private fun decodeStep(o: JSONObject): SkillStep =
        if (o.has("tool")) SkillStep.Tool(o.getString("tool"), o.optJSONObject("args")?.let { a -> a.keys().asSequence().associateWith { a.get(it) } } ?: emptyMap())
        else SkillStep.Raw(StepCodec.decode(o.getJSONObject("action").toString(), o.optJSONObject("expect")?.toString()))

    private fun encodeStep(s: SkillStep): JSONObject = when (s) {
        is SkillStep.Tool -> JSONObject().put("tool", s.tool).put("args", JSONObject(s.args.filterValues { it != null }))
        is SkillStep.Raw -> {
            val (action, expect) = StepCodec.encode(s.step)
            JSONObject().put("action", JSONObject(action)).apply { expect?.let { put("expect", JSONObject(it)) } }
        }
    }

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    private fun conditions(a: JSONArray?) = objects(a).map { Condition(it.optString("type"), it.optString("value")) }

    /** "Morning News!" -> "morning-news" */
    fun slug(name: String) = name.lowercase().replace(Regex("[^a-z0-9\u0900-\u097f]+"), "-").trim('-').ifEmpty { "skill" }.take(40)
}

/**
 * Trigger phrases with slots: "play {song} on {app}" matches "play kesariya on spotify" -> {song=kesariya, app=spotify}.
 */
object TriggerMatcher {
    private val SLOT = Regex("\\{(\\w+)\\}")

    fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}{} ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun match(trigger: String, utterance: String): Map<String, String>? {
        val t = normalize(trigger); val u = normalize(utterance)
        if (t.isEmpty() || u.isEmpty()) return null
        val names = SLOT.findAll(t).map { it.groupValues[1] }.toList()
        if (names.isEmpty()) return if (t == u) emptyMap() else null
        val pattern = StringBuilder("^")
        var last = 0
        for (m in SLOT.findAll(t)) {
            pattern.append(Regex.escape(t.substring(last, m.range.first)))
            pattern.append("(.+?)")
            last = m.range.last + 1
        }
        pattern.append(Regex.escape(t.substring(last))).append("$")
        val mr = Regex(pattern.toString()).matchEntire(u) ?: return null
        return names.mapIndexed { i, n -> n to mr.groupValues[i + 1].trim() }.toMap()
    }

    /** Replace {{slot}} in a template value. */
    fun fill(value: Any?, slots: Map<String, String>): Any? = when (value) {
        is String -> Regex("\\{\\{(\\w+)\\}\\}").replace(value) { slots[it.groupValues[1]] ?: "" }
        else -> value
    }
}
