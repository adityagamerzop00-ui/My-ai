package com.localagent.app

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import androidx.room.withTransaction
import com.localagent.data.kb.Embedder
import com.localagent.data.kb.FridayDatabase
import com.localagent.data.kb.HashingEmbedder
import com.localagent.data.kb.KnowledgeEntity
import com.localagent.data.kb.ManifestStore
import com.localagent.data.kb.VectorStore
import com.localagent.log.FridayLog
import com.localagent.memory.HabitScheduler
import com.localagent.memory.Hlc
import com.localagent.memory.MemoryStore
import com.localagent.memory.WorkingMemory
import com.localagent.providers.ProviderRegistry
import com.localagent.security.SecretVault
import com.localagent.settings.FeatureStore
import com.localagent.skills.SkillStore
import com.localagent.sync.BackupCrypto
import com.localagent.sync.BackupManager
import com.localagent.sync.BackupTarget
import com.localagent.sync.DriveAppDataTarget
import com.localagent.sync.LocalBackupTarget
import com.localagent.workflow.WorkflowStore
import java.util.UUID

/**
 * Process-wide singletons for the 0.5 modules, shared by the service, the settings screen and the workers.
 * Everything is lazy so the app starts as fast as before.
 */
class FridayCore private constructor(ctx: Context) {
    val app: Context = ctx.applicationContext
    val features = FeatureStore.get(app)
    val vault: SecretVault by lazy { SecretVault.get(app) }
    val db: FridayDatabase by lazy { FridayDatabase.get(app) }
    val embedder: Embedder = HashingEmbedder(384)
    val vectors: VectorStore by lazy { VectorStore(db.vectors(), embedder) }
    val hlc: Hlc by lazy { Hlc(nodeId()) }
    val memory: MemoryStore by lazy { MemoryStore(db, vectors, hlc) }
    val habits: HabitScheduler by lazy { HabitScheduler(db.habitStats(), hlc) }
    val working = WorkingMemory()
    val manifests: ManifestStore by lazy { ManifestStore(app) }
    val skills: SkillStore by lazy { SkillStore(manifests).also { it.reload() } }
    val workflows: WorkflowStore by lazy { WorkflowStore(manifests).also { it.reload() } }
    val providers: ProviderRegistry by lazy {
        ProviderRegistry(manifests, { name -> vault.get(name) }, { features.current.allowLan }).also { it.reload() }
    }
    val backups: BackupManager by lazy { BackupManager(db, vectors, manifests, hlc, app.filesDir) }

    private fun nodeId(): String {
        val p = app.getSharedPreferences("friday_node", Context.MODE_PRIVATE)
        return p.getString("id", null) ?: UUID.randomUUID().toString().replace("-", "").take(8).also { p.edit().putString("id", it).apply() }
    }

    fun appVersion(): String = runCatching {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        "${pi.versionName} (${PackageInfoCompat.getLongVersionCode(pi)})"
    }.getOrDefault("?")

    /** Upsert knowledge manifests into the knowledge table (+ vectors) when their text changed. */
    suspend fun syncKnowledge(): Int {
        var n = 0
        for (o in manifests.load("knowledge")) {
            val uid = o.optString("id")
            if (uid.isEmpty()) continue
            val title = o.optString("title", uid); val body = o.optString("body")
            val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).joinToString(",") { a.getString(it) } } ?: o.optString("tags")
            val cur = db.knowledge().byUid(uid)
            if (cur != null && cur.title == title && cur.body == body && cur.tags == tags) continue
            db.knowledge().upsert(KnowledgeEntity(id = cur?.id ?: 0, uid = uid, title = title, body = body, tags = tags,
                source = o.optString("_origin", "manifest"), updatedHlc = hlc.nowString()))
            vectors.put("knowledge", uid, "$title. $body")
            n++
        }
        if (n > 0) FridayLog.i("DATA", "knowledge: $n item(s) updated")
        return n
    }

    /**
     * 0.6.0: imports assets/knowledge/<folder>/<file>.txt once per app version (marker in prefs), chunked by
     * [com.localagent.data.kb.KnowledgeChunker]; uid = knowledge/<folder>/<file>#<index>, source = "bundled".
     * Unchanged chunks are skipped, stale bundled chunks removed. Returns the number of chunks in the bundle.
     */
    suspend fun importBundledKnowledge(force: Boolean = false): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val prefs = app.getSharedPreferences("friday_kb", Context.MODE_PRIVATE)
        val version = runCatching { PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0)) }.getOrDefault(0L)
        val marker = "v$version:${com.localagent.data.kb.KnowledgeChunker.MAX_WORDS}"
        if (!force && prefs.getString(KB_MARKER, null) == marker) {
            FridayLog.i("KB", "bundled knowledge already imported for $marker"); return@withContext -1
        }
        val t0 = System.currentTimeMillis()
        val chunks = ArrayList<Pair<String, com.localagent.data.kb.KnowledgeChunk>>()
        val tags = HashMap<String, String>()
        for (folder in app.assets.list(KB_ASSETS).orEmpty().sorted()) {
            for (file in app.assets.list("$KB_ASSETS/$folder").orEmpty().filter { it.endsWith(".txt") }.sorted()) {
                val path = "$KB_ASSETS/$folder/$file"
                val text = runCatching { app.assets.open(path).bufferedReader().use { it.readText() } }.getOrNull() ?: continue
                val stem = file.removeSuffix(".txt")
                com.localagent.data.kb.KnowledgeChunker.chunk(text, stem.replace('-', ' ')).forEach { c ->
                    val uid = "$path#${c.index}"
                    chunks += uid to c
                    tags[uid] = "${folder.substringAfter('-')},${stem.substringAfter('-')}"
                }
            }
        }
        var written = 0
        val dao = db.knowledge()
        val keep = chunks.map { it.first }.toHashSet()
        db.withTransaction {
            val hlcNow = hlc.nowString()
            for ((uid, c) in chunks) {
                val cur = dao.byUid(uid)
                if (cur != null && cur.title == c.title && cur.body == c.body && !cur.deleted) continue
                dao.upsert(KnowledgeEntity(id = cur?.id ?: 0, uid = uid, title = c.title, body = c.body, tags = tags[uid] ?: "",
                    source = BUNDLED_SOURCE, updatedHlc = hlcNow))
                vectors.put("knowledge", uid, "${c.title}. ${c.body}")
                written++
            }
            var removed = 0
            for (old in dao.bySource(BUNDLED_SOURCE)) if (old.uid !in keep) { dao.deleteByUid(old.uid); vectors.remove("knowledge", old.uid); removed++ }
            if (removed > 0) FridayLog.i("KB", "removed $removed stale bundled chunk(s)")
        }
        prefs.edit().putString(KB_MARKER, marker).apply()
        FridayLog.i("KB", "bundled knowledge: ${chunks.size} chunks from ${tags.keys.map { it.substringBefore('#') }.toSet().size} files, " +
            "$written written, in ${System.currentTimeMillis() - t0} ms")
        chunks.size
    }

    /** Knowledge lookup for "what do you know about X": FTS (any keyword) + vectors, ranked by keyword coverage. */
    suspend fun searchKnowledge(query: String, k: Int = 2): List<KnowledgeEntity> =
        rankedKnowledge(query, k).map { it.first }

    private suspend fun rankedKnowledge(query: String, k: Int): List<Pair<KnowledgeEntity, Double>> {
        val kws = com.localagent.data.kb.KnowledgeSearch.keywords(query)
        if (kws.isEmpty()) return emptyList()
        val dao = db.knowledge()
        val fts = runCatching { dao.search(com.localagent.data.kb.KnowledgeSearch.ftsQuery(kws), 40) }
            .onFailure { FridayLog.w("KB", "fts failed: ${it.message}") }.getOrDefault(emptyList())
        val vecHits = runCatching { vectors.search("knowledge", query, 8, 0.25f) }.getOrDefault(emptyList())
        val vecScore = vecHits.associate { it.ownerUid to it.score }
        val vecRows = vecHits.filter { h -> fts.none { it.uid == h.ownerUid } }.mapNotNull { dao.byUid(it.ownerUid) }
        return (fts + vecRows).filter { !it.deleted }.distinctBy { it.uid }
            .map { it to com.localagent.data.kb.KnowledgeSearch.score(kws, it.title, it.body, vecScore[it.uid] ?: 0f) }
            .filter { it.second >= com.localagent.data.kb.KnowledgeSearch.MIN_SCORE }
            .sortedByDescending { it.second }
            .take(k)
    }

    /** 0.6.0: up to [k] capped reference notes (~600 tokens total) for a question; empty when nothing is relevant. */
    suspend fun knowledgeNotes(query: String, k: Int = 3): List<com.localagent.data.kb.KnowledgeNote> {
        val t0 = System.currentTimeMillis()
        val hits = runCatching { rankedKnowledge(query, k) }.getOrElse { FridayLog.w("KB", "search failed: ${it.message}"); emptyList() }
        val notes = com.localagent.data.kb.KnowledgeNotes.cap(hits.map { com.localagent.data.kb.KnowledgeNote(it.first.title, it.first.body) })
        FridayLog.i("KB", "search ${hits.size} hit(s) in ${System.currentTimeMillis() - t0} ms" +
            hits.joinToString("") { " [${it.first.uid.substringAfter("knowledge/")} %.2f]".format(java.util.Locale.US, it.second) } +
            ", ${notes.sumOf { it.text.length + it.title.length }} chars to the model")
        return notes
    }

    /** Encrypt and write a backup to every configured target. Returns a short status line. */
    suspend fun backupNow(): String {
        val plain = backups.export(appVersion())
        val pass = vault.get(BACKUP_PASSPHRASE)?.toCharArray()
        val sealed = BackupCrypto.seal(plain, pass)
        val name = LocalBackupTarget.newName()
        val results = targets().map { t -> t.name to runCatching { t.upload(name, sealed) }.getOrDefault(false) }
        FridayLog.i("SYNC", "backup ${sealed.size} bytes (${if (pass == null) "device key" else "passphrase"}): $results")
        return results.joinToString { (n, ok) -> "$n ${if (ok) "✓" else "✗"}" }
    }

    /** Decrypt and merge a backup file's bytes (HLC last-writer-wins). */
    suspend fun restore(sealed: ByteArray): BackupManager.Report {
        val plain = BackupCrypto.open(sealed, vault.get(BACKUP_PASSPHRASE)?.toCharArray())
        val r = backups.merge(plain)
        skills.reload(); workflows.reload(); providers.reload()
        return r
    }

    fun targets(): List<BackupTarget> = buildList {
        add(LocalBackupTarget(app))
        features.current.driveAccount.takeIf { it.isNotBlank() }?.let { add(DriveAppDataTarget(app, it)) }
    }

    companion object {
        const val BACKUP_PASSPHRASE = "_backup_passphrase"
        const val BUNDLED_SOURCE = "bundled"
        const val KB_ASSETS = "knowledge"
        private const val KB_MARKER = "bundled_marker"
        @Volatile private var instance: FridayCore? = null
        fun get(ctx: Context): FridayCore = instance ?: synchronized(this) { instance ?: FridayCore(ctx).also { instance = it } }
    }
}
