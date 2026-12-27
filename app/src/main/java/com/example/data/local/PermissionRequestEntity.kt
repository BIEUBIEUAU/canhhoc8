package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "permission_requests",
    foreignKeys = [
        ForeignKey(
            entity = StudySessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId"), Index("dateKey")]
)
data class PermissionRequestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val dateKey: String,
    val reason: String,
    val startedAtMs: Long,
    val returnedAtMs: Long? = null,
    val allowedSec: Long = 600L,
    val actualSec: Long = 0L,
    val overtimeSec: Long = 0L,
    val exceededLimit: Boolean = false,
)
