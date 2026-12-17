package com.localagent.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** What left the device, for the user's privacy view. Never the original query or the answer. */
@Entity(tableName = "egress_log", indices = [Index("createdAt")])
data class EgressLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val host: String,
    val scrubbedQuery: String,
    val redactions: Int,
    val blocked: Boolean,
    val createdAt: Long = System.currentTimeMillis()
)
