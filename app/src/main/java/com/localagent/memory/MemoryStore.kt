package com.localagent.memory

import androidx.room.withTransaction
import com.localagent.data.kb.FridayDatabase
import com.localagent.data.kb.KbQuery
import com.localagent.data.kb.MemoryEntity
import com.localagent.data.kb.MemoryKind
import com.localagent.data.kb.VectorStore
import com.localagent.log.FridayLog
import java.util.UUID

/**
 * Episodic and semantic memory in Room (FTS4 + INT8 vectors). Procedural memory is the skills module.
 * Near-duplicates (cosine > [DEDUPE]) are merged instead of stored twice: the newest text wins and hits grows.
 */
class MemoryStore(private val db: FridayDatabase, private val vectors: VectorStore, val hlc: Hlc) {
    private val dao = db.memories()

    suspend fun remember(text: String, kind: MemoryKind, source: String = "voice", importance: Float = 0.5f): MemoryEntity {
        val clean = text.trim().take(1000)
        val v = vectors.embed(clean)
        val dup = vectors.searchVector(OWNER, v, k = 3, minScore = DEDUPE)
            .firstNotNullOfOrNull { h -> dao.byUid(h.ownerUid)?.takeIf { !it.deleted && it.kind == kind.name } }
        val stamp = hlc.nowString()
        if (dup != null) {
            val merged = dup.copy(text = clean, hits = dup.hits + 1, importance = maxOf(dup.importance, importance), updatedHlc = stamp)
            dao.upsert(merged); vectors.putVector(OWNER, merged.uid, v)
            FridayLog.i("MEM", "merged into ${kind.name.lowercase()} memory ${merged.uid.take(8)} (hits=${merged.hits})")
            return merged
        }
        val m = MemoryEntity(uid = UUID.randomUUID().toString(), kind = kind.name, text = clean, source = source,
            importance = importance, createdHlc = stamp, updatedHlc = stamp)
        db.withTransaction { dao.insert(m); vectors.putVector(OWNER, m.uid, v) }
        FridayLog.i("MEM", "stored ${kind.name.lowercase()} memory ${m.uid.take(8)}")
        return m
    }

    /** Full-text hits first, then semantic (vector) hits, de-duplicated. */
    suspend fun recall(query: String, k: Int = 5, kind: MemoryKind? = null): List<MemoryEntity> {
        val fts = runCatching {
            val wanted = kind
            dao.raw(KbQuery.memories { matching(query); if (wanted != null) this.kind(wanted); limit(k) }.toSql())
        }.getOrElse { FridayLog.w("MEM", "fts query failed: ${it.message}"); emptyList() }
        val vec = vectors.search(OWNER, query, k, minScore = 0.25f).mapNotNull { dao.byUid(it.ownerUid) }
            .filter { !it.deleted && (kind == null || it.kind == kind.name) }
        return (fts + vec).distinctBy { it.uid }.take(k)
    }

    suspend fun forget(uid: String) {
        dao.tombstone(uid, hlc.nowString()); vectors.remove(OWNER, uid)
        FridayLog.i("MEM", "forgot memory ${uid.take(8)}")
    }

    suspend fun live(): List<MemoryEntity> = dao.live()

    /** Merge near-duplicates and drop stale low-value episodes. Returns (merged, pruned). */
    suspend fun consolidate(now: Long = System.currentTimeMillis(), episodicDays: Int = 30): Pair<Int, Int> {
        val items = dao.live()
        var merged = 0
        for (kind in MemoryKind.values()) {
            val group = items.filter { it.kind == kind.name }
            val vecs = group.map { it to vectors.embed(it.text) }
            for (cluster in Dedupe.clusters(vecs.map { it.first.uid to it.second }, DEDUPE)) {
                if (cluster.size < 2) continue
                val members = cluster.mapNotNull { uid -> group.firstOrNull { it.uid == uid } }
                val keep = members.maxByOrNull { it.updatedHlc } ?: continue
                val hits = members.sumOf { it.hits }
                dao.upsert(keep.copy(hits = hits, importance = members.maxOf { it.importance }, updatedHlc = hlc.nowString()))
                members.filter { it.uid != keep.uid }.forEach { forget(it.uid); merged++ }
            }
        }
        val cutoffMillis = now - episodicDays * 86_400_000L
        var pruned = 0
        items.filter { it.kind == MemoryKind.EPISODIC.name && it.hits <= 1 && it.importance < 0.6f }
            .filter { (HlcStamp.decode(it.updatedHlc)?.millis ?: now) < cutoffMillis }
            .forEach { forget(it.uid); pruned++ }
        // Tombstones are kept 90 days so a merge from an old backup can't resurrect deleted memories.
        dao.purgeTombstones(HlcStamp(now - 90 * 86_400_000L, 0, "0").encode())
        FridayLog.i("MEM", "consolidated: merged $merged, pruned $pruned of ${items.size}")
        return merged to pruned
    }

    companion object {
        const val OWNER = "memory"
        const val DEDUPE = 0.92f
    }
}

/** Greedy single-link clustering by cosine >= threshold. Pure, for tests. */
object Dedupe {
    fun clusters(items: List<Pair<String, FloatArray>>, threshold: Float): List<List<String>> {
        val parent = IntArray(items.size) { it }
        fun find(x: Int): Int { var r = x; while (parent[r] != r) r = parent[r]; return r }
        for (i in items.indices) for (j in i + 1 until items.size) {
            if (com.localagent.data.kb.VectorMath.cosine(items[i].second, items[j].second) > threshold) {
                val a = find(i); val b = find(j); if (a != b) parent[b] = a
            }
        }
        return items.indices.groupBy { find(it) }.values.map { g -> g.map { items[it].first } }
    }
}
