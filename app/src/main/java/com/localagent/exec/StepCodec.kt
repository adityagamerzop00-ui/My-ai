package com.localagent.exec

import com.localagent.intent.Expectation
import com.localagent.intent.Step
import org.json.JSONObject

/** Step <-> JSON for Module A's task_steps table, so an interrupted task can be inspected or resumed. */
object StepCodec {
    fun encode(s: Step): Pair<String, String?> =
        JSONObject().put("kind", s.kind.name).put("payload", JSONObject(s.payload.filterValues { it != null })).toString() to
        s.expect?.let { JSONObject().put("pkg", it.packageName).put("text", it.textVisible).put("timeout", it.timeoutMs).toString() }

    fun decode(action: String, expected: String?): Step {
        val o = JSONObject(action); val p = o.getJSONObject("payload")
        val e = expected?.let { JSONObject(it) }
        return Step(Step.Kind.valueOf(o.getString("kind")), p.keys().asSequence().associateWith { p.get(it) },
            e?.let { Expectation(it.optString("pkg").ifEmpty { null }, it.optString("text").ifEmpty { null }, it.optLong("timeout", 4000)) })
    }
}
