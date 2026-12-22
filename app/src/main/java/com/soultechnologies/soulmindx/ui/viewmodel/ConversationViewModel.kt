package com.soultechnologies.soulmindx.ui.viewmodel
import com.soultechnologies.soulmindx.ui.i18n.tf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.AiStreamEvent
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.core.ReplyLanguage
import com.soultechnologies.soulmindx.ai.LocalToolSelection
import com.soultechnologies.soulmindx.core.badge
import com.soultechnologies.soulmindx.core.ToolActivity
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
import com.soultechnologies.soulmindx.ui.i18n.t

data class StreamState(
    val isStreaming: Boolean = false,
    val sessionId: String? = null,
    val text: String = "",
    val thinking: String = "",
    val elapsedMs: Long = 0L,
    val tools: List<ToolActivity> = emptyList(),
    /** "Loading model", "Processing conversation", "Generating" - what the engine is doing now. */
    val status: String = ""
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

    /** App names the fast path wants him to pick from, shown as chips under the reply. */
    val suggestions = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())

    fun pickSuggestion(name: String) {
        suggestions.value = emptyList()
        sendMessage(name)
    }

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

    init {
        // The persona he made active in Settings is the one a conversation starts with, so the
        // prompt the model is given is the one he chose rather than whichever row came first.
        viewModelScope.launch {
            val active = settingsFlow.value.activeProfileId
            if (active.isNotBlank()) _selectedAgentId.value = active
        }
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
            _snackbar.tryEmit(if (archived) t("Archived conversation") else t("Restored conversation"))
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            if (_streamState.value.sessionId == sessionId) stopStreaming()
            repo.deleteSession(sessionId)
            if (_selectedSessionId.value == sessionId) _selectedSessionId.value = null
            _snackbar.tryEmit(t("Deleted conversation"))
        }
    }

    fun toggleSaveMessage(message: MessageEntity) {
        viewModelScope.launch {
            repo.toggleSavedMessage(message)
            _snackbar.tryEmit(if (message.isSaved) "Removed bookmark" else "Saved answer")
        }
    }

    fun sendMessage(overrideText: String? = null) {
        suggestions.value = emptyList()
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
                _snackbar.tryEmit(t("Could not save message. Check storage."))
                return@launch
            }

            // The phone answers a device command itself, so "افتح فيسبوك" opens Facebook even on
            // a model that cannot call tools. Same approval gate as any other tool call.
            val command = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(container.context, text)
            // He reads this log to understand his own app, so the fast path says what it decided:
            // a silent null is indistinguishable from code that never ran.
            AppLogger.info(
                "FastPath",
                if (command == null) {
                    "no match for \"${text.take(80)}\": handing the sentence to the model"
                } else {
                    "matched ${command.name} -> ${command.target}" +
                        (if (command.candidates.isEmpty()) "" else " (asking between ${command.candidates.joinToString(", ")})")
                }
            )
            if (command != null) {
                val decision = container.toolApproval.gate(
                    currentSettings.permissionMode,
                    interactive = true
                )(
                    com.soultechnologies.soulmindx.ai.ToolSpec(command.name, command.description, "{}"),
                    com.soultechnologies.soulmindx.ai.ToolCall(
                        id = "fast-" + java.util.UUID.randomUUID(),
                        name = command.name,
                        argumentsJson = command.argumentsJson
                    )
                )
                when (decision) {
                    com.soultechnologies.soulmindx.ai.ApprovalDecision.APPROVED -> {
                        val result = runCatching { command.run() }.getOrElse {
                            tf("I cannot carry out the request: %s", it.message ?: t("unknown error"))
                        }
                        repo.addMessage(
                            sessionId, MessageRole.ASSISTANT, result,
                            modelUsed = t("On this phone")
                        )
                        suggestions.value = command.candidates
                        return@launch
                    }
                    com.soultechnologies.soulmindx.ai.ApprovalDecision.REFUSED -> {
                        repo.addMessage(
                            sessionId, MessageRole.ASSISTANT, t("I will not do it without your approval."),
                            modelUsed = t("On this phone"), isError = true
                        )
                        return@launch
                    }
                    com.soultechnologies.soulmindx.ai.ApprovalDecision.PENDING -> {
                        repo.addMessage(
                            sessionId, MessageRole.ASSISTANT,
                            t("This request is waiting for your approval, then I carry on."),
                            modelUsed = t("On this phone"), isError = true
                        )
                        return@launch
                    }
                }
            }

            // Ollama runs on a computer. On the phone, 127.0.0.1 is the phone itself, where no
            // Ollama exists, so say that instead of dialling 127.0.0.1:8080 and reporting a
            // connection failure as if it were the model's fault.
            val loopback = baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost") ||
                baseUrl.contains("0.0.0.0")
            val plainHttpLan = baseUrl.startsWith("http://") && !loopback
            if (provider == ProviderKind.LOCAL_OLLAMA && plainHttpLan) {
                repo.addMessage(
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    text = t("This address is http on the local network, and Android in this build refuses unencrypted connections. Use https, a tunnel that serves https, or run the model on the phone."),
                    modelUsed = provider.badge(model),
                    isError = true
                )
                return@launch
            }
            if (provider == ProviderKind.LOCAL_OLLAMA && loopback) {
                repo.addMessage(
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    text = t("Ollama runs on a computer. 127.0.0.1 on the phone means the phone itself, and there is no Ollama server there. Put the computer's address in Settings, or use the model on the phone from the GGUF page."),
                    modelUsed = provider.badge(model),
                    isError = true
                )
                return@launch
            }

            if (provider.requiresApiKey && apiKey.isBlank()) {
                val hint = t("No API key is configured for this provider. Open Settings, Providers, to add your key or switch to a local endpoint.") +
                    " (${provider.displayName})"
                repo.addMessage(sessionId, MessageRole.ASSISTANT, hint, isError = true, modelUsed = provider.badge(model))
                return@launch
            }

            // Twenty full messages go to the model on every turn, and on a 4 GB phone that is
            // both the wait before the first word and the reason answers drift: old turns outrank
            // the one he just wrote. Twelve, each cut to a sane size.
            // The on-device model runs with a 2048-token context, and Arabic costs about a token
            // per 1.5 characters: twelve long turns overflow it, llama.cpp drops the front, and
            // the front is the system prompt with the persona and the language rule. That is the
            // muddled answer. The cloud models have a bigger window and can take more.
            val local = provider == ProviderKind.ON_DEVICE
            val turns = if (local) LOCAL_HISTORY_MESSAGES else HISTORY_MESSAGES
            val chars = if (local) LOCAL_HISTORY_MESSAGE_CHARS else HISTORY_MESSAGE_CHARS
            val history = repo.getMessagesOnce(sessionId)
                .filter { !it.isError }
                .takeLast(turns)
                .map { msg ->
                    AiPromptMessage(
                        role = runCatching { MessageRole.valueOf(msg.role) }.getOrDefault(MessageRole.USER),
                        content = msg.text.take(chars)
                    )
                }

            val systemPrompt = buildSystemPrompt(
                currentSettings.activeProjectId,
                currentSettings.globalInstructions,
                currentSettings.permissionMode,
                text,
                memoryEnabled = if (kind == ConversationKind.CODE) currentSettings.memoryEnabledForCode else currentSettings.memoryEnabledForChat,
                compact = provider == ProviderKind.ON_DEVICE
            )

            val startedAt = System.currentTimeMillis()
            // One redraw per window instead of one per token: a Compose recomposition for every
            // delta is what made a long answer crawl on his phone.
            val redraw = com.soultechnologies.soulmindx.core.StreamCoalescer()
            val accumulatedText = StringBuilder()
            val accumulatedThinking = StringBuilder()
            val toolActivities = mutableListOf<ToolActivity>()
            var finished = false
            val projectFolder = repo.getProject(currentSettings.activeProjectId)?.folderName ?: "starter-app"
            val registry = container.builtinTools.build(projectFolder, currentSettings.permissionMode)
            _streamState.value = StreamState(isStreaming = true, sessionId = sessionId)

            // The on-device engine reports its own stages, so a long load is never a blank wait.
            val statusWatch = launch {
                container.localTransport.status.collect { stage ->
                    if (_streamState.value.isStreaming) {
                        _streamState.value = _streamState.value.copy(status = stage)
                    }
                }
            }
            try {
            container.chatEngine.run(
                AiRequestConfig(
                    kind = provider,
                    baseUrl = baseUrl,
                    model = model,
                    apiKey = apiKey,
                    systemPrompt = systemPrompt,
                    messages = history
                ),
                registry,
                toolOrder = if (provider == ProviderKind.ON_DEVICE) localToolOrder() else emptyList(),
                toolLimit = if (provider == ProviderKind.ON_DEVICE) LocalToolSelection.LIMIT else Int.MAX_VALUE
            ).collect { event ->
                when (event) {
                    is ChatEvent.Text -> {
                        accumulatedText.append(event.delta)
                        if (redraw.shouldEmit(System.currentTimeMillis())) {
                            _streamState.value = _streamState.value.copy(
                                text = accumulatedText.toString(),
                                elapsedMs = System.currentTimeMillis() - startedAt
                            )
                        }
                    }
                    is ChatEvent.Thinking -> {
                        accumulatedThinking.append(event.delta)
                        if (redraw.shouldEmit(System.currentTimeMillis())) {
                            _streamState.value = _streamState.value.copy(
                                thinking = accumulatedThinking.toString(),
                                elapsedMs = System.currentTimeMillis() - startedAt
                            )
                        }
                    }
                    is ChatEvent.ToolStarted -> {
                        toolActivities += ToolActivity(
                            name = event.call.name,
                            target = event.call.argumentsJson.take(120),
                            summary = t("Running")
                        )
                        _streamState.value = _streamState.value.copy(tools = toolActivities.toList())
                    }
                    is ChatEvent.ToolFinished -> {
                        val index = toolActivities.indexOfLast { it.name == event.result.name }
                        if (index >= 0) {
                            toolActivities[index] = toolActivities[index].copy(
                                summary = event.result.content.lineSequence().firstOrNull()?.take(160)
                                    ?: if (event.result.isError) t("Failed") else t("Done"),
                                isError = event.result.isError
                            )
                        }
                        _streamState.value = _streamState.value.copy(tools = toolActivities.toList())
                    }
                    is ChatEvent.AssistantTurn -> Unit
                    is ChatEvent.Done -> {
                        _streamState.value = StreamState()
                        finished = true
                    }
                    is ChatEvent.Failed -> {
                        _streamState.value = StreamState()
                        repo.addMessage(
                            sessionId = sessionId,
                            role = MessageRole.ASSISTANT,
                            text = event.message,
                            modelUsed = provider.badge(model),
                            isError = true,
                            tools = toolActivities.toList()
                        )
                        _snackbar.tryEmit(event.message)
                    }
                }
            }
            if (finished) {
                // One bounded re-ask when the answer came back in the wrong script. The rule is
                // in the prompt already; a small model can still ignore it, and showing him an
                // Arabic answer to an English question is worse than one more request.
                if (ReplyLanguage.mismatched(text, accumulatedText.toString())) {
                    AppLogger.info(
                        "ReplyLanguage",
                        "answer came back in the wrong script for \"${text.take(60)}\"; asking once more"
                    )
                    accumulatedText.clear()
                    accumulatedThinking.clear()
                    _streamState.value = StreamState(isStreaming = true, sessionId = sessionId)
                    runCatching {
                        container.chatEngine.run(
                            AiRequestConfig(
                                kind = provider,
                                baseUrl = baseUrl,
                                model = model,
                                apiKey = apiKey,
                                systemPrompt = systemPrompt + "\n" + ReplyLanguage.retryNote(text),
                                messages = history
                            ),
                            registry,
                            toolOrder = if (provider == ProviderKind.ON_DEVICE) localToolOrder() else emptyList(),
                            toolLimit = if (provider == ProviderKind.ON_DEVICE) LocalToolSelection.LIMIT else Int.MAX_VALUE
                        ).collect { event ->
                            when (event) {
                                is ChatEvent.Text -> {
                                    accumulatedText.append(event.delta)
                                    _streamState.value = _streamState.value.copy(text = accumulatedText.toString())
                                }
                                is ChatEvent.Thinking -> accumulatedThinking.append(event.delta)
                                is ChatEvent.Done -> _streamState.value = StreamState()
                                is ChatEvent.Failed -> AppLogger.warn("ReplyLanguage", event.message)
                                else -> Unit
                            }
                        }
                    }
                    _streamState.value = StreamState()
                }
                repo.addMessage(
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    text = accumulatedText.toString().ifBlank { t("(No response text returned.)") },
                    thinking = accumulatedThinking.toString(),
                    thinkingMs = if (accumulatedThinking.isNotEmpty()) System.currentTimeMillis() - startedAt else 0L,
                    latencyMs = System.currentTimeMillis() - startedAt,
                    modelUsed = provider.badge(model, localSpeed(provider)) + localTiming(provider),
                    tools = toolActivities.toList()
                )
            }
            } finally {
                statusWatch.cancel()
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
        memoryEnabled: Boolean,
        compact: Boolean = false
    ): String {
        val sb = StringBuilder()
        val agent = agents.value.firstOrNull { it.id == _selectedAgentId.value }
        sb.appendLine("You are ${AppBranding.APP_NAME}, an intelligent Android ${if (kind == ConversationKind.CODE) "coding" else "chat"} assistant.")
        // The language rule used to sit here, at the top, where the Arabic persona buried it and
        // an English message came back in Arabic. It is the last line of the prompt now.
        if (agent != null && agent.instructions.isNotBlank()) {
            // A 1.7B model on a phone reads a page of instructions slowly and answers worse for
            // it, so the local prompt keeps the first couple of lines and drops the rest.
            val instructions = if (compact) agent.instructions.take(260) else agent.instructions
            sb.appendLine("Agent (${agent.name}, tone: ${agent.tone}): $instructions")
        }
        if (globalInstructions.isNotBlank()) {
            sb.appendLine("User instructions: $globalInstructions")
        }
        if (kind == ConversationKind.CODE) {
            sb.appendLine("Permission mode: ${permissionMode.label} — ${permissionMode.summary}")
            val project = repo.getProject(projectId)
            if (project != null) {
                sb.appendLine("Active project: ${project.name}")
                if (!compact) sb.appendLine(container.workspaceManager.summarizeContext(project.folderName))
            }
        }
        if (memoryEnabled && (agent?.useMemory != false)) {
            val memories = repo.buildMemoryContext(kind, projectId, query)
            if (memories.isNotEmpty()) {
                sb.appendLine("Relevant saved memory:")
                val kept = if (compact) memories.take(2) else memories.take(4)
                kept.forEach {
                    val body = if (compact) it.content.take(140) else it.content.take(240)
                    sb.appendLine("- [${it.folder}] ${it.title}: $body")
                }
            }
        }
        val mcpSummary = if (compact) "" else container.mcpRepository.summarizeToolsForPrompt()
        if (mcpSummary.isNotBlank()) {
            sb.appendLine(mcpSummary)
        }
        // Last, and pinned to this message. A small model follows the language of the prompt it
        // read rather than the language of what he typed, and the persona above is in Arabic, so
        // the rule that decides the answer's language comes last and says it outranks the rest.
        sb.appendLine(ReplyLanguage.promptTail(query))
        return sb.toString().trim()
    }

    private companion object {
        /** How much of the conversation goes to the model: enough for context, small enough to answer fast. */
        const val HISTORY_MESSAGES = 12
        const val HISTORY_MESSAGE_CHARS = 2400
        /** Six short turns fit the on-device window with the system prompt still inside it. */
        const val LOCAL_HISTORY_MESSAGES = 6
        const val LOCAL_HISTORY_MESSAGE_CHARS = 400
    }

    override fun onCleared() {
        streamJob?.cancel()
        AppLogger.info("ConversationViewModel", "Cleared $kind ViewModel")
        super.onCleared()
    }

    /** The order the on-device model is given its eight tools in: what he asks a phone for. */
    private fun localToolOrder(): List<String> =
        if (kind == ConversationKind.CODE) LocalToolSelection.codeOrder() else LocalToolSelection.chatOrder()

    /** The speed of the run that just finished, for the reply card. Cloud runs report nothing. */
    private fun localSpeed(provider: ProviderKind): Double =
        if (provider == ProviderKind.ON_DEVICE) container.localTransport.lastRun?.tokensPerSecond ?: 0.0 else 0.0

    /** First word and total, measured on this phone, small enough to sit under the reply. */
    private fun localTiming(provider: ProviderKind): String {
        if (provider != ProviderKind.ON_DEVICE) return ""
        val run = container.localTransport.lastRun ?: return ""
        val fmt = java.util.Locale.US
        return tf(
            " · first word %ss of %ss",
            String.format(fmt, "%.1f", run.firstTokenSeconds),
            String.format(fmt, "%.1f", run.seconds)
        )
    }
}
