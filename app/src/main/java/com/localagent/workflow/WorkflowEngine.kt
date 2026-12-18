package com.localagent.workflow

import com.localagent.log.FridayLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Starts workflows in the background, keeps the running executors reachable for live edits and hot reload. */
class WorkflowEngine(
    val store: WorkflowStore,
    private val scope: CoroutineScope,
    private val runNode: suspend (WfNode) -> Boolean,
    private val onFinished: (Workflow, Boolean) -> Unit = { _, _ -> }
) {
    private val running = ConcurrentHashMap<String, DagExecutor>()

    fun start(id: String): Boolean {
        val wf = store.byId(id) ?: return false
        if (running.containsKey(id)) return true
        val ex = runCatching { DagExecutor(wf, runNode) }.getOrElse { FridayLog.e("FLOW", "can't start $id", it); return false }
        running[id] = ex
        scope.launch {
            val ok = try { ex.run() } finally { running.remove(id) }
            FridayLog.i("FLOW", "workflow $id finished ok=$ok")
            onFinished(wf, ok)
        }
        return true
    }

    fun executor(id: String): DagExecutor? = running[id]
    fun anyRunning(): DagExecutor? = running.values.firstOrNull()
    fun cancel(id: String) { running[id]?.cancel() }

    /** Called by the manifest watcher: reload definitions and patch running executors. */
    suspend fun onManifestsChanged() {
        store.reload()
        for ((id, ex) in running) store.byId(id)?.let { ex.applyReload(it) }
    }
}
