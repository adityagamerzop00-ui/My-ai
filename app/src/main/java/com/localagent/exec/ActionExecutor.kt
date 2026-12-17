package com.localagent.exec

import android.content.Context
import com.localagent.data.entity.TaskStatus
import com.localagent.data.repo.AgentRepository
import com.localagent.intent.ControlPlane
import com.localagent.intent.Decision
import com.localagent.intent.Step
import com.localagent.intent.toParamsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Module D entry point: Module C's validated plan in, verified device actions out.
 *
 * For each step: record start (A) -> adapter on its own thread -> verify against the Expectation
 * -> on mismatch: detect blocker -> RecoveryEngine (logs every attempt to A) -> retry or give up.
 * One task at a time (Mutex). Cancelling the caller (barge-in) cancels the task and marks it CANCELLED.
 */
class ActionExecutor(
    ctx: Context,
    private val repo: AgentRepository,
    research: suspend (String) -> String,
    runHabit: suspend (Long) -> Boolean,
    private val maxStepAttempts: Int = 3
) : ControlPlane.Executor {

    private val reader = ScreenReader()
    private val verifier = Verifier(reader)
    private val intents = IntentAdapter(ctx.applicationContext)
    private val a11y = AccessibilityAdapter()
    @Volatile private var spokenResult: String? = null
    private val internal = InternalAdapter(ctx.applicationContext, research, runHabit) { spokenResult = it }
    private val recovery = RecoveryEngine(repo, a11y, intents)
    private val oneAtATime = Mutex()

    override suspend fun run(decision: Decision, steps: List<Step>): ControlPlane.Outcome = oneAtATime.withLock {
        if (steps.isEmpty()) return ControlPlane.Outcome(true)
        spokenResult = null
        val taskId = repo.startTask(decision.transcript, decision.action::class.simpleName ?: "action",
            decision.action.toParamsJson(), steps.map(StepCodec::encode))
        var i = 0
        try {
            while (i < steps.size) {
                when (val r = runStep(taskId, i, steps[i])) {
                    is StepOutcome.Ok -> i++
                    is StepOutcome.Handoff -> {          // e.g. Wi-Fi panel opened: done from our side, the user finishes it
                        repo.finishTask(taskId, ok = true, step = i, error = r.say)
                        return ControlPlane.Outcome(true, r.say)
                    }
                    is StepOutcome.Stop -> {
                        repo.stepFailed(taskId, i); repo.finishTask(taskId, ok = false, step = i, error = r.say)
                        return ControlPlane.Outcome(false, r.say)
                    }
                }
            }
            repo.finishTask(taskId, ok = true, step = steps.size - 1)
            ControlPlane.Outcome(true, spokenResult)
        } catch (c: CancellationException) {
            withContext(NonCancellable) { repo.markTask(taskId, TaskStatus.CANCELLED, i, "interrupted by user") }
            throw c
        } catch (e: Exception) {
            withContext(NonCancellable) { repo.finishTask(taskId, ok = false, step = i, error = e.toString()) }
            ControlPlane.Outcome(false, "Something went wrong.")
        }
    }

    private sealed interface StepOutcome {
        object Ok : StepOutcome
        data class Handoff(val say: String) : StepOutcome
        data class Stop(val say: String) : StepOutcome
    }

    private suspend fun runStep(taskId: String, i: Int, step: Step): StepOutcome {
        repeat(maxStepAttempts) {
            repo.stepStarted(taskId, i)
            when (val res = adapterFor(step).run(step)) {
                is AdapterResult.Handoff -> { repo.stepVerified(taskId, i); return StepOutcome.Handoff(res.say) }
                is AdapterResult.NeedsUser -> return StepOutcome.Stop(res.say)
                is AdapterResult.Failed -> if (!res.retryable) return StepOutcome.Stop("I couldn't do that: ${res.reason}.")
                AdapterResult.Done -> {
                    repo.markTask(taskId, TaskStatus.VERIFYING, i)
                    val v = verifier.await(step.expect)
                    v.screen?.let { repo.recordObservation(reader.toObservation(it, taskId, i, v.ok)) }
                    if (v.ok) { repo.stepVerified(taskId, i); return StepOutcome.Ok }
                }
            }
            // Adapter failed (retryable) or the screen didn't match: find out why and try to heal.
            repo.markTask(taskId, TaskStatus.RECOVERING, i)
            val screen = reader.read()
            val blocker = BlockerDetector.detect(screen, step.expect?.packageName)
            when (val verdict = recovery.recover(taskId, i, step, blocker)) {
                RecoveryEngine.Verdict.Retry -> {
                    // The remedy may itself have completed the step (e.g. dismissing an ad reveals the target screen).
                    val exp = step.expect
                    if (exp != null && verifier.await(exp.copy(timeoutMs = 800)).ok) {
                        repo.stepVerified(taskId, i); return StepOutcome.Ok
                    }
                }
                is RecoveryEngine.Verdict.GiveUp -> return StepOutcome.Stop(verdict.say)
            }
        }
        return StepOutcome.Stop("That didn't work after a few tries.")
    }

    private fun adapterFor(s: Step): StepAdapter = when (s.kind) {
        Step.Kind.INTENT -> intents
        Step.Kind.ACCESSIBILITY -> a11y
        Step.Kind.INTERNAL -> internal
        Step.Kind.SPEAK -> object : StepAdapter { override suspend fun run(step: Step) = AdapterResult.Done }
    }

    /**
     * Call once when the service starts. Tasks cut off by process death are not replayed blindly
     * (a half-sent message could go twice): they are marked FAILED with a note the UI can surface.
     */
    suspend fun reconcileAfterRestart() {
        repo.unfinishedTasks().forEach { t ->
            repo.finishTask(t.task.id, ok = false, step = t.task.currentStep, error = "interrupted by app restart")
        }
    }
}
