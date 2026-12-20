package com.localagent.universal

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Contract-first sequential DAG runner: serialized execution keeps mobile peak resource use bounded. */
data class TaskNode(
    val id: String,
    val dependsOn: List<String>,
    val input: Map<String, String> = emptyMap(),
    val requiredInputs: Set<String> = emptySet(),
    val requiredOutputs: Set<String> = emptySet(),
    val permissions: Set<String> = emptySet(),
    val optional: Boolean = false,
    val retryPolicy: RetryPolicy = RetryPolicy()
)
data class ExecutionPlan(val id: String = UUID.randomUUID().toString(), val skillId: String, val nodes: List<TaskNode>)
enum class TaskState { PENDING, READY, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, BLOCKED, SKIPPED }
data class RetryPolicy(val maxAttempts: Int = 1, val delayMillis: Long = 100) { init { require(maxAttempts in 1..4 && delayMillis >= 0) } }
data class NodeResult(val outputs: Map<String, String>, val validated: Boolean = true)
data class ExecutionFailure(val nodeId: String, val category: String, val message: String, val attempts: Int)
data class ExecutionProgress(val state: TaskState, val completedNodes: Int, val totalNodes: Int, val currentNode: String?)
data class SkillExecutionResult(val planId: String, val state: TaskState, val outputs: Map<String, String>, val states: Map<String, TaskState>, val failures: List<ExecutionFailure>)
class CancellationToken { @Volatile private var cancelled = false; fun cancel() { cancelled = true }; fun isCancelled() = cancelled }
data class ExecutionContext(val planId: String, val workspace: File, val values: MutableMap<String, String>, val hasPermission: (String) -> Boolean, val mayStartNode: (TaskNode) -> Boolean, val cancellation: CancellationToken)
fun interface NodeHandler { suspend fun execute(node: TaskNode, context: ExecutionContext): NodeResult }
fun interface CheckpointCoordinator { suspend fun persist(planId: String, states: Map<String, TaskState>, outputs: Map<String, String>) }
fun interface ResourcePolicy { fun canStart(node: TaskNode): Boolean }

object PlanValidator {
    fun validate(plan: ExecutionPlan) {
        require(plan.id.isNotBlank() && plan.skillId.isNotBlank())
        val ids = plan.nodes.map { it.id }
        require(ids.size == ids.toSet().size) { "duplicate node id" }
        val set = ids.toSet()
        require(plan.nodes.all { it.id.isNotBlank() && it.dependsOn.all(set::contains) }) { "unknown dependency" }
        val visiting = mutableSetOf<String>(); val visited = mutableSetOf<String>()
        val byId = plan.nodes.associateBy { it.id }
        fun visit(id: String) {
            require(id !in visiting) { "cycle at $id" }
            if (!visited.add(id)) return
            visiting.add(id); byId.getValue(id).dependsOn.forEach(::visit); visiting.remove(id)
        }
        ids.forEach(::visit)
    }
    fun ordered(plan: ExecutionPlan): List<TaskNode> {
        validate(plan)
        val remaining = plan.nodes.toMutableList(); val done = mutableSetOf<String>(); val result = mutableListOf<TaskNode>()
        while (remaining.isNotEmpty()) {
            val n = remaining.firstOrNull { done.containsAll(it.dependsOn) } ?: error("unresolvable DAG")
            result += n; done += n.id; remaining.remove(n)
        }
        return result
    }
}

data class RuntimeSnapshot(val availableMemoryMb: Long, val availableStorageMb: Long, val thermalPressure: Int, val batteryPercent: Int)
data class ResourceBudget(val workMemoryMb: Long, val activeLayerBatch: Int, val workerCount: Int, val mayStartHeavyWork: Boolean)
object ResourceManager {
    /** Targets are upper bounds, not a claim about actual device capacity. */
    fun budget(state: RuntimeSnapshot, preferredMb: Long = 1200): ResourceBudget {
        val safe = minOf(preferredMb, (state.availableMemoryMb * .30).toLong()).coerceAtLeast(128)
        val pressured = state.thermalPressure >= 3 || state.batteryPercent <= 20 || state.availableStorageMb < 512
        return ResourceBudget(safe, if (pressured) 1 else 3, 1, !pressured && state.availableMemoryMb >= 256)
    }
}

/** Atomic, compact checkpoint file; outputs are only committed after caller validation. */
class CheckpointStore(private val directory: File) {
    fun write(planId: String, states: Map<String, TaskState>, hashes: Map<String, String> = emptyMap(), outputs: Map<String, String> = emptyMap()) {
        require(planId.matches(Regex("[A-Za-z0-9_-]{1,80}")))
        directory.mkdirs()
        val json = JSONObject().put("planId", planId).put("states", JSONObject(states.mapValues { it.value.name }))
            .put("hashes", JSONObject(hashes)).put("outputs", JSONObject(outputs)).put("updatedAt", System.currentTimeMillis())
        val target = File(directory, "$planId.json"); val tmp = File(directory, "$planId.json.tmp")
        tmp.writeText(json.toString()); if (!tmp.renameTo(target)) { tmp.copyTo(target, true); tmp.delete() }
    }
    fun read(planId: String): Map<String, TaskState> = runCatching {
        val obj = JSONObject(File(directory, "$planId.json").readText()).getJSONObject("states")
        obj.keys().asSequence().associateWith { TaskState.valueOf(obj.getString(it)) }
    }.getOrDefault(emptyMap())
    fun readOutputs(planId: String): Map<String, String> = runCatching {
        val obj = JSONObject(File(directory, "$planId.json").readText()).optJSONObject("outputs") ?: JSONObject()
        obj.keys().asSequence().associateWith { obj.getString(it) }
    }.getOrDefault(emptyMap())
    companion object { fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) } }
}

class UniversalTaskExecutor(
    private val handlers: Map<String, NodeHandler>,
    private val checkpoints: CheckpointCoordinator,
    private val resourcePolicy: ResourcePolicy = ResourcePolicy { true },
    private val progress: (ExecutionProgress) -> Unit = {}
) {
    suspend fun execute(
        plan: ExecutionPlan,
        workspace: File,
        inputs: Map<String, String> = emptyMap(),
        token: CancellationToken = CancellationToken(),
        hasPermission: (String) -> Boolean = { false },
        resumeStates: Map<String, TaskState> = emptyMap(),
        resumeOutputs: Map<String, String> = emptyMap()
    ): SkillExecutionResult {
        PlanValidator.validate(plan)
        require(workspace.canonicalFile.exists() || workspace.mkdirs()) { "workspace unavailable" }
        val nodes = plan.nodes.associateBy { it.id }
        val states = plan.nodes.associate { n -> n.id to (resumeStates[n.id]?.takeIf { it in setOf(TaskState.COMPLETED, TaskState.SKIPPED) } ?: TaskState.PENDING) }.toMutableMap()
        val values = resumeOutputs.toMutableMap().apply { putAll(inputs) }
        val failures = mutableListOf<ExecutionFailure>()
        var paused = false
        suspend fun persist() = checkpoints.persist(plan.id, states.toMap(), values.toMap())
        while (states.values.any { it == TaskState.PENDING || it == TaskState.READY }) {
            if (token.isCancelled()) { states.entries.filter { it.value == TaskState.PENDING || it.value == TaskState.READY }.forEach { it.setValue(TaskState.CANCELLED) }; break }
            var changed = false
            // Propagate required failures; optional failed nodes count as a satisfied dependency.
            for (node in plan.nodes) if (states[node.id] == TaskState.PENDING) {
                val failed = node.dependsOn.firstOrNull { states[it] in setOf(TaskState.FAILED, TaskState.BLOCKED, TaskState.CANCELLED) && nodes.getValue(it).optional.not() }
                if (failed != null) { states[node.id] = TaskState.BLOCKED; changed = true }
            }
            val next = PlanValidator.ordered(plan).firstOrNull { node ->
                states[node.id] == TaskState.PENDING && node.dependsOn.all { states[it] in setOf(TaskState.COMPLETED, TaskState.SKIPPED) }
            }
            if (next == null) { if (!changed) break else { persist(); continue } }
            states[next.id] = TaskState.READY
            val handler = handlers[next.id]
            if (handler == null) {
                states[next.id] = if (next.optional) TaskState.SKIPPED else TaskState.BLOCKED
                if (!next.optional) failures += ExecutionFailure(next.id, "handler_missing", "No handler registered", 0)
                persist(); continue
            }
            val missingInput = next.requiredInputs - (next.input.keys + values.keys)
            val missingPermissions = next.permissions.filterNot(hasPermission)
            if (missingInput.isNotEmpty() || missingPermissions.isNotEmpty()) {
                states[next.id] = if (next.optional) TaskState.SKIPPED else TaskState.BLOCKED
                failures += ExecutionFailure(next.id, if (missingInput.isNotEmpty()) "input_contract" else "permission_denied", "missing inputs=${missingInput.joinToString()} permissions=${missingPermissions.joinToString()}", 0)
                persist(); continue
            }
            if (!resourcePolicy.canStart(next)) {
                states[next.id] = TaskState.PAUSED; paused = true; persist()
                progress(ExecutionProgress(TaskState.PAUSED, states.values.count { it == TaskState.COMPLETED || it == TaskState.SKIPPED }, states.size, next.id)); break
            }
            states[next.id] = TaskState.RUNNING
            progress(ExecutionProgress(TaskState.RUNNING, states.values.count { it == TaskState.COMPLETED || it == TaskState.SKIPPED }, states.size, next.id))
            val nodeValues = values.toMutableMap().apply { putAll(next.input) }
            val context = ExecutionContext(plan.id, workspace.canonicalFile, nodeValues, hasPermission, resourcePolicy::canStart, token)
            var attempt = 0; var completed: NodeResult? = null; var lastError: Throwable? = null
            while (attempt < next.retryPolicy.maxAttempts && !token.isCancelled()) {
                attempt++
                try {
                    val result = handler.execute(next, context)
                    require(result.validated) { "handler returned unvalidated output" }
                    val absent = next.requiredOutputs - result.outputs.keys
                    require(absent.isEmpty()) { "missing required outputs: ${absent.joinToString()}" }
                    completed = result; break
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Throwable) { lastError = e; if (attempt < next.retryPolicy.maxAttempts && next.retryPolicy.delayMillis > 0) kotlinx.coroutines.delay(next.retryPolicy.delayMillis) }
            }
            if (token.isCancelled()) states[next.id] = TaskState.CANCELLED
            else if (completed != null) {
                completed.outputs.forEach { (key, value) -> values["${next.id}.$key"] = value }
                states[next.id] = TaskState.COMPLETED
            } else {
                states[next.id] = if (next.optional) TaskState.SKIPPED else TaskState.FAILED
                failures += ExecutionFailure(next.id, "handler_failure", lastError?.message ?: "handler failed", attempt)
            }
            persist()
            progress(ExecutionProgress(states[next.id] ?: TaskState.FAILED, states.values.count { it == TaskState.COMPLETED || it == TaskState.SKIPPED }, states.size, next.id))
        }
        val final = when {
            token.isCancelled() -> TaskState.CANCELLED
            paused -> TaskState.PAUSED
            failures.isNotEmpty() || states.values.any { it in setOf(TaskState.FAILED, TaskState.BLOCKED) } -> TaskState.FAILED
            states.values.all { it in setOf(TaskState.COMPLETED, TaskState.SKIPPED) } -> TaskState.COMPLETED
            else -> TaskState.BLOCKED
        }
        return SkillExecutionResult(plan.id, final, values.toMap(), states.toMap(), failures)
    }
}

class UniversalExecutionEngine(private val registry: SkillRegistry, private val flagEnabled: (String) -> Boolean) {
    suspend fun execute(skillId: String, input: Map<String, String>, workspace: File): Map<String, String> {
        val skill = registry.find(skillId) ?: error("skill not registered: $skillId")
        check(flagEnabled(skill.contract.featureFlag)) { "skill disabled" }
        val missing = skill.contract.inputFields - input.keys
        require(missing.isEmpty()) { "missing input fields: ${missing.joinToString()}" }
        require(workspace.canonicalFile.exists() || workspace.mkdirs()) { "workspace unavailable" }
        val output = skill.execute(input, workspace.canonicalFile)
        val absent = skill.contract.outputFields - output.keys
        require(absent.isEmpty()) { "skill omitted output fields: ${absent.joinToString()}" }
        return output
    }
}
