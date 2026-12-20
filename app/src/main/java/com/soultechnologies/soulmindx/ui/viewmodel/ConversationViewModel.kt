package com.soultechnologies.soulmindx.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.AiStreamEvent
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.data.db.ChatAgentEntity
import com.soultechnologies.soulmindx.data.db.MessageEntity
import com.soultechnologies.soulmindx.data.db.ProjectEntity
import com.soultechnologies.soulmindx.data.db.SessionEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StreamState(
    val isStreaming: Boolean = false,
    val sessionId: String? = null,
    val text: String = "",
    val thinking: String = "",
    val elapsedMs: Long = 0L
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConversationViewModel(
    private val container: AppContainer,
    val kind: ConversationKind
) : ViewModel() {

    private val repo = container.repository
    private val settingsFlow = container.settings.settings
    private val keyVault = container.keyVault

    private val _selectedSessionId = MutableStateFlow<String?>(null)
    val selectedSessionId: StateFlow<String?> = _selectedSessionId.asStateFlow()

    private val _selectedAgentId = MutableStateFlow<String?>("agent-general")
    val selectedAgentId: StateFlow<String?> = _selectedAgentId.asStateFlow()

    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _showArchived = MutableStateFlow(false)
    val showArchived: StateFlow<Boolean> = _showArchived.asStateFlow()

    private val _streamState = MutableStateFlow(StreamState())
    val streamState: StateFlow<StreamState> = _streamState.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    private var streamJob: Job? = null

    val settings = settingsFlow
    val configuredProviders = keyVault.configuredProviders

    val projects: StateFlow<List<ProjectEntity>> = repo.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val agents: StateFlow<List<ChatAgentEntity>> = repo.observeAgents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val sessions: StateFlow<List<SessionEntity>> = _showArchived
        .flatMapLatest { archived -> repo.observeSessions(kind, archived) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val messages: StateFlow<List<MessageEntity>> = _selectedSessionId
        .flatMapLatest { sid -> if (sid == null) flowOf(emptyList()) else repo.observeMessages(sid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectSession(id: String?) {
        _selectedSessionId.value = id
    }

    fun selectAgent(id: String) {
        _selectedAgentId.value = id
    }

    fun updateDraft(value: String) {
        _draft.value = value
    }

    fun updateSearch(value: String) {
        _searchQuery.value = value
    }

    fun toggleShowArchived() {
        _showArchived.value = !_showArchived.value
    }

    fun setPermissionMode(mode: PermissionMode) {
        viewModelScope.launch { container.settings.updatePermissionMode(mode) }
    }

    fun startNewSession() {
        stopStreaming()
        _selectedSessionId.value = null
    }

    fun prefillPrompt(text: String) {
        _draft.value = text
    }

    fun renameSession(sessionId: String, title: String) {
        viewModelScope.launch {
            repo.renameSession(sessionId, title)
        }
    }

    fun togglePin(session: SessionEntity) {
        viewModelScope.launch {
            repo.togglePin(session)
        }
    }

    fun archiveSession(sessionId: String, archived: Boolean) {
        viewModelScope.launch {
            repo.setArchived(sessionId, archived)
            if (_selectedSessionId.value == sessionId && archived) {
                _selectedSessionId.value = null
            }
            _snackbar.tryEmit(if (archived) "Archived conversation" else "Restored conversation")
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            if (_streamState.value.sessionId == sessionId) stopStreaming()
            repo.deleteSession(sessionId)
            if (_selectedSessionId.value == sessionId) _selectedSessionId.value = null
            _snackbar.tryEmit("Deleted conversation")
        }
    }

    fun toggleSaveMessage(message: MessageEntity) {
        viewModelScope.launch {
            repo.toggleSavedMessage(message)
            _snackbar.tryEmit(if (message.isSaved) "Removed bookmark" else "Saved answer")
        }
    }

    fun sendMessage(overrideText: String? = null) {
        val text = (overrideText ?: _draft.value).trim()
        if (text.isEmpty() || _streamState.value.isStreaming) return
        if (overrideText == null) _draft.value = ""

        val currentSettings = settingsFlow.value
        val provider = currentSettings.activeProviderKind
        val apiKey = keyVault.getApiKey(provider)
        val baseUrl = keyVault.getBaseUrlOverride(provider).ifBlank { currentSettings.customBaseUrl }
        val model = keyVault.getModelOverride(provider).ifBlank { currentSettings.activeModel }

        streamJob = viewModelScope.launch {
            val sessionId = _selectedSessionId.value ?: run {
                val created = repo.createSession(
                    title = text.take(44),
                    kind = kind,
                    projectId = if (kind == ConversationKind.CODE) currentSettings.activeProjectId else null,
                    agentId = _selectedAgentId.value
                )
                _selectedSessionId.value = created.id
                created.id
            }

            repo.addMessage(sessionId, MessageRole.USER, text).onFailure {
                _snackbar.tryEmit("Could not save message. Check storage.")
                return@launch
            }

            if (provider.requiresApiKey && apiKey.isBlank()) {
                val hint = "No API key is configured for ${provider.displayName}. Open Settings → Providers to add your key or switch to a Local / Ollama endpoint."
                repo.addMessage(sessionId, MessageRole.ASSISTANT, hint, isError = true, modelUsed = model)
                return@launch
            }

            val history = repo.getMessagesOnce(sessionId)
                .filter { !it.isError }
                .takeLast(20)
                .map { msg ->
                    AiPromptMessage(
                        role = runCatching { MessageRole.valueOf(msg.role) }.getOrDefault(MessageRole.USER),
                        content = msg.text
                    )
                }

            val systemPrompt = buildSystemPrompt(
                currentSettings.activeProjectId,
                currentSettings.globalInstructions,
                currentSettings.permissionMode,
                text,
                memoryEnabled = if (kind == ConversationKind.CODE) currentSettings.memoryEnabledForCode else currentSettings.memoryEnabledForChat
            )

            val startedAt = System.currentTimeMillis()
            val accumulatedText = StringBuilder()
            val accumulatedThinking = StringBuilder()
            _streamState.value = StreamState(isStreaming = true, sessionId = sessionId)

            container.aiClient.streamChat(
                AiRequestConfig(
                    kind = provider,
                    baseUrl = baseUrl,
                    model = model,
                    apiKey = apiKey,
                    systemPrompt = systemPrompt,
                    messages = history
                )
            ).collect { event ->
                when (event) {
                    is AiStreamEvent.Delta -> {
                        accumulatedText.append(event.text)
                        _streamState.value = _streamState.value.copy(
                            text = accumulatedText.toString(),
                            elapsedMs = System.currentTimeMillis() - startedAt
                        )
                    }
                    is AiStreamEvent.ToolCallsRequested -> Unit
                    is AiStreamEvent.Thinking -> {
                        accumulatedThinking.append(event.text)
                        _streamState.value = _streamState.value.copy(
                            thinking = accumulatedThinking.toString(),
                            elapsedMs = System.currentTimeMillis() - startedAt
                        )
                    }
                    is AiStreamEvent.Completed -> {
                        _streamState.value = StreamState()
                        repo.addMessage(
                            sessionId = sessionId,
                            role = MessageRole.ASSISTANT,
                            text = event.fullText.ifBlank { "(No response text returned.)" },
                            thinking = event.fullThinking,
                            thinkingMs = if (event.fullThinking.isNotEmpty()) event.latencyMs else 0L,
                            latencyMs = event.latencyMs,
                            modelUsed = model
                        )
                    }
                    is AiStreamEvent.Failed -> {
                        _streamState.value = StreamState()
                        repo.addMessage(
                            sessionId = sessionId,
                            role = MessageRole.ASSISTANT,
                            text = event.message,
                            modelUsed = model,
                            isError = true
                        )
                        _snackbar.tryEmit(event.message)
                    }
                }
            }
        }
    }

    fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        val snapshot = _streamState.value
        if (snapshot.isStreaming && snapshot.sessionId != null && snapshot.text.isNotBlank()) {
            viewModelScope.launch {
                repo.addMessage(
                    sessionId = snapshot.sessionId,
                    role = MessageRole.ASSISTANT,
                    text = snapshot.text + "\n\n_(Generation stopped)_",
                    thinking = snapshot.thinking,
                    latencyMs = snapshot.elapsedMs
                )
            }
        }
        _streamState.value = StreamState()
    }

    fun regenerateLast() {
        val current = messages.value
        val lastUser = current.lastOrNull { it.role == MessageRole.USER.name } ?: return
        val sessionId = _selectedSessionId.value ?: return
        viewModelScope.launch {
            repo.truncateFrom(sessionId, lastUser.createdAt)
            sendMessage(overrideText = lastUser.text)
        }
    }

    private suspend fun buildSystemPrompt(
        projectId: String,
        globalInstructions: String,
        permissionMode: PermissionMode,
        query: String,
        memoryEnabled: Boolean
    ): String {
        val sb = StringBuilder()
        val agent = agents.value.firstOrNull { it.id == _selectedAgentId.value }
        sb.appendLine("You are ${AppBranding.APP_NAME}, an intelligent Android ${if (kind == ConversationKind.CODE) "coding" else "chat"} assistant.")
        if (agent != null && agent.instructions.isNotBlank()) {
            sb.appendLine("Agent (${agent.name}, tone: ${agent.tone}): ${agent.instructions}")
        }
        if (globalInstructions.isNotBlank()) {
            sb.appendLine("User instructions: $globalInstructions")
        }
        if (kind == ConversationKind.CODE) {
            sb.appendLine("Permission mode: ${permissionMode.label} — ${permissionMode.summary}")
            val project = repo.getProject(projectId)
            if (project != null) {
                sb.appendLine("Active project: ${project.name}")
                sb.appendLine(container.workspaceManager.summarizeContext(project.folderName))
            }
        }
        if (memoryEnabled && (agent?.useMemory != false)) {
            val memories = repo.buildMemoryContext(kind, projectId, query)
            if (memories.isNotEmpty()) {
                sb.appendLine("Relevant saved memory:")
                memories.forEach { sb.appendLine("- [${it.folder}] ${it.title}: ${it.content}") }
            }
        }
        val mcpSummary = container.mcpRepository.summarizeToolsForPrompt()
        if (mcpSummary.isNotBlank()) {
            sb.appendLine(mcpSummary)
        }
        return sb.toString().trim()
    }

    override fun onCleared() {
        streamJob?.cancel()
        AppLogger.info("ConversationViewModel", "Cleared $kind ViewModel")
        super.onCleared()
    }
}
