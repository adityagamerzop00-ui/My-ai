package com.localagent.data.db

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.localagent.data.dao.*
import com.localagent.data.entity.*

@Database(
    entities = [Preference::class, Habit::class, HabitEdge::class, TaskRecord::class,
                TaskStep::class, ScreenObservation::class, RecoveryLog::class, EgressLog::class],
    version = 2,
    exportSchema = true                  // schemas/ folder: keep in git to test migrations
)
@TypeConverters(Converters::class)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun preferences(): PreferenceDao
    abstract fun habits(): HabitDao
    abstract fun tasks(): TaskDao
    abstract fun observations(): ObservationDao
    abstract fun recovery(): RecoveryDao
    abstract fun egress(): EgressDao

    companion object {
        @Volatile private var INSTANCE: AgentDatabase? = null

        fun get(context: Context): AgentDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, AgentDatabase::class.java, "agent.db")
                .apply { DbCrypto.factory(context.applicationContext, "agent.db")?.let { openHelperFactory(it) } }   // SQLCipher (Module 1)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)   // service writes while UI reads
                .addMigrations(*Migrations.ALL)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) { db.execSQL("PRAGMA foreign_keys=ON") }
                })
                .build().also { INSTANCE = it }
        }
    }
}

/** Add each schema change here and bump version; never use fallbackToDestructiveMigration (it wipes user memory). */
object Migrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `egress_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `host` TEXT NOT NULL, `scrubbedQuery` TEXT NOT NULL, `redactions` INTEGER NOT NULL, `blocked` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_egress_log_createdAt` ON `egress_log` (`createdAt`)")
        }
    }
    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
