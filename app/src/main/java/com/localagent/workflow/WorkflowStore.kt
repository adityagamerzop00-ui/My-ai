package com.localagent.workflow

import com.localagent.data.kb.ManifestStore
import com.localagent.log.FridayLog
import org.json.JSONArray
import org.json.JSONObject

/** Workflow manifests: assets/manifests/workflows.json + files/workflows/<id>.json. */
class WorkflowStore(private val manifests: ManifestStore) {
    @Volatile var all: List<Workflow> = emptyList(); private set

    fun reload(): List<Workflow> {
        all = manifests.load(KIND).mapNotNull { decode(it) }
        FridayLog.i("FLOW", "loaded ${all.size} workflow(s)")
        return all
    }

    fun byId(id: String) = all.firstOrNull { it.id == id }

    companion object {
        const val KIND = "workflows"

        fun decode(o: JSONObject): Workflow? = runCatching {
            val nodes = o.getJSONArray("nodes").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { n ->
                val p = n.optJSONObject("params")
                WfNode(n.getString("id"), n.optString("skill").ifEmpty { null }, n.optString("tool").ifEmpty { null },
                    p?.keys()?.asSequence()?.associateWith { p.get(it).toString() } ?: emptyMap(),
                    n.optJSONArray("dependsOn")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())
            }
            val wf = Workflow(o.getString("id"), o.optString("name", o.getString("id")), nodes,
                o.optJSONArray("triggers")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), o.optString("hlc"))
            if (DagExecutor.hasCycle(wf.nodes.associateBy { it.id })) { FridayLog.w("FLOW", "workflow ${wf.id} has a cycle, skipped"); null } else wf
        }.getOrElse { FridayLog.w("FLOW", "invalid workflow manifest: ${it.message}"); null }

        fun encode(w: Workflow): JSONObject = JSONObject().put("id", w.id).put("name", w.name).put("hlc", w.hlc)
            .put("triggers", JSONArray(w.triggers))
            .put("nodes", JSONArray(w.nodes.map { n ->
                JSONObject().put("id", n.id).apply {
                    n.skill?.let { put("skill", it) }; n.tool?.let { put("tool", it) }
                    put("params", JSONObject(n.params)); put("dependsOn", JSONArray(n.dependsOn))
                }
            }))
    }
}
