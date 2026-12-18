package com.localagent.workflow

import com.localagent.log.FridayLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One node of a workflow: run a skill or a tool with params, after its dependencies. */
data class WfNode(
    val id: String,
    val skill: String? = null,
    val tool: String? = null,
    val params: Map<String, String> = emptyMap(),
    val dependsOn: List<String> = emptyList()
)

data class Workflow(val id: String, val name: String, val nodes: List<WfNode>, val triggers: List<String> = emptyList(), val hlc: String = "")

enum class NodeState { PENDING, RUNNING, DONE, FAILED, SKIPPED, BLOCKED }

/**
 * Runs a workflow DAG one node at a time (UI steps can't run in parallel on one screen), in dependency order.
 * While it runs the graph can be edited: [insert] a node, [reroute] a node's dependencies, [skip] a node, or
 * [setParam] on a node that hasn't started. Edits that would create a cycle or touch a started node are refused.
 */
class DagExecutor(workflow: Workflow, private val runner: suspend (WfNode) -> Boolean) {
    val workflowId = workflow.id
    private val lock = Mutex()
    private val nodes = LinkedHashMap<String, WfNode>().apply { workflow.nodes.forEach { put(it.id, it) } }
    private val state = HashMap<String, NodeState>().apply { workflow.nodes.forEach { put(it.id, NodeState.PENDING) } }
    @Volatile var cancelled = false; private set

    init { require(!hasCycle(nodes)) { "workflow ${workflow.id} has a cycle" } }

    suspend fun snapshot(): Map<String, NodeState> = lock.withLock { LinkedHashMap(state) }

    /** Run until nothing is runnable. Returns true when every node is DONE or SKIPPED. */
    suspend fun run(): Boolean {
        while (!cancelled) {
            val next = lock.withLock {
                // Nodes whose dependency failed (or is missing) can never run.
                for ((id, n) in nodes) if (state[id] == NodeState.PENDING &&
                    n.dependsOn.any { d -> state[d] == NodeState.FAILED || state[d] == NodeState.BLOCKED || d !in nodes }) state[id] = NodeState.BLOCKED
                nodes.values.firstOrNull { n -> state[n.id] == NodeState.PENDING &&
                    n.dependsOn.all { d -> state[d] == NodeState.DONE || state[d] == NodeState.SKIPPED } }
                    ?.also { state[it.id] = NodeState.RUNNING }
            } ?: break
            FridayLog.i("FLOW", "$workflowId: run ${next.id}")
            val ok = runCatching { runner(next) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; FridayLog.e("FLOW", "node ${next.id} crashed", it); false }
            lock.withLock { state[next.id] = if (ok) NodeState.DONE else NodeState.FAILED }
            FridayLog.i("FLOW", "$workflowId: ${next.id} ${if (ok) "done" else "failed"}")
        }
        return lock.withLock { state.values.all { it == NodeState.DONE || it == NodeState.SKIPPED } }
    }

    fun cancel() { cancelled = true }

    /** Add [node] (its dependsOn says where it goes); [before] nodes are made to depend on it. */
    suspend fun insert(node: WfNode, before: List<String> = emptyList()): Boolean = lock.withLock {
        if (node.id in nodes) return@withLock false
        if (before.any { state[it] != NodeState.PENDING }) return@withLock false
        val trial = LinkedHashMap(nodes)
        trial[node.id] = node
        before.forEach { b -> trial[b] = trial.getValue(b).let { it.copy(dependsOn = it.dependsOn + node.id) } }
        if (hasCycle(trial)) return@withLock false
        nodes.clear(); nodes.putAll(trial); state[node.id] = NodeState.PENDING
        FridayLog.i("FLOW", "$workflowId: inserted ${node.id}")
        true
    }

    suspend fun reroute(id: String, newDeps: List<String>): Boolean = lock.withLock {
        val n = nodes[id] ?: return@withLock false
        if (state[id] != NodeState.PENDING && state[id] != NodeState.BLOCKED) return@withLock false
        val trial = LinkedHashMap(nodes).apply { put(id, n.copy(dependsOn = newDeps)) }
        if (hasCycle(trial)) return@withLock false
        nodes[id] = n.copy(dependsOn = newDeps); state[id] = NodeState.PENDING
        FridayLog.i("FLOW", "$workflowId: rerouted $id after $newDeps")
        true
    }

    suspend fun skip(id: String): Boolean = lock.withLock {
        if (state[id] != NodeState.PENDING && state[id] != NodeState.BLOCKED) return@withLock false
        state[id] = NodeState.SKIPPED
        // Nodes blocked only because of this one can run again.
        for ((nid, s) in state) if (s == NodeState.BLOCKED) state[nid] = NodeState.PENDING
        FridayLog.i("FLOW", "$workflowId: skipped $id")
        true
    }

    suspend fun setParam(id: String, key: String, value: String): Boolean = lock.withLock {
        val n = nodes[id] ?: return@withLock false
        if (state[id] != NodeState.PENDING && state[id] != NodeState.BLOCKED) return@withLock false
        nodes[id] = n.copy(params = n.params + (key to value))
        FridayLog.i("FLOW", "$workflowId: $id.$key hot-swapped")
        true
    }

    /** Apply a reloaded definition: new nodes are inserted, params of not-yet-started nodes are swapped. */
    suspend fun applyReload(updated: Workflow) {
        for (n in updated.nodes) {
            val cur = lock.withLock { nodes[n.id] }
            if (cur == null) insert(n)
            else n.params.forEach { (k, v) -> if (cur.params[k] != v) setParam(n.id, k, v) }
        }
    }

    companion object {
        fun hasCycle(g: Map<String, WfNode>): Boolean {
            val color = HashMap<String, Int>()            // 0 new, 1 visiting, 2 done
            fun visit(id: String): Boolean {
                when (color[id]) { 1 -> return true; 2 -> return false }
                color[id] = 1
                for (d in g[id]?.dependsOn.orEmpty()) if (d in g && visit(d)) return true
                color[id] = 2
                return false
            }
            return g.keys.any { visit(it) }
        }
    }
}
