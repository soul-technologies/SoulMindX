package com.soultechnologies.soulmindx.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SoulMindXDao {
    // Projects
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun getProject(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteProject(id: String)

    // Sessions
    @Query("SELECT * FROM sessions WHERE kind = :kind AND isArchived = :archived ORDER BY isPinned DESC, updatedAt DESC")
    fun observeSessions(kind: String, archived: Boolean = false): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE id = :id LIMIT 1")
    suspend fun getSession(id: String): SessionEntity?

    @Query("SELECT COUNT(*) FROM sessions")
    suspend fun countSessions(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: SessionEntity)

    @Query("UPDATE sessions SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun renameSession(id: String, title: String, updatedAt: Long)

    @Query("UPDATE sessions SET isPinned = :pinned WHERE id = :id")
    suspend fun setSessionPinned(id: String, pinned: Boolean)

    @Query("UPDATE sessions SET isArchived = :archived WHERE id = :id")
    suspend fun setSessionArchived(id: String, archived: Boolean)

    @Query("UPDATE sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchSession(id: String, updatedAt: Long)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    // Messages (served via composite index sessionId, createdAt)
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    fun observeMessages(sessionId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    suspend fun getMessagesOnce(sessionId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE isSaved = 1 ORDER BY createdAt DESC")
    fun observeSavedMessages(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query("UPDATE messages SET isSaved = :saved WHERE id = :id")
    suspend fun setMessageSaved(id: String, saved: Boolean)

    @Query("DELETE FROM messages WHERE sessionId = :sessionId AND createdAt >= :fromTimestamp")
    suspend fun deleteMessagesFrom(sessionId: String, fromTimestamp: Long)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteMessage(id: String)

    // Memories
    @Query("SELECT * FROM memories ORDER BY isPinned DESC, updatedAt DESC")
    fun observeMemories(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE enabled = 1 ORDER BY isPinned DESC, updatedAt DESC")
    suspend fun getEnabledMemoriesOnce(): List<MemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(memory: MemoryEntity)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteMemory(id: String)

    // Chat agents
    @Query("SELECT * FROM chat_agents ORDER BY isBuiltIn DESC, updatedAt DESC")
    fun observeAgents(): Flow<List<ChatAgentEntity>>

    @Query("SELECT COUNT(*) FROM chat_agents")
    suspend fun countAgents(): Int

    @Query("SELECT * FROM chat_agents WHERE id = :id LIMIT 1")
    suspend fun agentById(id: String): ChatAgentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgent(agent: ChatAgentEntity)

    @Query("DELETE FROM chat_agents WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustomAgent(id: String)

    /** His personas are his: a built-in one can be deleted too, since he can always make another. */
    @Query("DELETE FROM chat_agents WHERE id = :id")
    suspend fun deleteAgent(id: String)

    // Automations
    @Query("SELECT * FROM automations ORDER BY enabled DESC, updatedAt DESC")
    fun observeAutomations(): Flow<List<AutomationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAutomation(automation: AutomationEntity)

    @Update
    suspend fun updateAutomation(automation: AutomationEntity)

    @Query("DELETE FROM automations WHERE id = :id")
    suspend fun deleteAutomation(id: String)
}
