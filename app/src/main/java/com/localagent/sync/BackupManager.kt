package com.localagent.sync

import androidx.room.withTransaction
import com.localagent.data.kb.FridayDatabase
import com.localagent.data.kb.HabitStat
import com.localagent.data.kb.KnowledgeEntity
import com.localagent.data.kb.ManifestStore
import com.localagent.data.kb.MemoryEntity
import com.localagent.data.kb.VectorStore
import com.localagent.log.FridayLog
import com.localagent.memory.Hlc
import com.localagent.memory.HlcStamp
import com.localagent.memory.MemoryStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Export / merge of everything worth keeping: memories, knowledge, habit stats (database) and the skill,
 * provider and workflow manifests (files). Merge is last-writer-wins by HLC per record and per file, and
 * tombstones travel with the data so deletions win over older copies.
 */
class BackupManager(
    private val db: FridayDatabase,
    private val vectors: VectorStore,
    private val manifests: ManifestStore,
    private val hlc: Hlc,
    private val filesDir: File
) {
    data class Report(val memories: Int, val knowledge: Int, val habits: Int, val files: Int) {
        override fun toString() = "$memories memories, $knowledge knowledge items, $habits habit stats, $files files"
    }

    suspend fun export(appVersion: String): ByteArray {
        val o = JSONObject().put("format", 1).put("app", appVersion).put("createdHlc", hlc.nowString()).put("node", hlc.node)
        o.put("memories", JSONArray(db.memories().all().map(::memJson)))
        // Bundled knowledge ships with the app (re-imported per version), so backups only carry the user's own items.
        o.put("knowledge", JSONArray(db.knowledge().exceptSource(com.localagent.app.FridayCore.BUNDLED_SOURCE).map(::kJson)))
        o.put("habitStats", JSONArray(db.habitStats().all().map {
            JSONObject().put("actionKey", it.actionKey).put("hour", it.hour).put("count", it.count).put("label", it.label).put("updatedHlc", it.updatedHlc)
        }))
        val files = JSONArray()
        for (kind in KINDS) for ((rel, f) in manifests.appFiles(kind)) {
            files.put(JSONObject().put("path", rel).put("hlc", fileHlc(f)).put("content", f.readText()))
        }
        o.put("files", files)
        return o.toString().toByteArray()
    }

    suspend fun merge(json: ByteArray): Report {
        val o = JSONObject(String(json))
        require(o.optInt("format") == 1) { "unsupported backup format ${o.optInt("format")}" }
        HlcStamp.decode(o.optString("createdHlc"))?.let { hlc.receive(it) }
        var m = 0; var k = 0; var h = 0; var f = 0
        val mems = o.optJSONArray("memories") ?: JSONArray()
        val reembed = ArrayList<MemoryEntity>()
        db.withTransaction {
            for (i in 0 until mems.length()) {
                val inc = memFrom(mems.getJSONObject(i))
                val local = db.memories().byUid(inc.uid)
                if (Hlc.incomingWins(local?.updatedHlc, inc.updatedHlc)) { db.memories().upsert(inc.copy(id = local?.id ?: 0)); reembed += inc; m++ }
            }
            val ks = o.optJSONArray("knowledge") ?: JSONArray()
            for (i in 0 until ks.length()) {
                val inc = kFrom(ks.getJSONObject(i))
                val local = db.knowledge().byUid(inc.uid)
                if (Hlc.incomingWins(local?.updatedHlc, inc.updatedHlc)) { db.knowledge().upsert(inc.copy(id = local?.id ?: 0)); k++ }
            }
            val hs = o.optJSONArray("habitStats") ?: JSONArray()
            for (i in 0 until hs.length()) {
                val j = hs.getJSONObject(i)
                val inc = HabitStat(j.getString("actionKey"), j.getInt("hour"), j.getInt("count"), j.optString("label"), j.getString("updatedHlc"))
                val local = db.habitStats().get(inc.actionKey, inc.hour)
                if (Hlc.incomingWins(local?.updatedHlc, inc.updatedHlc)) { db.habitStats().upsert(inc); h++ }
            }
        }
        for (mem in reembed) if (mem.deleted) vectors.remove(MemoryStore.OWNER, mem.uid) else vectors.put(MemoryStore.OWNER, mem.uid, mem.text)
        val files = o.optJSONArray("files") ?: JSONArray()
        for (i in 0 until files.length()) {
            val j = files.getJSONObject(i)
            val rel = j.getString("path")
            if (KINDS.none { rel.startsWith("$it/") || rel == "manifests/$it.json" } || rel.contains("..")) {
                FridayLog.w("SYNC", "skipped unexpected path in backup: $rel"); continue
            }
            val local = File(filesDir, rel)
            if (Hlc.incomingWins(if (local.isFile) fileHlc(local) else null, j.getString("hlc"))) { manifests.write(rel, j.getString("content")); f++ }
        }
        val r = Report(m, k, h, f)
        FridayLog.i("SYNC", "merged backup: $r")
        return r
    }

    private fun fileHlc(f: File) = HlcStamp(f.lastModified(), 0, hlc.node).encode()

    private fun memJson(e: MemoryEntity) = JSONObject().put("uid", e.uid).put("kind", e.kind).put("text", e.text).put("source", e.source)
        .put("importance", e.importance.toDouble()).put("hits", e.hits).put("createdHlc", e.createdHlc).put("updatedHlc", e.updatedHlc).put("deleted", e.deleted)

    private fun memFrom(j: JSONObject) = MemoryEntity(uid = j.getString("uid"), kind = j.getString("kind"), text = j.optString("text"),
        source = j.optString("source", "sync"), importance = j.optDouble("importance", 0.5).toFloat(), hits = j.optInt("hits", 1),
        createdHlc = j.optString("createdHlc"), updatedHlc = j.getString("updatedHlc"), deleted = j.optBoolean("deleted"))

    private fun kJson(e: KnowledgeEntity) = JSONObject().put("uid", e.uid).put("title", e.title).put("body", e.body).put("tags", e.tags)
        .put("source", e.source).put("updatedHlc", e.updatedHlc).put("deleted", e.deleted)

    private fun kFrom(j: JSONObject) = KnowledgeEntity(uid = j.getString("uid"), title = j.optString("title"), body = j.optString("body"),
        tags = j.optString("tags"), source = j.optString("source", "sync"), updatedHlc = j.getString("updatedHlc"), deleted = j.optBoolean("deleted"))

    companion object { val KINDS = listOf("skills", "providers", "workflows", "knowledge") }
}
