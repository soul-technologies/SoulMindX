package com.soultechnologies.soulmindx.integrations.telegram
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiProviderClient
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.AiStreamEvent
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.data.KeyVault
import com.soultechnologies.soulmindx.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val Context.telegramDataStore by preferencesDataStore(name = "soulmindx_telegram")

@Serializable
data class TelegramConfig(
    val allowedChatIdsCsv: String = "",
    val systemPrompt: String = "You are SoulMindX responding via Telegram. Be concise and helpful.",
    val autoReplyEnabled: Boolean = true,
    val lastUpdateId: Long = 0L,
    val botUsername: String = ""
)

data class TelegramLogEntry(
    val id: Long,
    val direction: String,
    val chatId: Long,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class TelegramBridgeState(
    val isRunning: Boolean = false,
    val statusText: String = t("Stopped"),
    val botUsername: String = "",
    val logs: List<TelegramLogEntry> = emptyList()
)

/**
 * Real Telegram Bot API client over HTTPS (never logs raw bot tokens).
 */
class TelegramBotClient(private val httpClient: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val baseUrl = "https://api.telegram.org"

    data class BotInfo(val id: Long, val username: String, val firstName: String)
    data class IncomingMessage(val updateId: Long, val chatId: Long, val fromName: String, val text: String)

    suspend fun getMe(token: String): Result<BotInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "Bot token is required" }
            val req = Request.Builder()
                .url("$baseUrl/bot$token/getMe")
                .header("User-Agent", AppBranding.USER_AGENT)
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Telegram HTTP ${resp.code}")
                val root = json.parseToJsonElement(body).jsonObject
                if (root["ok"]?.jsonPrimitive?.contentOrNull != "true") {
                    error(root["description"]?.jsonPrimitive?.contentOrNull ?: "Invalid bot token")
                }
                val result = root["result"]?.jsonObject ?: error("Empty bot profile")
                BotInfo(
                    id = result["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    username = result["username"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    firstName = result["first_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }
        }
    }

    suspend fun getUpdates(token: String, offset: Long, timeoutSeconds: Int = 20): Result<List<IncomingMessage>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = buildJsonObject {
                    if (offset > 0L) put("offset", kotlinx.serialization.json.JsonPrimitive(offset))
                    put("timeout", kotlinx.serialization.json.JsonPrimitive(timeoutSeconds))
                    put("allowed_updates", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("message"))
                    })
                }
                val req = Request.Builder()
                    .url("$baseUrl/bot$token/getUpdates")
                    .header("User-Agent", AppBranding.USER_AGENT)
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("Telegram HTTP ${resp.code}")
                    val root = json.parseToJsonElement(body).jsonObject
                    if (root["ok"]?.jsonPrimitive?.contentOrNull != "true") {
                        error(root["description"]?.jsonPrimitive?.contentOrNull ?: "getUpdates failed")
                    }
                    val arr = root["result"]?.jsonArray ?: return@runCatching emptyList()
                    arr.mapNotNull { elem ->
                        val obj = elem.jsonObject
                        val updateId = obj["update_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                        val msg = obj["message"]?.jsonObject ?: return@mapNotNull null
                        val text = msg["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val chatId = msg["chat"]?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull
                            ?: return@mapNotNull null
                        val fromName = msg["from"]?.jsonObject?.get("first_name")?.jsonPrimitive?.contentOrNull
                            ?: "User"
                        IncomingMessage(updateId, chatId, fromName, text)
                    }
                }
            }
        }

    suspend fun sendTyping(token: String, chatId: Long) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("chat_id", kotlinx.serialization.json.JsonPrimitive(chatId))
                put("action", kotlinx.serialization.json.JsonPrimitive("typing"))
            }
            val req = Request.Builder()
                .url("$baseUrl/bot$token/sendChatAction")
                .header("User-Agent", AppBranding.USER_AGENT)
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun sendMessage(token: String, chatId: Long, text: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val chunks = text.ifBlank { "(empty reply)" }.chunked(4000)
                for (chunk in chunks) {
                    val payload = buildJsonObject {
                        put("chat_id", kotlinx.serialization.json.JsonPrimitive(chatId))
                        put("text", kotlinx.serialization.json.JsonPrimitive(chunk))
                    }
                    val req = Request.Builder()
                        .url("$baseUrl/bot$token/sendMessage")
                        .header("User-Agent", AppBranding.USER_AGENT)
                        .post(payload.toString().toRequestBody(jsonMedia))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("sendMessage HTTP ${resp.code}")
                    }
                }
            }
        }
}

/**
 * Manages the live Telegram long-polling bridge forwarding authorized messages
 * to the active SoulMindX AI provider.
 */
class TelegramBridgeManager(
    private val context: Context,
    private val keyVault: KeyVault,
    private val settingsRepo: SettingsRepository,
    private val aiClient: AiProviderClient,
    private val botClient: TelegramBotClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var logSeq = 1L

    private object Keys {
        val ALLOWED_CHATS = stringPreferencesKey("allowed_chat_ids")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val AUTO_REPLY = booleanPreferencesKey("auto_reply")
        val LAST_UPDATE_ID = longPreferencesKey("last_update_id")
        val BOT_USERNAME = stringPreferencesKey("bot_username")
    }

    val config: StateFlow<TelegramConfig> = context.telegramDataStore.data
        .map { prefs ->
            TelegramConfig(
                allowedChatIdsCsv = prefs[Keys.ALLOWED_CHATS].orEmpty(),
                systemPrompt = prefs[Keys.SYSTEM_PROMPT]
                    ?: "You are SoulMindX responding via Telegram. Be concise and helpful.",
                autoReplyEnabled = prefs[Keys.AUTO_REPLY] ?: true,
                lastUpdateId = prefs[Keys.LAST_UPDATE_ID] ?: 0L,
                botUsername = prefs[Keys.BOT_USERNAME].orEmpty()
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, TelegramConfig())

    private val _state = MutableStateFlow(TelegramBridgeState())
    val state: StateFlow<TelegramBridgeState> = _state.asStateFlow()

    fun getToken(): String = keyVault.getSecret("telegram_bot_token")
    fun hasToken(): Boolean = keyVault.hasSecret("telegram_bot_token")

    suspend fun saveConfig(token: String, allowedChatIdsCsv: String, systemPrompt: String, autoReply: Boolean) {
        keyVault.setSecret("telegram_bot_token", token)
        context.telegramDataStore.edit { prefs ->
            prefs[Keys.ALLOWED_CHATS] = allowedChatIdsCsv.trim()
            prefs[Keys.SYSTEM_PROMPT] = systemPrompt.trim()
            prefs[Keys.AUTO_REPLY] = autoReply
        }
    }

    suspend fun verifyBot(tokenOverride: String? = null): Result<TelegramBotClient.BotInfo> {
        val token = tokenOverride?.trim()?.ifBlank { getToken() } ?: getToken()
        val res = botClient.getMe(token)
        res.onSuccess { info ->
            context.telegramDataStore.edit { it[Keys.BOT_USERNAME] = "@${info.username}" }
            _state.value = _state.value.copy(
                botUsername = "@${info.username}",
                statusText = tf("Verified @%s", info.username)
            )
        }.onFailure { err ->
            AppLogger.warn("TelegramBridge", "Bot verification failed", err)
            _state.value = _state.value.copy(statusText = tf("Verify failed: %s", err.message))
        }
        return res
    }

    fun startBridge() {
        val token = getToken()
        if (token.isBlank()) {
            _state.value = _state.value.copy(statusText = t("Missing bot token"))
            return
        }
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            _state.value = _state.value.copy(isRunning = true, statusText = t("Connecting to Telegram…"))
            val botInfo = verifyBot(token).getOrNull()
            if (botInfo == null) {
                _state.value = _state.value.copy(isRunning = false, statusText = t("Connection failed — check token"))
                return@launch
            }
            _state.value = _state.value.copy(
                isRunning = true,
                botUsername = "@${botInfo.username}",
                statusText = tf("Listening as @%s", botInfo.username)
            )
            var offset = config.value.lastUpdateId
            while (isActive) {
                val updatesRes = botClient.getUpdates(token, offset, timeoutSeconds = 20)
                updatesRes.onSuccess { messages ->
                    for (msg in messages) {
                        offset = msg.updateId + 1L
                        saveLastUpdateId(offset)
                        handleIncoming(token, msg)
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    AppLogger.warn("TelegramBridge", "Polling error (retrying in 4s)", err)
                    _state.value = _state.value.copy(statusText = tf("Retrying… (%s)", err.message?.take(60)))
                    delay(4_000L)
                }
            }
        }
    }

    fun stopBridge() {
        pollingJob?.cancel()
        pollingJob = null
        _state.value = _state.value.copy(isRunning = false, statusText = t("Stopped"))
    }

    suspend fun sendTestMessage(chatId: Long, text: String): Result<Unit> {
        val token = getToken()
        if (token.isBlank()) return Result.failure(IllegalStateException("Missing bot token"))
        val res = botClient.sendMessage(token, chatId, text)
        if (res.isSuccess) appendLog("OUT", chatId, text)
        return res
    }

    private suspend fun handleIncoming(token: String, msg: TelegramBotClient.IncomingMessage) {
        val cfg = config.value
        val allowedSet = cfg.allowedChatIdsCsv
            .split(',', ';', ' ')
            .mapNotNull { it.trim().toLongOrNull() }
            .toSet()

        if (allowedSet.isNotEmpty() && msg.chatId !in allowedSet) {
            appendLog("BLOCKED", msg.chatId, "Unauthorized chat ID (${msg.fromName})")
            AppLogger.warn("TelegramBridge", "Blocked unauthorized Telegram chat ID ${msg.chatId}")
            return
        }

        appendLog("IN", msg.chatId, "${msg.fromName}: ${msg.text}")

        if (!cfg.autoReplyEnabled) return

        botClient.sendTyping(token, msg.chatId)
        val appSettings = settingsRepo.settings.value
        val apiKey = keyVault.getApiKey(appSettings.activeProviderKind)
        val baseUrl = appSettings.customBaseUrl.ifBlank {
            keyVault.getBaseUrlOverride(appSettings.activeProviderKind)
        }
        val model = appSettings.activeModel

        val replyBuffer = StringBuilder()
        var failure: String? = null
        aiClient.streamChat(
            AiRequestConfig(
                kind = appSettings.activeProviderKind,
                baseUrl = baseUrl,
                model = model,
                apiKey = apiKey,
                systemPrompt = cfg.systemPrompt,
                messages = listOf(AiPromptMessage(MessageRole.USER, msg.text))
            )
        ).collect { event ->
            when (event) {
                is AiStreamEvent.Delta -> replyBuffer.append(event.text)
                is AiStreamEvent.Failed -> failure = event.message
                is AiStreamEvent.Completed -> if (replyBuffer.isEmpty()) replyBuffer.append(event.fullText)
                is AiStreamEvent.Thinking -> Unit
                is AiStreamEvent.ToolCallsRequested -> Unit
            }
        }

        val replyText = failure?.let { "SoulMindX error: $it" }
            ?: replyBuffer.toString().ifBlank { "(no response)" }

        botClient.sendMessage(token, msg.chatId, replyText)
            .onSuccess { appendLog("OUT", msg.chatId, replyText.take(240)) }
            .onFailure { appendLog("ERR", msg.chatId, "Send failed: ${it.message}") }
    }

    private suspend fun saveLastUpdateId(id: Long) {
        context.telegramDataStore.edit { it[Keys.LAST_UPDATE_ID] = id }
    }

    private fun appendLog(direction: String, chatId: Long, text: String) {
        val entry = TelegramLogEntry(logSeq++, direction, chatId, text)
        _state.value = _state.value.copy(logs = (listOf(entry) + _state.value.logs).take(60))
    }
}
