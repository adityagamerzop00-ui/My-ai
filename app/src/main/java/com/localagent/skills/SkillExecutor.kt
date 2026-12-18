package com.localagent.skills

import android.content.Context
import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.ScreenReader
import com.localagent.intent.Action
import com.localagent.intent.ControlPlane
import com.localagent.intent.Decision
import com.localagent.intent.Planner
import com.localagent.intent.Step
import com.localagent.intent.Validator
import com.localagent.log.FridayLog
import com.localagent.security.ConfirmationGate

/**
 * Runs a skill: fill slots -> check preconditions -> expand tool steps through the validator and planner ->
 * run everything through the normal executor (verification + recovery) -> check postconditions.
 * Destructive steps make the run wait for the ConfirmationGate (see [needsApproval]).
 */
class SkillExecutor(
    private val ctx: Context,
    private val validator: Validator,
    private val executor: ControlPlane.Executor
) {
    sealed interface Result {
        data class Done(val say: String?) : Result
        data class Failed(val say: String) : Result
    }

    private val reader = ScreenReader()

    /** Which gate kind (if any) the skill's steps need; null = nothing destructive. */
    fun needsApproval(skill: Skill): ConfirmationGate.Kind? = skill.steps.firstNotNullOfOrNull { s ->
        when (s) {
            is SkillStep.Tool -> when (s.tool) {
                "send_message" -> ConfirmationGate.Kind.SEND
                "call" -> ConfirmationGate.Kind.CALL
                else -> null
            }
            is SkillStep.Raw -> if (s.step.kind == Step.Kind.ACCESSIBILITY)
                ConfirmationGate.classifyLabel((s.step.payload["text"] ?: s.step.payload["contentDesc"]) as? String) else null
        }
    }

    suspend fun run(skill: Skill, rawSlots: Map<String, String>, transcript: String, approved: Boolean): Result {
        val slots = rawSlots.toMutableMap()
        for (spec in skill.slots) if (slots[spec.name].isNullOrBlank()) {
            if (spec.default != null) slots[spec.name] = spec.default
            else if (spec.required) return Result.Failed("I need the ${spec.name} for ${skill.name}.")
        }
        for (c in skill.preconditions) if (!check(c, slots)) {
            FridayLog.w("SKILL", "${skill.id}: precondition failed ${c.type}=${c.value}")
            return Result.Failed("I can't run ${skill.name} right now: ${describe(c)}.")
        }
        val steps = ArrayList<Step>()
        val replies = ArrayList<String>()
        for (s in skill.steps) when (s) {
            is SkillStep.Tool -> {
                val args = s.args.mapValues { (_, v) -> TriggerMatcher.fill(v, slots) }
                when (val a = validator.toAction(Validator.Raw(0, s.tool, args))) {
                    is Action.Clarify -> return Result.Failed(a.question)
                    is Action.Unsupported -> return Result.Failed("A step of ${skill.name} isn't supported (${a.reason}).")
                    is Action.Reply -> replies += a.text
                    else -> steps += Planner.plan(a)
                }
            }
            is SkillStep.Raw -> steps += s.step.copy(payload = s.step.payload.mapValues { (_, v) -> TriggerMatcher.fill(v, slots) })
        }
        FridayLog.i("SKILL", "run ${skill.id}: ${steps.size} step(s), slots=$slots, approved=$approved")
        val decision = Decision(Action.RunSkill(skill.id, skill.name), transcript,
            if (approved) Decision.Source.CONFIRMATION else Decision.Source.RULE, 0)
        val out = executor.run(decision, steps)
        if (!out.ok) return Result.Failed(out.say ?: "${skill.name} didn't work.")
        for (c in skill.postconditions) if (!check(c, slots)) {
            FridayLog.w("SKILL", "${skill.id}: postcondition failed ${c.type}=${c.value}")
            return Result.Failed("${skill.name} ran, but I couldn't confirm it worked.")
        }
        return Result.Done(out.say ?: replies.joinToString(" ").ifBlank { null })
    }

    private suspend fun check(c: Condition, slots: Map<String, String>): Boolean {
        val v = (TriggerMatcher.fill(c.value, slots) as String).trim()
        return when (c.type) {
            "app_installed" -> runCatching { ctx.packageManager.getLaunchIntentForPackage(v) != null }.getOrDefault(false)
            "foreground" -> AgentAccessibilityService.foreground.value == v
            "text_visible" -> reader.read()?.has(v) == true
            "" -> true
            else -> { FridayLog.w("SKILL", "unknown condition ${c.type}, ignored"); true }
        }
    }

    private fun describe(c: Condition) = when (c.type) {
        "app_installed" -> "${c.value} isn't installed"
        "foreground" -> "${c.value} isn't open"
        "text_visible" -> "\"${c.value}\" isn't on screen"
        else -> c.type
    }
}
