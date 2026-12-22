package com.soultechnologies.soulmindx.ui.viewmodel
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.automation.AutomationWorker
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.AutomationFrequency
import com.soultechnologies.soulmindx.core.ChatDensity
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MemoryFolder
import com.soultechnologies.soulmindx.core.MemoryScope
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.core.ThemeMode
import com.soultechnologies.soulmindx.core.ThemePalette
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import com.soultechnologies.soulmindx.data.db.ChatAgentEntity
import com.soultechnologies.soulmindx.data.db.MemoryEntity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import com.soultechnologies.soulmindx.core.AppLanguage

data class ProviderTestState(
    val testingKind: ProviderKind? = null,
    val statusByKind: Map<ProviderKind, String> = emptyMap()
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val settingsRepo = container.settings
    private val repo = container.repository
    private val keyVault = container.keyVault

    val settings = settingsRepo.settings
    val configuredProviders = keyVault.configuredProviders
    val diagnostics = AppLogger.entries

    val memories: StateFlow<List<MemoryEntity>> = repo.observeMemories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val agents: StateFlow<List<ChatAgentEntity>> = repo.observeAgents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val automations: StateFlow<List<AutomationEntity>> = repo.observeAutomations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedMessages = repo.observeSavedMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _testState = MutableStateFlow(ProviderTestState())
    val testState: StateFlow<ProviderTestState> = _testState.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    fun getStoredKey(kind: ProviderKind): String = keyVault.getApiKey(kind)
    fun getStoredBaseUrl(kind: ProviderKind): String = keyVault.getBaseUrlOverride(kind)
    fun getStoredModel(kind: ProviderKind): String = keyVault.getModelOverride(kind)

    fun saveProviderConfig(
        kind: ProviderKind,
        apiKey: String,
        baseUrl: String,
        model: String,
        setActive: Boolean
    ) {
        viewModelScope.launch {
            // The key field starts blank and masked, so an empty field means "leave it alone",
            // not "delete my key".
            if (apiKey.isNotBlank()) keyVault.setApiKey(kind, apiKey)
            keyVault.setBaseUrlOverride(kind, baseUrl)
            keyVault.setModelOverride(kind, model)
            if (setActive) {
                settingsRepo.updateProvider(kind, model.ifBlank { kind.defaultModel }, baseUrl)
            }
            _snackbar.tryEmit(tf("Saved %s", kind.displayName))
        }
    }

    fun selectActiveProvider(kind: ProviderKind) {
        viewModelScope.launch {
            val model = keyVault.getModelOverride(kind).ifBlank { kind.defaultModel }
            val url = keyVault.getBaseUrlOverride(kind)
            settingsRepo.updateProvider(kind, model, url)
        }
    }

    fun testProvider(kind: ProviderKind, apiKey: String, baseUrl: String) {
        viewModelScope.launch {
            _testState.value = _testState.value.copy(testingKind = kind)
            val result = container.aiClient.testConnection(kind, baseUrl, apiKey)
            val label = result.getOrElse { "Failed: ${it.message}" }
            _testState.value = ProviderTestState(
                testingKind = null,
                statusByKind = _testState.value.statusByKind + (kind to label)
            )
        }
    }

    fun updateThemeMode(mode: ThemeMode) = viewModelScope.launch { settingsRepo.updateThemeMode(mode) }
    fun updatePalette(palette: ThemePalette) = viewModelScope.launch { settingsRepo.updatePalette(palette) }
    fun updateDensity(density: ChatDensity) = viewModelScope.launch { settingsRepo.updateDensity(density) }
    fun updateCollapseThinking(v: Boolean) = viewModelScope.launch { settingsRepo.updateCollapseThinking(v) }
    fun updatePermissionMode(m: PermissionMode) = viewModelScope.launch { settingsRepo.updatePermissionMode(m) }
    fun updateGlobalInstructions(s: String) = viewModelScope.launch { settingsRepo.updateGlobalInstructions(s) }
    fun updateMemoryChat(v: Boolean) = viewModelScope.launch { settingsRepo.updateMemoryChat(v) }
    fun updateMemoryCode(v: Boolean) = viewModelScope.launch { settingsRepo.updateMemoryCode(v) }
    fun updateStreaming(v: Boolean) = viewModelScope.launch { settingsRepo.updateStreaming(v) }
    fun updateAppLock(v: Boolean) = viewModelScope.launch { settingsRepo.updateAppLock(v) }
    fun updateLanguage(language: AppLanguage) = viewModelScope.launch { settingsRepo.updateLanguage(language) }

    fun saveMemory(
        id: String? = null,
        title: String,
        content: String,
        scope: MemoryScope,
        folder: MemoryFolder,
        triggers: String,
        pinned: Boolean
    ) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            repo.upsertMemory(
                id = id,
                title = title,
                content = content,
                scope = scope,
                folder = folder,
                projectId = settings.value.activeProjectId,
                triggers = triggers,
                isPinned = pinned
            )
            _snackbar.tryEmit(t("Memory saved"))
        }
    }

    fun deleteMemory(id: String) = viewModelScope.launch {
        repo.deleteMemory(id)
        _snackbar.tryEmit(t("Memory deleted"))
    }

    fun createAgent(name: String, description: String, instructions: String, tone: String, useMemory: Boolean) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repo.upsertAgent(name, description, instructions, tone, useMemory)
            _snackbar.tryEmit(t("Agent created"))
        }
    }

    fun deleteAgent(id: String) = viewModelScope.launch {
        repo.deleteAgent(id)
        _snackbar.tryEmit(t("Persona deleted"))
    }

    /** Saves the edits he made to a persona, keeping its id so the active pick stays valid. */
    fun updateAgent(
        existing: com.soultechnologies.soulmindx.data.db.ChatAgentEntity,
        name: String,
        persona: String,
        prompt: String
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repo.saveAgent(
                existing.copy(
                    name = name,
                    description = persona,
                    instructions = prompt,
                    isBuiltIn = false
                )
            )
            _snackbar.tryEmit(t("Persona saved"))
        }
    }

    fun duplicateAgent(agent: com.soultechnologies.soulmindx.data.db.ChatAgentEntity) = viewModelScope.launch {
        repo.duplicateAgent(agent)
        _snackbar.tryEmit(t("Persona duplicated"))
    }

    fun saveAutomation(title: String, prompt: String, frequency: AutomationFrequency, targetKind: ConversationKind) {
        if (title.isBlank() || prompt.isBlank()) return
        viewModelScope.launch {
            val entity = AutomationEntity(
                id = UUID.randomUUID().toString(),
                title = title.trim(),
                prompt = prompt.trim(),
                frequency = frequency.name,
                targetKind = targetKind.name,
                projectId = if (targetKind == ConversationKind.CODE) settings.value.activeProjectId else null,
                enabled = true,
                lastStatus = tf("Scheduled (%s)", frequency.label),
                nextRunAt = computeNextRun(frequency)
            )
            repo.upsertAutomation(entity)
            AutomationWorker.schedule(container.context, entity)
            _snackbar.tryEmit(t("Automation scheduled"))
        }
    }

    fun toggleAutomation(entity: AutomationEntity) = viewModelScope.launch {
        val nextEnabled = !entity.enabled
        val updated = entity.copy(
            enabled = nextEnabled,
            lastStatus = if (nextEnabled) t("Active") else t("Paused"),
            updatedAt = System.currentTimeMillis()
        )
        repo.upsertAutomation(updated)
        if (nextEnabled) {
            AutomationWorker.schedule(container.context, updated)
        } else {
            AutomationWorker.cancel(container.context, entity.id)
        }
    }

    /** Runs the automation once, right now, in the background — the same worker the schedule uses. */
    fun runAutomationNow(entity: AutomationEntity) = viewModelScope.launch {
        AutomationWorker.runOnce(container.context, entity)
        _snackbar.tryEmit(tf("Running \"%s\" now", entity.title))
    }

    fun deleteAutomation(id: String) = viewModelScope.launch {
        AutomationWorker.cancel(container.context, id)
        repo.deleteAutomation(id)
        _snackbar.tryEmit(t("Automation deleted"))
    }

    fun clearDiagnostics() {
        AppLogger.clear()
        _snackbar.tryEmit(t("Diagnostics log cleared"))
    }

    private fun computeNextRun(frequency: AutomationFrequency): Long? {
        val now = System.currentTimeMillis()
        return when (frequency) {
            AutomationFrequency.ONCE -> now + 3_600_000L
            AutomationFrequency.HOURLY -> now + 3_600_000L
            AutomationFrequency.DAILY -> now + 86_400_000L
            AutomationFrequency.MANUAL -> null
        }
    }
}
