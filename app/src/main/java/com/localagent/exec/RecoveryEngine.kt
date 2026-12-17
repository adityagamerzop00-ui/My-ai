package com.localagent.exec

import com.localagent.data.entity.BlockerType
import com.localagent.data.entity.RecoveryLog
import com.localagent.data.repo.AgentRepository
import com.localagent.intent.Step
import org.json.JSONObject

/**
 * Self-healing within safe bounds. Every attempt, success or failure, is written to Module A's recovery_logs,
 * and remedies that worked before for the same blocker signature are tried first.
 *
 * Safe bounds (hard rules):
 *  - never taps Allow/Grant on a permission screen, never confirms purchases, installs or deletes
 *  - only dismissive taps (Skip, Close, Not now, Cancel), BACK, waiting, or relaunching the target app
 *  - at most [AgentRepository.canRetry] attempts per step (3), then give up and tell the user
 */
class RecoveryEngine(private val repo: AgentRepository, private val a11y: AccessibilityAdapter, private val device: IntentAdapter) {

    sealed interface Verdict { object Retry : Verdict; data class GiveUp(val say: String) : Verdict }

    private val FORBIDDEN = Regex("(?i)\\b(allow|grant|install|buy|pay|purchase|delete|uninstall|accept|agree|subscribe|confirm)\\b")

    suspend fun recover(taskId: String, stepIndex: Int, step: Step, blocker: Blocker): Verdict {
        if (blocker.type == BlockerType.PERMISSION) {
            log(taskId, stepIndex, blocker, "ask_user", true)
            return Verdict.GiveUp("The app is asking for a permission. Please choose on screen, then ask me again.")
        }
        if (!repo.canRetry(taskId, stepIndex)) return Verdict.GiveUp("Something on screen kept blocking me, so I stopped.")

        val candidates = (repo.provenRemedies(blocker.signature).mapNotNull(::decode) + defaults(blocker, step)).distinct()
        for (remedy in candidates) {
            if (!repo.canRetry(taskId, stepIndex)) break
            if (!isSafe(remedy)) continue
            val ok = apply(remedy, step)
            log(taskId, stepIndex, blocker, encode(remedy), ok)
            if (ok) return Verdict.Retry
        }
        return Verdict.GiveUp("I couldn't get past what's on screen.")
    }

    /** Remedies as small typed values; stored in recovery_logs.remedy as JSON. */
    sealed interface Remedy {
        data class Tap(val target: String) : Remedy
        object Back : Remedy
        data class Wait(val ms: Long) : Remedy
        object Relaunch : Remedy
    }

    private fun defaults(b: Blocker, step: Step): List<Remedy> = buildList {
        b.dismissTarget?.let { add(Remedy.Tap(it)) }
        when (b.type) {
            BlockerType.AD -> { add(Remedy.Wait(5000)); add(Remedy.Back) }          // many ads unlock "Skip" after 5 s
            BlockerType.DIALOG -> add(Remedy.Back)
            BlockerType.LAYOUT_CHANGE, BlockerType.TIMEOUT -> { add(Remedy.Wait(1500)); if (step.kind == Step.Kind.INTENT) add(Remedy.Relaunch) }
            else -> add(Remedy.Back)
        }
    }

    private fun isSafe(r: Remedy) = r !is Remedy.Tap || !FORBIDDEN.containsMatchIn(r.target)

    private suspend fun apply(r: Remedy, step: Step): Boolean = when (r) {
        is Remedy.Tap -> a11y.run(Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "click", "text" to r.target, "contentDesc" to r.target), null)) is AdapterResult.Done
        Remedy.Back -> a11y.run(Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "global", "action" to "back"), null)) is AdapterResult.Done
        is Remedy.Wait -> { kotlinx.coroutines.delay(r.ms); true }
        Remedy.Relaunch -> device.run(step) is AdapterResult.Done
    }

    private suspend fun log(taskId: String, step: Int, b: Blocker, remedy: String, ok: Boolean) =
        repo.logRecovery(RecoveryLog(taskId = taskId, stepIndex = step, blockerType = b.type,
            blockerSignature = b.signature, remedy = remedy, succeeded = ok))

    private fun encode(r: Remedy) = JSONObject().apply {
        when (r) { is Remedy.Tap -> { put("r", "tap"); put("t", r.target) }; Remedy.Back -> put("r", "back")
                   is Remedy.Wait -> { put("r", "wait"); put("ms", r.ms) }; Remedy.Relaunch -> put("r", "relaunch") }
    }.toString()

    private fun decode(s: String): Remedy? = runCatching {
        val o = JSONObject(s)
        when (o.getString("r")) { "tap" -> Remedy.Tap(o.getString("t")); "back" -> Remedy.Back
                                  "wait" -> Remedy.Wait(o.getLong("ms")); "relaunch" -> Remedy.Relaunch; else -> null }
    }.getOrNull()
}
