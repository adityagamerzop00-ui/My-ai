package com.localagent.data.kb

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Knowledge base for 0.5 (memories, knowledge, vectors, habit stats). A separate file from agent.db so the
 * existing task/habit database needs no migration. WAL, so the service writes while the UI and workers read.
 */
@Database(
    entities = [MemoryEntity::class, MemoryFts::class, KnowledgeEntity::class, KnowledgeFts::class,
                VectorEntity::class, HabitStat::class],
    version = 1,
    exportSchema = true
)
abstract class FridayDatabase : RoomDatabase() {
    abstract fun memories(): MemoryDao
    abstract fun knowledge(): KnowledgeDao
    abstract fun vectors(): VectorDao
    abstract fun habitStats(): HabitStatDao

    companion object {
        const val FILE = "friday_kb.db"
        @Volatile private var INSTANCE: FridayDatabase? = null
        fun get(ctx: Context): FridayDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(ctx.applicationContext, FridayDatabase::class.java, FILE)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build().also { INSTANCE = it }
        }
    }
}
