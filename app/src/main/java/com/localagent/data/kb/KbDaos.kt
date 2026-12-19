package com.localagent.data.kb

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery

@Dao
interface MemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(m: MemoryEntity): Long
    @Upsert suspend fun upsert(m: MemoryEntity)
    @Query("SELECT * FROM memories WHERE uid = :uid") suspend fun byUid(uid: String): MemoryEntity?
    @Query("SELECT * FROM memories WHERE deleted = 0 AND kind = :kind ORDER BY id DESC LIMIT :limit")
    suspend fun recent(kind: String, limit: Int): List<MemoryEntity>
    @Query("SELECT m.* FROM memories m JOIN memories_fts ON m.id = memories_fts.rowid WHERE memories_fts MATCH :match AND m.deleted = 0 LIMIT :limit")
    suspend fun search(match: String, limit: Int): List<MemoryEntity>
    @Query("SELECT * FROM memories") suspend fun all(): List<MemoryEntity>
    @Query("SELECT * FROM memories WHERE deleted = 0") suspend fun live(): List<MemoryEntity>
    @Query("UPDATE memories SET deleted = 1, text = '', updatedHlc = :hlc WHERE uid = :uid") suspend fun tombstone(uid: String, hlc: String)
    @Query("DELETE FROM memories WHERE deleted = 1 AND updatedHlc < :beforeHlc") suspend fun purgeTombstones(beforeHlc: String): Int
    @RawQuery suspend fun raw(q: SupportSQLiteQuery): List<MemoryEntity>
}

@Dao
interface KnowledgeDao {
    @Upsert suspend fun upsert(k: KnowledgeEntity)
    @Query("SELECT * FROM knowledge WHERE uid = :uid") suspend fun byUid(uid: String): KnowledgeEntity?
    @Query("SELECT k.* FROM knowledge k JOIN knowledge_fts ON k.id = knowledge_fts.rowid WHERE knowledge_fts MATCH :match AND k.deleted = 0 LIMIT :limit")
    suspend fun search(match: String, limit: Int): List<KnowledgeEntity>
    @Query("SELECT * FROM knowledge") suspend fun all(): List<KnowledgeEntity>
    @Query("SELECT * FROM knowledge WHERE source = :source") suspend fun bySource(source: String): List<KnowledgeEntity>
    @Query("SELECT * FROM knowledge WHERE source != :source") suspend fun exceptSource(source: String): List<KnowledgeEntity>
    @Query("DELETE FROM knowledge WHERE uid = :uid") suspend fun deleteByUid(uid: String): Int
    @RawQuery suspend fun raw(q: SupportSQLiteQuery): List<KnowledgeEntity>
}

@Dao
interface VectorDao {
    @Upsert suspend fun upsert(v: VectorEntity)
    @Query("SELECT * FROM vectors WHERE ownerType = :type") suspend fun ofType(type: String): List<VectorEntity>
    @Query("SELECT * FROM vectors WHERE ownerType = :type AND ownerUid = :uid") suspend fun get(type: String, uid: String): VectorEntity?
    @Query("DELETE FROM vectors WHERE ownerType = :type AND ownerUid = :uid") suspend fun delete(type: String, uid: String)
}

@Dao
interface HabitStatDao {
    @Query("SELECT * FROM habit_stats WHERE actionKey = :key AND hour = :hour") suspend fun get(key: String, hour: Int): HabitStat?
    @Upsert suspend fun upsert(s: HabitStat)
    @Query("SELECT * FROM habit_stats WHERE hour = :hour ORDER BY count DESC LIMIT :limit") suspend fun topAt(hour: Int, limit: Int): List<HabitStat>
    @Query("SELECT SUM(count) FROM habit_stats WHERE actionKey = :key") suspend fun total(key: String): Int?
    @Query("SELECT * FROM habit_stats") suspend fun all(): List<HabitStat>
}
