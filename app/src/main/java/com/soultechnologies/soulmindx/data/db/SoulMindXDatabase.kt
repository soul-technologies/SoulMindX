package com.soultechnologies.soulmindx.data.db

import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase

@Entity(
    tableName = "projects",
    indices = [Index("updatedAt")]
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val folderName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "sessions",
    indices = [
        Index("updatedAt"),
        Index(value = ["kind", "isArchived", "isPinned", "updatedAt"]),
        Index("projectId")
    ]
)
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val kind: String, // CODE or CHAT
    val projectId: String? = null,
    val agentId: String? = null,
    val modelOverride: String? = null,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    // Composite index fixes the full-table sort found in the audit.
    indices = [
        Index(value = ["sessionId", "createdAt"]),
        Index("sessionId")
    ]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String, // USER, ASSISTANT, SYSTEM, TOOL
    val text: String,
    val thinking: String = "",
    val thinkingMs: Long = 0L,
    val latencyMs: Long = 0L,
    val tokenEstimate: Int = 0,
    val modelUsed: String = "",
    val toolsJson: String = "[]",
    val isError: Boolean = false,
    val isSaved: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "memories",
    indices = [
        Index(value = ["scope", "projectId"]),
        Index("isPinned"),
        Index("updatedAt")
    ]
)
data class MemoryEntity(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    val scope: String, // SHARED, CODE, CHAT, PROJECT
    val folder: String, // PROFILE, PREFERENCE, PROJECT, DECISION, FACT
    val projectId: String? = null,
    val triggers: String = "",
    val isPinned: Boolean = false,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chat_agents",
    indices = [Index("updatedAt")]
)
data class ChatAgentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val tone: String = "Balanced",
    val useMemory: Boolean = true,
    val isBuiltIn: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "automations",
    indices = [Index("enabled"), Index("nextRunAt")]
)
data class AutomationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val frequency: String, // ONCE, HOURLY, DAILY, MANUAL
    val targetKind: String, // CODE or CHAT
    val projectId: String? = null,
    val enabled: Boolean = true,
    val lastRunAt: Long? = null,
    val lastStatus: String = "Ready",
    val nextRunAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Database(
    entities = [
        ProjectEntity::class,
        SessionEntity::class,
        MessageEntity::class,
        MemoryEntity::class,
        ChatAgentEntity::class,
        AutomationEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class SoulMindXDatabase : RoomDatabase() {
    abstract fun dao(): SoulMindXDao
}
