package com.localagent.app

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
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
import com.localagent.universal.GeminiCreativeDirector
import com.localagent.universal.SkillCatalog
import com.localagent.universal.UniversalExecutionEngine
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
    val videoSkills by lazy { SkillCatalog.create(GeminiCreativeDirector(providers)) }
    val universalExecutionEngine by lazy {
        UniversalExecutionEngine(videoSkills) { flag ->
            features.current.universalExecutionEngine && when (flag) {
                "autonomous_video_studio" -> features.current.autonomousVideoStudio
                else -> false
            }
        }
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

    /** Knowledge lookup for "what do you know about X": FTS first, then vectors. */
    suspend fun searchKnowledge(query: String, k: Int = 2): List<KnowledgeEntity> {
        val fts = runCatching { db.knowledge().search(com.localagent.data.kb.KbQuery.ftsQuery(query), k) }.getOrDefault(emptyList())
        val vec = vectors.search("knowledge", query, k, 0.3f).mapNotNull { db.knowledge().byUid(it.ownerUid) }
        return (fts + vec).filter { !it.deleted }.distinctBy { it.uid }.take(k)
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
        @Volatile private var instance: FridayCore? = null
        fun get(ctx: Context): FridayCore = instance ?: synchronized(this) { instance ?: FridayCore(ctx).also { instance = it } }
    }
}
