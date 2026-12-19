package com.localagent.data.kb

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

/** Episodic = something that happened (a turn, an action). Semantic = a fact about the user or the world. */
enum class MemoryKind { EPISODIC, SEMANTIC }

/**
 * One memory. [uid] is stable across devices (sync); [updatedHlc] orders writes (hybrid logical clock string);
 * deletes are tombstones ([deleted]) so a sync merge can't resurrect them.
 */
@Entity(tableName = "memories", indices = [Index(value = ["uid"], unique = true), Index("kind"), Index("updatedHlc")])
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val kind: String,                       // MemoryKind name
    val text: String,
    val source: String = "voice",
    val importance: Float = 0.5f,
    val hits: Int = 1,                      // how often it was seen/merged
    val createdHlc: String,
    val updatedHlc: String,
    val deleted: Boolean = false
)

/** External-content FTS4 index over memories.text (Room keeps it in sync with triggers). */
@Fts4(contentEntity = MemoryEntity::class)
@Entity(tableName = "memories_fts")
data class MemoryFts(val text: String)

/** Reference knowledge (from manifests or taught by the user). */
@Entity(tableName = "knowledge", indices = [Index(value = ["uid"], unique = true)])
data class KnowledgeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val title: String,
    val body: String,
    val tags: String = "",
    val source: String = "manifest",
    val updatedHlc: String,
    val deleted: Boolean = false
)

@Fts4(contentEntity = KnowledgeEntity::class)
@Entity(tableName = "knowledge_fts")
data class KnowledgeFts(val title: String, val body: String)

/** An embedding stored as signed INT8 with one float scale (value = byte * scale). */
@Entity(tableName = "vectors", indices = [Index(value = ["ownerType", "ownerUid"], unique = true)])
data class VectorEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ownerType: String,                  // "memory" | "knowledge" | "skill"
    val ownerUid: String,
    val model: String,                      // embedder id, so a model change can re-embed
    val dim: Int,
    val scale: Float,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val data: ByteArray
) {
    override fun equals(other: Any?) = other is VectorEntity && other.id == id && other.ownerUid == ownerUid && other.data.contentEquals(data)
    override fun hashCode() = 31 * ownerUid.hashCode() + data.contentHashCode()
}

/** Time-of-day usage counts for the habit scheduler: how often [actionKey] ran in hour [hour] (0-23). */
@Entity(tableName = "habit_stats", primaryKeys = ["actionKey", "hour"])
data class HabitStat(
    val actionKey: String,                  // e.g. "open_app:com.spotify.music"
    val hour: Int,
    val count: Int,
    val label: String,                      // what to say ("Open Spotify")
    val updatedHlc: String
)
