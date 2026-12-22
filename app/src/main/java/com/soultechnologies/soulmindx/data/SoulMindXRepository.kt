package com.soultechnologies.soulmindx.data

import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MemoryFolder
import com.soultechnologies.soulmindx.core.MemoryScope
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.ToolActivity
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import com.soultechnologies.soulmindx.data.db.ChatAgentEntity
import com.soultechnologies.soulmindx.data.db.MemoryEntity
import com.soultechnologies.soulmindx.data.db.MessageEntity
import com.soultechnologies.soulmindx.data.db.ProjectEntity
import com.soultechnologies.soulmindx.data.db.SoulMindXDao
import com.soultechnologies.soulmindx.data.db.SessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class SoulMindXRepository(
    private val dao: SoulMindXDao,
    private val workspaceManager: WorkspaceManager
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun observeProjects(): Flow<List<ProjectEntity>> = dao.observeProjects()
    fun observeSessions(kind: ConversationKind, archived: Boolean = false): Flow<List<SessionEntity>> =
        dao.observeSessions(kind.name, archived)
    fun observeMessages(sessionId: String): Flow<List<MessageEntity>> = dao.observeMessages(sessionId)
    fun observeSavedMessages(): Flow<List<MessageEntity>> = dao.observeSavedMessages()
    fun observeMemories(): Flow<List<MemoryEntity>> = dao.observeMemories()
    fun observeAgents(): Flow<List<ChatAgentEntity>> = dao.observeAgents()

    /** The persona the call is about to be told to be. */
    suspend fun agentById(id: String): ChatAgentEntity? = if (id.isBlank()) null else dao.agentById(id)
    fun observeAutomations(): Flow<List<AutomationEntity>> = dao.observeAutomations()

    suspend fun ensureSeeded() {
        val defaultProject = dao.getProject("default-workspace")
        if (defaultProject == null) {
            workspaceManager.ensureProjectFolder("starter-app", seedStarterFiles = true)
            dao.upsertProject(
                ProjectEntity(
                    id = "default-workspace",
                    name = "Starter Workspace",
                    description = "Built-in local coding workspace with sample Kotlin & web files.",
                    folderName = "starter-app"
                )
            )
        }
        if (dao.countAgents() == 0) {
            builtInAgents().forEach { dao.upsertAgent(it) }
        }
    }

    suspend fun createProject(name: String, description: String): ProjectEntity {
        val safeFolder = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "project" } +
            "-" + UUID.randomUUID().toString().take(4)
        workspaceManager.ensureProjectFolder(safeFolder, seedStarterFiles = true)
        val project = ProjectEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "New Project" },
            description = description.trim(),
            folderName = safeFolder
        )
        dao.upsertProject(project)
        return project
    }

    suspend fun getProject(id: String): ProjectEntity? = dao.getProject(id)

    suspend fun deleteProject(id: String) {
        if (id == "default-workspace") return
        val existing = dao.getProject(id) ?: return
        workspaceManager.deleteProjectFolder(existing.folderName)
        dao.deleteProject(id)
    }

    suspend fun createSession(
        title: String,
        kind: ConversationKind,
        projectId: String? = null,
        agentId: String? = null
    ): SessionEntity {
        val now = System.currentTimeMillis()
        val session = SessionEntity(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifBlank {
                if (kind == ConversationKind.CODE) "New coding task" else "New chat"
            },
            kind = kind.name,
            projectId = projectId,
            agentId = agentId,
            createdAt = now,
            updatedAt = now
        )
        dao.upsertSession(session)
        return session
    }

    suspend fun getSession(id: String): SessionEntity? = dao.getSession(id)
    suspend fun renameSession(id: String, title: String) =
        dao.renameSession(id, title.trim().ifBlank { "Untitled" }, System.currentTimeMillis())
    suspend fun togglePin(session: SessionEntity) = dao.setSessionPinned(session.id, !session.isPinned)
    suspend fun setArchived(id: String, archived: Boolean) = dao.setSessionArchived(id, archived)
    suspend fun deleteSession(id: String) = dao.deleteSession(id)

    suspend fun addMessage(
        sessionId: String,
        role: MessageRole,
        text: String,
        thinking: String = "",
        thinkingMs: Long = 0L,
        latencyMs: Long = 0L,
        modelUsed: String = "",
        tools: List<ToolActivity> = emptyList(),
        isError: Boolean = false
    ): Result<MessageEntity> = runCatching {
        val now = System.currentTimeMillis()
        val entity = MessageEntity(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            role = role.name,
            text = text,
            thinking = thinking,
            thinkingMs = thinkingMs,
            latencyMs = latencyMs,
            tokenEstimate = (text.length / 4).coerceAtLeast(if (text.isBlank()) 0 else 1),
            modelUsed = modelUsed,
            toolsJson = json.encodeToString(tools),
            isError = isError,
            createdAt = now
        )
        dao.upsertMessage(entity)
        dao.touchSession(sessionId, now)
        entity
    }.onFailure { err ->
        AppLogger.error("SoulMindXRepository", "Failed persisting message in session $sessionId", err)
    }

    suspend fun getMessagesOnce(sessionId: String): List<MessageEntity> = dao.getMessagesOnce(sessionId)
    suspend fun toggleSavedMessage(message: MessageEntity) = dao.setMessageSaved(message.id, !message.isSaved)
    suspend fun deleteMessage(id: String) = dao.deleteMessage(id)
    suspend fun truncateFrom(sessionId: String, timestamp: Long) = dao.deleteMessagesFrom(sessionId, timestamp)

    suspend fun buildMemoryContext(kind: ConversationKind, projectId: String?, query: String): List<MemoryEntity> {
        val all = dao.getEnabledMemoriesOnce()
        val lowered = query.lowercase()
        return all.filter { entry ->
            val scopeMatch = when (entry.scope) {
                MemoryScope.SHARED.name -> true
                MemoryScope.CODE.name -> kind == ConversationKind.CODE
                MemoryScope.CHAT.name -> kind == ConversationKind.CHAT
                MemoryScope.PROJECT.name -> entry.projectId == projectId
                else -> true
            }
            if (!scopeMatch) return@filter false
            if (entry.isPinned || entry.triggers.isBlank()) return@filter true
            entry.triggers.split(',').any { kw -> kw.trim().isNotEmpty() && lowered.contains(kw.trim().lowercase()) }
        }.take(10)
    }

    suspend fun upsertMemory(
        id: String? = null,
        title: String,
        content: String,
        scope: MemoryScope,
        folder: MemoryFolder,
        projectId: String?,
        triggers: String,
        isPinned: Boolean
    ) {
        dao.upsertMemory(
            MemoryEntity(
                id = id ?: UUID.randomUUID().toString(),
                title = title.trim(),
                content = content.trim(),
                scope = scope.name,
                folder = folder.name,
                projectId = if (scope == MemoryScope.PROJECT) projectId else null,
                triggers = triggers.trim(),
                isPinned = isPinned,
                enabled = true,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteMemory(id: String) = dao.deleteMemory(id)

    suspend fun upsertAgent(name: String, description: String, instructions: String, tone: String, useMemory: Boolean) {
        dao.upsertAgent(
            ChatAgentEntity(
                id = UUID.randomUUID().toString(),
                name = name.trim(),
                description = description.trim(),
                instructions = instructions.trim(),
                tone = tone,
                useMemory = useMemory,
                isBuiltIn = false,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteCustomAgent(id: String) = dao.deleteCustomAgent(id)

    /** Editing a persona, built-in or not: the row is replaced, so the change is his. */
    suspend fun saveAgent(agent: ChatAgentEntity) = dao.upsertAgent(
        agent.copy(
            name = agent.name.trim(),
            description = agent.description.trim(),
            instructions = agent.instructions.trim(),
            updatedAt = System.currentTimeMillis()
        )
    )

    suspend fun deleteAgent(id: String) = dao.deleteAgent(id)

    /** A copy he can then edit, which is faster than writing the prompt again. */
    suspend fun duplicateAgent(agent: ChatAgentEntity) = dao.upsertAgent(
        agent.copy(
            id = UUID.randomUUID().toString(),
            name = "${agent.name} 2",
            isBuiltIn = false,
            updatedAt = System.currentTimeMillis()
        )
    )

    suspend fun upsertAutomation(automation: AutomationEntity) = dao.upsertAutomation(automation)
    suspend fun deleteAutomation(id: String) = dao.deleteAutomation(id)

    fun decodeTools(toolsJson: String): List<ToolActivity> =
        runCatching { json.decodeFromString<List<ToolActivity>>(toolsJson) }
            .onFailure { AppLogger.warn("SoulMindXRepository", "Malformed tool activity JSON", it) }
            .getOrDefault(emptyList())

    private fun builtInAgents(): List<ChatAgentEntity> = listOf(
        ChatAgentEntity(
            id = "agent-general",
            name = "Regular Chat",
            description = "Balanced assistant for research, writing, and everyday questions.",
            instructions = "Be clear, concise, and practical. Cite reasoning when helpful.",
            tone = "Balanced",
            isBuiltIn = true
        ),
        ChatAgentEntity(
            id = "agent-reviewer",
            name = "Code Reviewer",
            description = "Focuses on bugs, edge cases, performance, and security hygiene.",
            instructions = "Review code critically. Prioritize correctness, security, memory safety, and minimal diffs.",
            tone = "Direct",
            isBuiltIn = true
        ),
        ChatAgentEntity(
            id = "agent-architect",
            name = "System Architect",
            description = "Breaks down app structure, trade-offs, data flow, and clean boundaries.",
            instructions = "Think in systems. Present clear architecture options with pros, cons, and concrete steps.",
            tone = "Structured",
            isBuiltIn = true
        )
    )
}
