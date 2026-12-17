package com.localagent.data.repo

import androidx.room.withTransaction
import com.localagent.data.db.AgentDatabase
import com.localagent.data.entity.*
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.UUID

/** Single source of truth for the service, tool adapters and UI. */
class AgentRepository(private val db: AgentDatabase) {

    // Preferences
    suspend fun pref(scope: String, key: String) = db.preferences().get(scope, key)?.value
    suspend fun setPref(scope: String, key: String, value: String, source: PrefSource = PrefSource.USER, confidence: Float = 1f) =
        db.preferences().upsert(Preference(scope, key, value, source = source, confidence = confidence))
    fun observePrefs(scope: String): Flow<List<Preference>> = db.preferences().observeScope(scope)

    // Habits
    suspend fun habitsFor(trigger: TriggerType) = db.habits().enabledByTrigger(trigger)
    suspend fun habitSucceeded(id: Long, previousId: Long?) = db.withTransaction {
        db.habits().reinforce(id, 0.05f)
        if (previousId != null && db.habits().bumpEdge(previousId, id, EdgeRelation.FOLLOWED_BY) == 0)
            db.habits().upsertEdge(HabitEdge(previousId, id, EdgeRelation.FOLLOWED_BY))
        Unit
    }
    suspend fun likelyNext(afterHabitId: Long) = db.habits().likelyNext(afterHabitId)

    // Tasks
    suspend fun startTask(utterance: String, intent: String, params: String, actions: List<Pair<String, String?>>, habitId: Long? = null): String {
        val id = UUID.randomUUID().toString()
        val steps = actions.mapIndexed { i, (action, expected) -> TaskStep(id, i, action, expected) }
        db.tasks().createWithSteps(TaskRecord(id, utterance, intent, params, TaskStatus.RUNNING, habitId = habitId), steps)
        return id
    }
    suspend fun stepStarted(taskId: String, i: Int) {
        db.tasks().setStepStatus(taskId, i, TaskStatus.RUNNING, addAttempt = 1)
        db.tasks().setStatus(taskId, TaskStatus.RUNNING, i)
    }
    suspend fun stepVerified(taskId: String, i: Int) =
        db.tasks().setStepStatus(taskId, i, TaskStatus.SUCCEEDED, finishedAt = System.currentTimeMillis())
    suspend fun finishTask(taskId: String, ok: Boolean, step: Int, error: String? = null) =
        db.tasks().setStatus(taskId, if (ok) TaskStatus.SUCCEEDED else TaskStatus.FAILED, step, error, System.currentTimeMillis())
    suspend fun unfinishedTasks() = db.tasks().unfinished()
    /** Intermediate states (VERIFYING, RECOVERING) and CANCELLED, used by the Module D executor. */
    suspend fun markTask(taskId: String, status: TaskStatus, step: Int, error: String? = null) =
        db.tasks().setStatus(taskId, status, step, error,
            if (status in setOf(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED)) System.currentTimeMillis() else null)
    suspend fun stepFailed(taskId: String, i: Int) =
        db.tasks().setStepStatus(taskId, i, TaskStatus.FAILED, finishedAt = System.currentTimeMillis())

    // Verification + recovery
    suspend fun recordObservation(o: ScreenObservation) = db.observations().insert(o)
    suspend fun provenRemedies(blockerSignature: String) = db.recovery().provenRemedies(blockerSignature)
    suspend fun logRecovery(r: RecoveryLog) = db.recovery().insert(r)
    suspend fun logEgress(e: EgressLog) = db.egress().insert(e)
    fun observeEgress() = db.egress().observeRecent()
    suspend fun canRetry(taskId: String, step: Int, maxRetries: Int = 3) = db.recovery().attemptsFor(taskId, step) < maxRetries

    /** Retention: run daily from WorkManager. Keeps storage small on 4–6 GB devices. */
    suspend fun purge(observationDays: Int = 3, taskDays: Int = 30) {
        val now = System.currentTimeMillis(); val day = 86_400_000L
        val obsCut = now - observationDays * day
        db.observations().screenshotsBefore(obsCut).forEach { File(it).delete() }
        db.observations().purgeBefore(obsCut)
        db.tasks().purgeBefore(now - taskDays * day)
        db.egress().purgeBefore(now - 30 * day)
        db.habits().decay(0.98f, now - 7 * day)
    }
}
