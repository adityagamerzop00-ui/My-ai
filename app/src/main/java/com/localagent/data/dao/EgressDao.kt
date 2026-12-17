package com.localagent.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.localagent.data.entity.EgressLog
import kotlinx.coroutines.flow.Flow

@Dao
interface EgressDao {
    @Insert suspend fun insert(e: EgressLog)
    @Query("SELECT * FROM egress_log ORDER BY createdAt DESC LIMIT :limit") fun observeRecent(limit: Int = 100): Flow<List<EgressLog>>
    @Query("DELETE FROM egress_log WHERE createdAt < :before") suspend fun purgeBefore(before: Long): Int
}
