package com.localagent.data.dao

import androidx.room.*
import com.localagent.data.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface PreferenceDao {
    @Upsert suspend fun upsert(p: Preference)
    @Query("SELECT * FROM preferences WHERE scope = :scope AND `key` = :key")
    suspend fun get(scope: String, key: String): Preference?
    @Query("SELECT * FROM preferences WHERE scope = :scope")
    fun observeScope(scope: String): Flow<List<Preference>>
    @Query("DELETE FROM preferences WHERE scope = :scope AND `key` = :key")
    suspend fun delete(scope: String, key: String)
}

@Dao
interface HabitDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(h: Habit): Long
    @Update suspend fun update(h: Habit)
    @Query("SELECT * FROM habits WHERE enabled = 1 AND triggerType = :type ORDER BY strength DESC")
    suspend fun enabledByTrigger(type: TriggerType): List<Habit>
    @Query("SELECT * FROM habits ORDER BY strength DESC") fun observeAll(): Flow<List<Habit>>
    @Query("UPDATE habits SET strength = MIN(1.0, strength + :delta), lastFiredAt = :now WHERE id = :id")
    suspend fun reinforce(id: Long, delta: Float, now: Long = System.currentTimeMillis())
    /** Call daily from a worker: habits not fired in a while fade. */
    @Query("UPDATE habits SET strength = MAX(0.0, strength * :factor) WHERE lastFiredAt IS NULL OR lastFiredAt < :before")
    suspend fun decay(factor: Float, before: Long)

    @Upsert suspend fun upsertEdge(e: HabitEdge)
    @Query("UPDATE habit_edges SET observations = observations + 1, weight = MIN(1.0, weight + :delta) WHERE fromId = :from AND toId = :to AND relation = :rel")
    suspend fun bumpEdge(from: Long, to: Long, rel: EdgeRelation, delta: Float = 0.05f): Int
    @Query("""SELECT h.* FROM habits h JOIN habit_edges e ON e.toId = h.id
              WHERE e.fromId = :fromId AND e.relation = 'FOLLOWED_BY' AND h.enabled = 1
              ORDER BY e.weight DESC LIMIT :limit""")
    suspend fun likelyNext(fromId: Long, limit: Int = 3): List<Habit>
}

@Dao
abstract class TaskDao {
    @Insert abstract suspend fun insertTask(t: TaskRecord)
    @Insert abstract suspend fun insertSteps(steps: List<TaskStep>)
    @Transaction open suspend fun createWithSteps(t: TaskRecord, steps: List<TaskStep>) {
        insertTask(t.copy(totalSteps = steps.size)); insertSteps(steps)
    }
    @Query("UPDATE tasks SET status = :status, currentStep = :step, error = :error, finishedAt = :finishedAt WHERE id = :id")
    abstract suspend fun setStatus(id: String, status: TaskStatus, step: Int, error: String? = null, finishedAt: Long? = null)
    @Query("UPDATE task_steps SET status = :status, attempts = attempts + :addAttempt, startedAt = COALESCE(startedAt, :now), finishedAt = :finishedAt WHERE taskId = :taskId AND `index` = :index")
    abstract suspend fun setStepStatus(taskId: String, index: Int, status: TaskStatus, addAttempt: Int = 0, now: Long = System.currentTimeMillis(), finishedAt: Long? = null)
    @Transaction @Query("SELECT * FROM tasks WHERE id = :id") abstract suspend fun withSteps(id: String): TaskWithSteps?
    /** Tasks interrupted by process death; the service resumes these on start. */
    @Transaction @Query("SELECT * FROM tasks WHERE status IN ('RUNNING','VERIFYING','RECOVERING') ORDER BY createdAt")
    abstract suspend fun unfinished(): List<TaskWithSteps>
    @Query("SELECT * FROM tasks ORDER BY createdAt DESC LIMIT :limit") abstract fun observeRecent(limit: Int = 50): Flow<List<TaskRecord>>
    @Query("DELETE FROM tasks WHERE finishedAt IS NOT NULL AND finishedAt < :before") abstract suspend fun purgeBefore(before: Long): Int
}

@Dao
interface ObservationDao {
    @Insert suspend fun insert(o: ScreenObservation): Long
    @Query("SELECT * FROM observations WHERE taskId = :taskId ORDER BY capturedAt DESC LIMIT 1")
    suspend fun latestForTask(taskId: String): ScreenObservation?
    @Query("SELECT * FROM observations WHERE packageName = :pkg AND uiTreeHash = :hash LIMIT 1")
    suspend fun findKnownScreen(pkg: String, hash: String): ScreenObservation?
    @Query("SELECT screenshotPath FROM observations WHERE capturedAt < :before AND screenshotPath IS NOT NULL")
    suspend fun screenshotsBefore(before: Long): List<String>
    @Query("DELETE FROM observations WHERE capturedAt < :before") suspend fun purgeBefore(before: Long): Int
}

@Dao
interface RecoveryDao {
    @Insert suspend fun insert(r: RecoveryLog): Long
    /** Remedies that worked before for this blocker, best first: the self-healing loop tries these first. */
    @Query("""SELECT remedy FROM recovery_logs WHERE blockerSignature = :sig AND succeeded = 1
              GROUP BY remedy ORDER BY COUNT(*) DESC LIMIT :limit""")
    suspend fun provenRemedies(sig: String, limit: Int = 3): List<String>
    @Query("SELECT COUNT(*) FROM recovery_logs WHERE taskId = :taskId AND stepIndex = :step")
    suspend fun attemptsFor(taskId: String, step: Int): Int
}
