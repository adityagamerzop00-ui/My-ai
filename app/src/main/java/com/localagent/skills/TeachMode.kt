package com.localagent.skills

import com.localagent.intent.Step
import com.localagent.log.FridayLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Teach mode: while on, every step Friday runs successfully and every tap / text entry / app switch the user
 * makes (seen by the accessibility service) is recorded. "Save skill as <name>" turns the recording into a skill.
 */
object TeachMode {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active
    private val steps = ArrayList<SkillStep>()
    private var lastPackage: String? = null

    @Synchronized fun start() { steps.clear(); lastPackage = null; _active.value = true; FridayLog.i("TEACH", "recording started") }
    @Synchronized fun cancel() { steps.clear(); _active.value = false; FridayLog.i("TEACH", "recording cancelled") }
    @Synchronized fun size() = steps.size

    /** Friday's own successful run. */
    @Synchronized fun recordExecuted(executed: List<Step>) {
        if (!_active.value) return
        executed.filter { it.kind != Step.Kind.SPEAK }.forEach { add(SkillStep.Raw(it)) }
    }

    /** The user switched app. */
    @Synchronized fun recordAppSwitch(pkg: String, ownPackage: String) {
        if (!_active.value || pkg == lastPackage || pkg == ownPackage || pkg == "com.android.systemui") return
        lastPackage = pkg
        add(SkillStep.Raw(Step(Step.Kind.INTENT, mapOf("action" to "launch", "package" to pkg), com.localagent.intent.Expectation(pkg))))
    }

    /** The user tapped a view. */
    @Synchronized fun recordClick(viewId: String?, text: String?, desc: String?) {
        if (!_active.value) return
        val p = buildMap<String, Any?> {
            put("op", "click")
            viewId?.takeIf { it.isNotBlank() }?.let { put("viewId", it) }
            text?.takeIf { it.isNotBlank() }?.let { put("text", it.take(60)) }
            desc?.takeIf { it.isNotBlank() }?.let { put("contentDesc", it.take(60)) }
        }
        if (p.size > 1) add(SkillStep.Raw(Step(Step.Kind.ACCESSIBILITY, p, null)))
    }

    /** The user typed into a field: keep only the final text per field. */
    @Synchronized fun recordText(viewId: String?, hint: String?, value: String) {
        if (!_active.value || value.isBlank()) return
        val p = buildMap<String, Any?> {
            put("op", "set_text"); put("value", value)
            viewId?.takeIf { it.isNotBlank() }?.let { put("viewId", it) }
            hint?.takeIf { it.isNotBlank() }?.let { put("text", it) }
        }
        val prev = steps.lastOrNull()
        if (prev is SkillStep.Raw && prev.step.payload["op"] == "set_text" && prev.step.payload["viewId"] == p["viewId"]) steps.removeAt(steps.size - 1)
        add(SkillStep.Raw(Step(Step.Kind.ACCESSIBILITY, p, null)))
    }

    private fun add(s: SkillStep) {
        if (steps.size >= 40) return
        if (steps.lastOrNull() == s) return
        steps += s
    }

    /** Stop recording and build the skill (null if nothing was recorded). */
    @Synchronized fun finish(name: String, hlc: String): Skill? {
        _active.value = false
        if (steps.isEmpty()) { FridayLog.w("TEACH", "nothing recorded"); return null }
        val clean = name.trim().ifEmpty { "my skill" }
        val skill = Skill(id = SkillCodec.slug(clean), name = clean,
            triggers = listOf(clean, "run $clean", "do $clean"), steps = steps.toList(), hlc = hlc, source = "learned")
        FridayLog.i("TEACH", "saved \"$clean\" with ${steps.size} step(s)")
        steps.clear()
        return skill
    }
}
