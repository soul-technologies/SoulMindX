package com.soultechnologies.soulmindx.integrations.mcp
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.data.KeyVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private val Context.mcpDataStore by preferencesDataStore(name = "soulmindx_mcp_servers")

@Serializable
data class McpServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val endpointUrl: String,
    val authHeaderName: String = "Authorization",
    val useBearerPrefix: Boolean = true,
    val enabled: Boolean = true,
    val lastStatus: String = "Not connected",
    val lastServerInfo: String = ""
)

@Serializable
data class McpTool(
    val serverId: String,
    val serverName: String,
    val name: String,
    val description: String,
    val inputSchemaJson: String
)

@Serializable
data class McpResource(
    val serverId: String,
    val uri: String,
    val name: String,
    val mimeType: String
)

data class McpConnectResult(
    val serverInfo: String,
    val sessionId: String?,
    val tools: List<McpTool>,
    val resources: List<McpResource>
)

/**
 * Real Model Context Protocol (MCP) JSON-RPC 2.0 client over Streamable HTTP / SSE.
 * Enforces HTTPS except on loopback addresses matching network_security_config.xml.
 */
/**
 * The stored status stays English: the screen colours a server by it and the value is persisted.
 * This turns it into the line a person reads, in the language they picked.
 */
fun mcpStatusLabel(status: String): String = when {
    status == "Not connected" -> t("Not connected")
    status.startsWith("Connected • ") -> tf("Connected • %s", status.removePrefix("Connected • "))
    status.startsWith("Error: ") -> tf("Error: %s", status.removePrefix("Error: "))
    else -> status
}

class McpClient(private val httpClient: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val idCounter = AtomicInteger(1)
    private val sessions = mutableMapOf<String, String>()

    fun validateEndpoint(rawUrl: String): Result<URI> = runCatching {
        val uri = URI(rawUrl.trim())
        val scheme = uri.scheme?.lowercase() ?: error("URL scheme missing (use https://)")
        val host = uri.host?.lowercase() ?: error("Host is missing")
        when (scheme) {
            "https" -> Unit
            "http" -> {
                val loopback = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
                require(loopback) { "Cleartext HTTP is only allowed for loopback hosts (localhost, 127.0.0.1, 10.0.2.2)." }
            }
            else -> error("Unsupported URL scheme: $scheme")
        }
        uri
    }

    suspend fun connectAndDiscover(
        server: McpServerConfig,
        token: String
    ): Result<McpConnectResult> = withContext(Dispatchers.IO) {
        runCatching {
            validateEndpoint(server.endpointUrl).getOrThrow()
            val initParams = buildJsonObject {
                put("protocolVersion", kotlinx.serialization.json.JsonPrimitive("2025-03-26"))
                put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject {
                    put("name", kotlinx.serialization.json.JsonPrimitive(AppBranding.APP_NAME))
                    put("version", kotlinx.serialization.json.JsonPrimitive(AppBranding.VERSION_NAME))
                })
            }
            val (initResp, sessionId) = sendRpc(server, token, "initialize", initParams, expectResponse = true)
            if (!sessionId.isNullOrBlank()) {
                synchronized(sessions) { sessions[server.id] = sessionId }
            }
            val serverInfoObj = initResp?.get("serverInfo")?.jsonObject
            val infoName = serverInfoObj?.get("name")?.jsonPrimitive?.contentOrNull ?: server.name
            val infoVersion = serverInfoObj?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty()
            val infoLabel = listOf(infoName, infoVersion).filter { it.isNotBlank() }.joinToString(" v")

            // Send required initialized notification (best effort).
            runCatching {
                sendRpc(server, token, "notifications/initialized", buildJsonObject {}, expectResponse = false)
            }

            val tools = runCatching { listTools(server, token).getOrThrow() }
                .onFailure { AppLogger.warn("McpClient", "tools/list failed for ${server.name}", it) }
                .getOrDefault(emptyList())

            val resources = runCatching { listResources(server, token).getOrThrow() }
                .onFailure { AppLogger.warn("McpClient", "resources/list unavailable for ${server.name}", it) }
                .getOrDefault(emptyList())

            McpConnectResult(
                serverInfo = infoLabel,
                sessionId = sessionId,
                tools = tools,
                resources = resources
            )
        }.onFailure { err ->
            AppLogger.warn("McpClient", "MCP connect failed for ${server.name}", err)
        }
    }

    suspend fun listTools(server: McpServerConfig, token: String): Result<List<McpTool>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (result, _) = sendRpc(server, token, "tools/list", buildJsonObject {}, expectResponse = true)
                val arr = result?.get("tools")?.jsonArray ?: return@runCatching emptyList()
                arr.mapNotNull { elem ->
                    val obj = elem.jsonObject
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    McpTool(
                        serverId = server.id,
                        serverName = server.name,
                        name = name,
                        description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        inputSchemaJson = obj["inputSchema"]?.toString() ?: "{}"
                    )
                }
            }
        }

    suspend fun listResources(server: McpServerConfig, token: String): Result<List<McpResource>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (result, _) = sendRpc(server, token, "resources/list", buildJsonObject {}, expectResponse = true)
                val arr = result?.get("resources")?.jsonArray ?: return@runCatching emptyList()
                arr.mapNotNull { elem ->
                    val obj = elem.jsonObject
                    val uri = obj["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    McpResource(
                        serverId = server.id,
                        uri = uri,
                        name = obj["name"]?.jsonPrimitive?.contentOrNull ?: uri,
                        mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                }
            }
        }

    suspend fun callTool(
        server: McpServerConfig,
        token: String,
        toolName: String,
        argumentsJson: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val argsObj = if (argumentsJson.isBlank()) {
                buildJsonObject {}
            } else {
                json.parseToJsonElement(argumentsJson).jsonObject
            }
            val params = buildJsonObject {
                put("name", kotlinx.serialization.json.JsonPrimitive(toolName))
                put("arguments", argsObj)
            }
            val (result, _) = sendRpc(server, token, "tools/call", params, expectResponse = true)
            if (result == null) return@runCatching "(empty response)"
            val contentArr = result["content"]?.jsonArray
            if (contentArr != null && contentArr.isNotEmpty()) {
                contentArr.joinToString("\n\n") { item ->
                    val obj = item.jsonObject
                    obj["text"]?.jsonPrimitive?.contentOrNull ?: obj.toString()
                }
            } else {
                json.encodeToString(JsonObject.serializer(), result)
            }
        }.onFailure { err ->
            AppLogger.warn("McpClient", "Tool call failed: $toolName on ${server.name}", err)
        }
    }

    private fun sendRpc(
        server: McpServerConfig,
        token: String,
        method: String,
        params: JsonObject,
        expectResponse: Boolean
    ): Pair<JsonObject?, String?> {
        val bodyObj = buildJsonObject {
            put("jsonrpc", kotlinx.serialization.json.JsonPrimitive("2.0"))
            if (expectResponse) {
                put("id", kotlinx.serialization.json.JsonPrimitive(idCounter.getAndIncrement()))
            }
            put("method", kotlinx.serialization.json.JsonPrimitive(method))
            put("params", params)
        }

        val builder = Request.Builder()
            .url(server.endpointUrl.trim())
            .header("User-Agent", AppBranding.USER_AGENT)
            .header("Accept", "application/json, text/event-stream")
            .post(bodyObj.toString().toRequestBody(jsonMedia))

        val sessionId = synchronized(sessions) { sessions[server.id] }
        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        if (token.isNotBlank() && server.authHeaderName.isNotBlank()) {
            val headerVal = if (server.useBearerPrefix &&
                server.authHeaderName.equals("Authorization", ignoreCase = true) &&
                !token.startsWith("Bearer ", ignoreCase = true)
            ) {
                "Bearer $token"
            } else {
                token
            }
            builder.header(server.authHeaderName.trim(), headerVal)
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            val nextSession = resp.header("Mcp-Session-Id")
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string()?.take(300).orEmpty()
                error("HTTP ${resp.code}: ${errBody.ifBlank { resp.message }}")
            }
            if (!expectResponse || resp.code == 202) return Pair(null, nextSession)

            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val payload = if (contentType.contains("text/event-stream")) {
                extractSseJsonRpc(resp.body?.byteStream())
            } else {
                resp.body?.string().orEmpty()
            }
            if (payload.isBlank()) return Pair(null, nextSession)

            val parsed = json.parseToJsonElement(payload).jsonObject
            parsed["error"]?.jsonObject?.let { err ->
                val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: err.toString()
                error("MCP error: $msg")
            }
            return Pair(parsed["result"]?.jsonObject, nextSession)
        }
    }

    private fun extractSseJsonRpc(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        val dataLines = StringBuilder()
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.startsWith("data:")) {
                    dataLines.append(line.removePrefix("data:").trim())
                } else if (line.isBlank() && dataLines.isNotEmpty()) {
                    val candidate = dataLines.toString()
                    if (candidate.contains("\"result\"") || candidate.contains("\"error\"")) {
                        return candidate
                    }
                    dataLines.clear()
                }
            }
        }
        return dataLines.toString()
    }
}

class McpRepository(
    private val context: Context,
    private val keyVault: KeyVault,
    private val client: McpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val serversKey = stringPreferencesKey("servers_json")

    val servers: StateFlow<List<McpServerConfig>> = context.mcpDataStore.data
        .map { prefs ->
            val raw = prefs[serversKey].orEmpty()
            if (raw.isBlank()) emptyList()
            else runCatching { json.decodeFromString<List<McpServerConfig>>(raw) }.getOrDefault(emptyList())
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _tools = MutableStateFlow<List<McpTool>>(emptyList())
    val tools: StateFlow<List<McpTool>> = _tools.asStateFlow()

    private val _resources = MutableStateFlow<List<McpResource>>(emptyList())
    val resources: StateFlow<List<McpResource>> = _resources.asStateFlow()

    private val _lastOutput = MutableStateFlow<String?>(null)
    val lastOutput: StateFlow<String?> = _lastOutput.asStateFlow()

    fun getToken(serverId: String): String = keyVault.getSecret("mcp_token_$serverId")

    suspend fun saveServer(config: McpServerConfig, token: String): Result<Unit> {
        client.validateEndpoint(config.endpointUrl).onFailure { return Result.failure(it) }
        val updated = servers.value.filterNot { it.id == config.id } + config
        persistServers(updated)
        keyVault.setSecret("mcp_token_${config.id}", token)
        return Result.success(Unit)
    }

    suspend fun deleteServer(serverId: String) {
        persistServers(servers.value.filterNot { it.id == serverId })
        keyVault.setSecret("mcp_token_$serverId", "")
        _tools.value = _tools.value.filterNot { it.serverId == serverId }
        _resources.value = _resources.value.filterNot { it.serverId == serverId }
    }

    suspend fun connectServer(server: McpServerConfig): Result<McpConnectResult> {
        val token = getToken(server.id)
        val result = client.connectAndDiscover(server, token)
        result.onSuccess { res ->
            _tools.value = _tools.value.filterNot { it.serverId == server.id } + res.tools
            _resources.value = _resources.value.filterNot { it.serverId == server.id } + res.resources
            updateServerStatus(server.id, "Connected • ${res.tools.size} tools", res.serverInfo)
        }.onFailure { err ->
            updateServerStatus(server.id, "Error: ${err.message ?: "failed"}", server.lastServerInfo)
        }
        return result
    }

    suspend fun runTool(tool: McpTool, argumentsJson: String): Result<String> {
        val server = servers.value.firstOrNull { it.id == tool.serverId }
            ?: return Result.failure(IllegalStateException("Server not found"))
        val res = client.callTool(server, getToken(server.id), tool.name, argumentsJson)
        res.onSuccess { _lastOutput.value = "[${tool.name}]\n$it" }
            .onFailure { _lastOutput.value = "[${tool.name} ERROR]\n${it.message}" }
        return res
    }

    fun clearOutput() {
        _lastOutput.value = null
    }

    fun summarizeToolsForPrompt(): String {
        val active = _tools.value
        if (active.isEmpty()) return ""
        return buildString {
            appendLine("Available MCP tools connected by the user:")
            active.take(20).forEach { tool ->
                appendLine("- ${tool.serverName}.${tool.name}: ${tool.description.take(120)}")
            }
        }.trim()
    }

    private suspend fun updateServerStatus(id: String, status: String, info: String) {
        val updated = servers.value.map {
            if (it.id == id) it.copy(lastStatus = status, lastServerInfo = info) else it
        }
        persistServers(updated)
    }

    private suspend fun persistServers(list: List<McpServerConfig>) {
        context.mcpDataStore.edit { prefs ->
            prefs[serversKey] = json.encodeToString(list)
        }
    }
}
