package com.soultechnologies.soulmindx.data
import com.soultechnologies.soulmindx.core.LanguageMode

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.AppSettings
import com.soultechnologies.soulmindx.core.ChatDensity
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.core.ThemeMode
import com.soultechnologies.soulmindx.core.ThemePalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.IOException
import com.soultechnologies.soulmindx.core.AppLanguage

private val Context.soulMindXDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AppBranding.SETTINGS_DATASTORE
)

/**
 * Replaces scattered SharedPreferences and eliminates main-thread runBlocking reads.
 * Exposes a reactive, eagerly cached StateFlow<AppSettings>.
 */
class SettingsRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * True once the stored settings have actually been read. Until then [settings] is the cached
     * default, and a decision taken from the default - "the app lock is off" - opens a locked app.
     */
    private val loadedState = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = loadedState

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PALETTE = stringPreferencesKey("palette")
        val CHAT_DENSITY = stringPreferencesKey("chat_density")
        val COLLAPSE_THINKING = booleanPreferencesKey("collapse_thinking")
        val PERMISSION_MODE = stringPreferencesKey("permission_mode")
        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val ACTIVE_MODEL = stringPreferencesKey("active_model")
        val CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val GLOBAL_INSTRUCTIONS = stringPreferencesKey("global_instructions")
        val MEMORY_CHAT = booleanPreferencesKey("memory_chat")
        val MEMORY_CODE = booleanPreferencesKey("memory_code")
        val STREAMING = booleanPreferencesKey("streaming")
        val APP_LOCK = booleanPreferencesKey("app_lock")
        val AUTO_APPROVE_TOOLS = stringSetPreferencesKey("auto_approve_tools")
        val LANGUAGE = stringPreferencesKey("language")
        val RECOGNITION_LANGUAGE = stringPreferencesKey("recognition_language")
        val LANGUAGE_MODE = stringPreferencesKey("language_mode")
        val DETECTED_LANGUAGE = stringPreferencesKey("detected_language")
        val ACTIVE_PROFILE = stringPreferencesKey("active_profile")
    }

    private val stored: Flow<AppSettings> = context.soulMindXDataStore.data
        .catch { err ->
            if (err is IOException) {
                AppLogger.warn("SettingsRepository", "IOException reading DataStore, falling back to defaults", err)
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs ->
            val provider = runCatching {
                ProviderKind.valueOf(prefs[Keys.ACTIVE_PROVIDER] ?: ProviderKind.GEMINI.name)
            }.getOrDefault(ProviderKind.GEMINI)
            AppSettings(
                themeMode = runCatching {
                    ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
                }.getOrDefault(ThemeMode.DARK),
                palette = ThemePalette.fromStored(prefs[Keys.PALETTE]),
                chatDensity = runCatching {
                    ChatDensity.valueOf(prefs[Keys.CHAT_DENSITY] ?: ChatDensity.DEFAULT.name)
                }.getOrDefault(ChatDensity.DEFAULT),
                collapseThinkingByDefault = prefs[Keys.COLLAPSE_THINKING] ?: true,
                permissionMode = runCatching {
                    PermissionMode.valueOf(prefs[Keys.PERMISSION_MODE] ?: PermissionMode.CONFIRM_RISKY.name)
                }.getOrDefault(PermissionMode.CONFIRM_RISKY),
                activeProviderKind = provider,
                activeModel = prefs[Keys.ACTIVE_MODEL] ?: provider.defaultModel,
                customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: "",
                activeProjectId = prefs[Keys.ACTIVE_PROJECT_ID] ?: "default-workspace",
                globalInstructions = prefs[Keys.GLOBAL_INSTRUCTIONS] ?: "",
                memoryEnabledForChat = prefs[Keys.MEMORY_CHAT] ?: true,
                memoryEnabledForCode = prefs[Keys.MEMORY_CODE] ?: true,
                streamingEnabled = prefs[Keys.STREAMING] ?: true,
                appLockEnabled = prefs[Keys.APP_LOCK] ?: false,
                language = runCatching {
                    AppLanguage.valueOf(prefs[Keys.LANGUAGE] ?: AppLanguage.ENGLISH.name)
                }.getOrDefault(AppLanguage.ENGLISH),
                recognitionLanguage = prefs[Keys.RECOGNITION_LANGUAGE] ?: "",
                languageMode = runCatching {
                    LanguageMode.valueOf(prefs[Keys.LANGUAGE_MODE] ?: LanguageMode.MANUAL.name)
                }.getOrDefault(LanguageMode.MANUAL),
                detectedLanguage = prefs[Keys.DETECTED_LANGUAGE] ?: "",
                activeProfileId = prefs[Keys.ACTIVE_PROFILE] ?: ""
            )
        }

    /** The settings the user actually saved, read from DataStore rather than the cached default. */
    val settings: StateFlow<AppSettings> = stored
        .onEach { loadedState.value = true }
        .stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    /**
     * A background worker starts with nothing cached, so the reactive flow would hand it the
     * default value first. This reads the stored settings instead.
     */
    suspend fun current(): AppSettings = stored.first()

    /** Tools he told the app not to ask about again. Empty until he says so, and revocable. */
    suspend fun autoApproveTools(): Set<String> = runCatching {
        context.soulMindXDataStore.data.first()[Keys.AUTO_APPROVE_TOOLS] ?: emptySet()
    }.getOrDefault(emptySet())

    suspend fun setAutoApprove(tool: String, enabled: Boolean) = edit { prefs ->
        val current = prefs[Keys.AUTO_APPROVE_TOOLS].orEmpty()
        prefs[Keys.AUTO_APPROVE_TOOLS] = if (enabled) current + tool else current - tool
    }

    suspend fun updateThemeMode(mode: ThemeMode) = edit { it[Keys.THEME_MODE] = mode.name }
    suspend fun updatePalette(palette: ThemePalette) = edit { it[Keys.PALETTE] = palette.name }
    suspend fun updateDensity(density: ChatDensity) = edit { it[Keys.CHAT_DENSITY] = density.name }
    suspend fun updateCollapseThinking(collapse: Boolean) = edit { it[Keys.COLLAPSE_THINKING] = collapse }
    suspend fun updatePermissionMode(mode: PermissionMode) = edit { it[Keys.PERMISSION_MODE] = mode.name }
    suspend fun updateActiveProject(projectId: String) = edit { it[Keys.ACTIVE_PROJECT_ID] = projectId }
    suspend fun updateGlobalInstructions(text: String) = edit { it[Keys.GLOBAL_INSTRUCTIONS] = text }
    suspend fun updateMemoryChat(enabled: Boolean) = edit { it[Keys.MEMORY_CHAT] = enabled }
    suspend fun updateMemoryCode(enabled: Boolean) = edit { it[Keys.MEMORY_CODE] = enabled }
    suspend fun updateStreaming(enabled: Boolean) = edit { it[Keys.STREAMING] = enabled }
    suspend fun updateAppLock(enabled: Boolean) = edit { it[Keys.APP_LOCK] = enabled }
    suspend fun updateLanguage(language: AppLanguage) = edit { it[Keys.LANGUAGE] = language.name }

    /** Auto detection is his switch, not a behaviour: it starts off and he can turn it off. */
    suspend fun updateLanguageMode(mode: LanguageMode) = edit { it[Keys.LANGUAGE_MODE] = mode.name }

    /** What auto picked, recorded so the screen can show it rather than switch silently. */
    suspend fun updateDetectedLanguage(language: AppLanguage?) = edit { prefs ->
        if (language == null) prefs.remove(Keys.DETECTED_LANGUAGE)
        else prefs[Keys.DETECTED_LANGUAGE] = language.name
    }

    suspend fun updateActiveProfile(id: String) = edit { it[Keys.ACTIVE_PROFILE] = id }

    /** The language the recogniser listens for. Empty means follow the app language. */
    suspend fun updateRecognitionLanguage(language: AppLanguage?) = edit { prefs ->
        if (language == null) {
            prefs.remove(Keys.RECOGNITION_LANGUAGE)
        } else {
            prefs[Keys.RECOGNITION_LANGUAGE] = language.name
        }
    }

    suspend fun updateProvider(kind: ProviderKind, model: String, customBaseUrl: String) = edit {
        it[Keys.ACTIVE_PROVIDER] = kind.name
        it[Keys.ACTIVE_MODEL] = model.ifBlank { kind.defaultModel }
        it[Keys.CUSTOM_BASE_URL] = customBaseUrl.trim()
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        runCatching {
            context.soulMindXDataStore.edit(block)
        }.onFailure { err ->
            AppLogger.error("SettingsRepository", "Failed saving preference", err)
        }
    }
}
