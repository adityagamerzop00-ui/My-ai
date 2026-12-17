package com.localagent.data.entity

import androidx.room.*

/** Key-value user preferences, scoped (e.g. "global", "app:com.spotify.music", "voice"). */
@Entity(tableName = "preferences", primaryKeys = ["scope", "key"])
data class Preference(
    val scope: String,
    val key: String,
    val value: String,
    val valueType: ValueType = ValueType.STRING,
    val confidence: Float = 1f,          // 1.0 = user stated, <1 = inferred
    val source: PrefSource = PrefSource.USER,
    val updatedAt: Long = System.currentTimeMillis()
)

/** A node in the habit graph: a routine or recurring behaviour. */
@Entity(tableName = "habits", indices = [Index(value = ["name"], unique = true)])
data class Habit(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val triggerType: TriggerType,        // TIME, LOCATION, APP_OPEN, EVENT, MANUAL
    val triggerSpec: String,             // JSON, e.g. {"cron":"0 7 * * 1-5"}
    val actionPlan: String,              // JSON list of typed actions (Module C schema)
    val enabled: Boolean = true,
    val strength: Float = 0.5f,          // reinforced on success, decays over time
    val lastFiredAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/** Directed edge between habits: "after A, usually B". */
@Entity(
    tableName = "habit_edges",
    primaryKeys = ["fromId", "toId", "relation"],
    foreignKeys = [
        ForeignKey(entity = Habit::class, parentColumns = ["id"], childColumns = ["fromId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Habit::class, parentColumns = ["id"], childColumns = ["toId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("toId")]
)
data class HabitEdge(
    val fromId: Long,
    val toId: Long,
    val relation: EdgeRelation,          // FOLLOWED_BY, CONFLICTS_WITH, REQUIRES
    val weight: Float = 0.5f,
    val observations: Int = 1
)

/** One user request and its execution lifecycle. */
@Entity(tableName = "tasks", indices = [Index("status"), Index("createdAt")])
data class TaskRecord(
    @PrimaryKey val id: String,          // UUID
    val utterance: String,               // raw (or re-ranked) transcript
    val intent: String,                  // e.g. "open_app", "search_media"
    val params: String,                  // JSON from the constrained decoder
    val status: TaskStatus = TaskStatus.PENDING,
    val currentStep: Int = 0,
    val totalSteps: Int = 0,
    val error: String? = null,
    val habitId: Long? = null,           // set when a habit triggered it
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

/** One planned step of a task, so execution can resume after process death. */
@Entity(
    tableName = "task_steps",
    primaryKeys = ["taskId", "index"],
    foreignKeys = [ForeignKey(entity = TaskRecord::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)]
)
data class TaskStep(
    val taskId: String,
    val index: Int,
    val action: String,                  // typed action JSON
    val expectedState: String?,          // what verification should see after it
    val status: TaskStatus = TaskStatus.PENDING,
    val attempts: Int = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null
)

/** Compact screen/UI snapshot used by the visual verification loop. */
@Entity(tableName = "observations", indices = [Index("taskId"), Index("packageName"), Index("capturedAt")])
data class ScreenObservation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String?,
    val stepIndex: Int?,
    val packageName: String,
    val activity: String?,
    val uiTreeHash: String,              // hash of the accessibility tree, for change detection
    val uiSummary: String,               // pruned node list (text/ids/bounds), never raw pixels
    val screenshotPath: String? = null,  // optional, app-private storage, auto-purged
    val matchedExpected: Boolean? = null,
    val capturedAt: Long = System.currentTimeMillis()
)

/** What blocked a step and how the self-healing loop handled it. */
@Entity(
    tableName = "recovery_logs",
    indices = [Index("taskId"), Index("blockerType")],
    foreignKeys = [ForeignKey(entity = TaskRecord::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)]
)
data class RecoveryLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val stepIndex: Int,
    val blockerType: BlockerType,        // DIALOG, AD, PERMISSION, LAYOUT_CHANGE, TIMEOUT, UNKNOWN
    val blockerSignature: String,        // e.g. package + dialog title, to learn known fixes
    val remedy: String,                  // action JSON that was tried
    val succeeded: Boolean,
    val createdAt: Long = System.currentTimeMillis()
)

enum class ValueType { STRING, INT, FLOAT, BOOL, JSON }
enum class PrefSource { USER, INFERRED, DEFAULT }
enum class TriggerType { TIME, LOCATION, APP_OPEN, EVENT, MANUAL }
enum class EdgeRelation { FOLLOWED_BY, CONFLICTS_WITH, REQUIRES }
enum class TaskStatus { PENDING, RUNNING, VERIFYING, RECOVERING, SUCCEEDED, FAILED, CANCELLED }
enum class BlockerType { DIALOG, AD, PERMISSION, LAYOUT_CHANGE, TIMEOUT, UNKNOWN }

/** Relation for loading a task with its steps in one query. */
data class TaskWithSteps(
    @Embedded val task: TaskRecord,
    @Relation(parentColumn = "id", entityColumn = "taskId") val steps: List<TaskStep>
)
