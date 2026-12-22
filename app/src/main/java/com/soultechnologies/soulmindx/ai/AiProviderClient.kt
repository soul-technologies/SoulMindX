package com.soultechnologies.soulmindx.ai
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.ProviderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder

/**
 * One turn of the conversation sent to a provider.
 *
 * - USER / SYSTEM: plain text.
 * - ASSISTANT with [toolCalls] non-empty: the model asked to run tools (and may also have text).
 * - TOOL: the result of [toolName] for [toolCallId], fed back so the model can continue.
 */
data class AiPromptMessage(
    val role: MessageRole,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null
)

data class AiRequestConfig(
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val systemPrompt: String,
    val messages: List<AiPromptMessage>,
    val tools: List<ToolSpec> = emptyList()
)

sealed class AiStreamEvent {
    data class Delta(val text: String) : AiStreamEvent()
    data class Thinking(val text: String) : AiStreamEvent()
    data class ToolCallsRequested(val calls: List<ToolCall>) : AiStreamEvent()
    data class Completed(
        val fullText: String,
        val fullThinking: String,
        val latencyMs: Long,
        val toolCalls: List<ToolCall> = emptyList()
    ) : AiStreamEvent()
    data class Failed(val message: String) : AiStreamEvent()
}

/**
 * Multi-provider streaming client built on a single shared OkHttpClient pool.
 *
 * Handles text streaming, thinking channels and native tool/function calling for
 * Gemini, OpenAI-compatible endpoints and Anthropic. Tool calls are parsed from the
 * same SSE stream as the text, in each provider's own wire format.
 */
class AiProviderClient(
    private val sharedHttpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    fun streamChat(config: AiRequestConfig): Flow<AiStreamEvent> = flow {
        val started = System.currentTimeMillis()
        if (config.kind.requiresApiKey && config.apiKey.isBlank()) {
            emit(AiStreamEvent.Failed(tf("Missing API key for %s. Add one in Settings → Providers.", config.kind.displayName)))
            return@flow
        }

        val resolvedBase = config.baseUrl.ifBlank { config.kind.defaultBaseUrl }.trimEnd('/')
        val resolvedModel = config.model.ifBlank { config.kind.defaultModel }
        val request = runCatching {
            when (config.kind) {
                ProviderKind.GEMINI -> buildGeminiRequest(resolvedBase, resolvedModel, config)
                ProviderKind.ANTHROPIC -> buildAnthropicRequest(resolvedBase, resolvedModel, config)
                ProviderKind.OPENAI_COMPAT,
                ProviderKind.LOCAL_OLLAMA -> buildOpenAiCompatRequest(resolvedBase, resolvedModel, config)
                // The on-device model never goes through this HTTP client; ChatEngine routes it
                // to the local transport. Reaching here means a wiring mistake, and it says so.
                ProviderKind.ON_DEVICE -> error("The on-device model is not reached over HTTP.")
            }
        }.getOrElse { err ->
            AppLogger.error("AiProviderClient", "Request build failed for ${config.kind}", err)
            emit(AiStreamEvent.Failed(tf("Could not build request: %s", err.message)))
            return@flow
        }

        val textBuffer = StringBuilder()
        val thinkingBuffer = StringBuilder()
        val toolAccumulator = ToolCallAccumulator()

        try {
            sharedHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string()?.take(300).orEmpty()
                    AppLogger.warn("AiProviderClient", "${config.kind.displayName} returned HTTP ${response.code}")
                    emit(AiStreamEvent.Failed(describeHttpFailure(response.code, config.kind)))
                    return@flow
                }
                val source = response.body?.byteStream()
                    ?: run {
                        emit(AiStreamEvent.Failed(tf("Empty response body from %s.", config.kind.displayName)))
                        return@flow
                    }
                BufferedReader(InputStreamReader(source, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue

                        val parsed = parseSseChunk(config.kind, payload)
                        if (parsed.thinking.isNotEmpty()) {
                            thinkingBuffer.append(parsed.thinking)
                            emit(AiStreamEvent.Thinking(parsed.thinking))
                        }
                        if (parsed.text.isNotEmpty()) {
                            textBuffer.append(parsed.text)
                            emit(AiStreamEvent.Delta(parsed.text))
                        }
                        if (parsed.toolDeltas.isNotEmpty()) {
                            toolAccumulator.apply(parsed.toolDeltas)
                        }
                        if (parsed.blockFinished) {
                            toolAccumulator.finishOpenBlocks()
                        }
                    }
                }
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            val calls = toolAccumulator.build()
            if (calls.isNotEmpty()) {
                emit(AiStreamEvent.ToolCallsRequested(calls))
            }
            emit(AiStreamEvent.Completed(textBuffer.toString(), thinkingBuffer.toString(), elapsed, calls))
        } catch (err: Exception) {
            AppLogger.error("AiProviderClient", "Streaming error from ${config.kind.displayName}", err)
            emit(AiStreamEvent.Failed(describeNetworkFailure(err)))
        }
    }.flowOn(Dispatchers.IO)

    suspend fun testConnection(kind: ProviderKind, baseUrl: String, apiKey: String): Result<String> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val resolvedBase = baseUrl.ifBlank { kind.defaultBaseUrl }.trimEnd('/')
                val requestBuilder = Request.Builder().header("User-Agent", AppBranding.USER_AGENT)
                val req = when (kind) {
                    ProviderKind.GEMINI -> {
                        // A key in a URL ends up in logs and exception messages; the header
                        // carries it and nothing else does.
                        requestBuilder.url("$resolvedBase/models")
                            .header("x-goog-api-key", apiKey)
                            .get().build()
                    }
                    ProviderKind.ANTHROPIC -> {
                        requestBuilder.url("$resolvedBase/models")
                            .header("x-api-key", apiKey)
                            .header("anthropic-version", "2023-06-01")
                            .get()
                            .build()
                    }
                    ProviderKind.OPENAI_COMPAT,
                    ProviderKind.LOCAL_OLLAMA -> {
                        val builder = requestBuilder.url("$resolvedBase/models").get()
                        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
                        builder.build()
                    }
                    // There is no server to test: the on-device model is checked by loading it.
                    ProviderKind.ON_DEVICE -> error(t("The on-device model has no server to connect to. Load it from the GGUF screen."))
                }
                sharedHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        tf("Connected (HTTP %s)", resp.code)
                    } else {
                        error(tf("HTTP %s %s", resp.code, resp.message))
                    }
                }
            }.onFailure { err ->
                AppLogger.warn("AiProviderClient", "Connection test failed for ${kind.displayName}", err)
            }
        }

    // ------------------------------------------------------------------ requests

    private fun geminiToolsArray(tools: List<ToolSpec>): JsonArray = buildJsonArray {
        add(buildJsonObject {
            put("functionDeclarations", buildJsonArray {
                tools.forEach { spec ->
                    add(buildJsonObject {
                        put("name", JsonPrimitive(spec.name))
                        put("description", JsonPrimitive(spec.description))
                        put("parameters", json.parseToJsonElement(spec.parametersJson))
                    })
                }
            })
        })
    }

    private fun geminiParts(msg: AiPromptMessage): JsonArray = buildJsonArray {
        if (msg.role == MessageRole.TOOL) {
            add(buildJsonObject {
                put("functionResponse", buildJsonObject {
                    put("name", JsonPrimitive(msg.toolName ?: "tool"))
                    put("response", buildJsonObject {
                        put("result", JsonPrimitive(msg.content))
                    })
                })
            })
        } else {
            if (msg.content.isNotBlank()) {
                add(buildJsonObject { put("text", JsonPrimitive(msg.content)) })
            }
            msg.toolCalls.forEach { call ->
                add(buildJsonObject {
                    put("functionCall", buildJsonObject {
                        put("name", JsonPrimitive(call.name))
                        put("args", json.parseToJsonElement(call.argumentsJson))
                    })
                })
            }
        }
    }

    private fun buildGeminiRequest(baseUrl: String, model: String, config: AiRequestConfig): Request {
        val contents = buildJsonArray {
            config.messages.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
                add(buildJsonObject {
                    put("role", JsonPrimitive(if (msg.role == MessageRole.ASSISTANT) "model" else "user"))
                    put("parts", geminiParts(msg))
                })
            }
        }
        val bodyObj = buildJsonObject {
            if (config.systemPrompt.isNotBlank()) {
                put("system_instruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(config.systemPrompt)) })
                    })
                })
            }
            put("contents", contents)
            if (config.tools.isNotEmpty()) {
                put("tools", geminiToolsArray(config.tools))
            }
        }
        val url = "$baseUrl/models/$model:streamGenerateContent?alt=sse"
        return Request.Builder()
            .url(url)
            .header("User-Agent", AppBranding.USER_AGENT)
            .header("x-goog-api-key", config.apiKey)
            .post(bodyObj.toString().toRequestBody(mediaJson))
            .build()
    }

    /** What went wrong, in one Arabic line, with what he can do about it. */
    private fun describeHttpFailure(code: Int, kind: ProviderKind): String = when {
        code == 401 || code == 403 ->
            tf("The key was refused by %s. Check the key in Settings, Providers.", kind.displayName)
        code == 429 ->
            tf("You reached the usage limit on %s. Wait a little and try again, or switch to a model on the phone.", kind.displayName)
        code == 404 ->
            tf("The model does not exist on %s. Pick another model in Settings.", kind.displayName)
        code in 500..599 ->
            tf("%s has a problem right now. Try again in a while.", kind.displayName)
        code == 400 ->
            tf("The request was refused by %s. The settings or the model probably need a look.", kind.displayName)
        else ->
            tf("The request failed on %s (code %s). Try again, and if it repeats check the settings.", kind.displayName, code.toString())
    }

    /** The network failures he actually hits, said plainly instead of a Java class name. */
    private fun describeNetworkFailure(err: Throwable): String {
        val text = (err.message ?: "").lowercase()
        return when {
            text.contains("cleartext") ->
                t("This address is http, not https, and Android refuses unencrypted connections. Use https, or the computer's address on the allowed local network.")
            text.contains("unknownhost") || text.contains("unable to resolve host") ->
                t("I cannot reach the server: the address is unknown. Check the network and the service address in Settings.")
            text.contains("timeout") || text.contains("timed out") ->
                t("The server was slow to answer. Try again, and if the network is weak switch to the model on the phone.")
            text.contains("connect") || text.contains("failed to connect") ->
                t("I cannot open a connection to the server. Make sure the network works and the address is right.")
            else ->
                t("There was a connection problem. Try again, and if it repeats check the settings.")
        }
    }

    private fun buildOpenAiCompatRequest(baseUrl: String, model: String, config: AiRequestConfig): Request {
        val messages = buildJsonArray {
            if (config.systemPrompt.isNotBlank()) {
                add(buildJsonObject {
                    put("role", JsonPrimitive("system"))
                    put("content", JsonPrimitive(config.systemPrompt))
                })
            }
            config.messages.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
                when {
                    msg.role == MessageRole.TOOL -> add(buildJsonObject {
                        put("role", JsonPrimitive("tool"))
                        put("tool_call_id", JsonPrimitive(msg.toolCallId ?: ""))
                        put("content", JsonPrimitive(msg.content))
                    })
                    msg.toolCalls.isNotEmpty() -> add(buildJsonObject {
                        put("role", JsonPrimitive("assistant"))
                        put("content", JsonPrimitive(msg.content))
                        put("tool_calls", buildJsonArray {
                            msg.toolCalls.forEach { call ->
                                add(buildJsonObject {
                                    put("id", JsonPrimitive(call.id))
                                    put("type", JsonPrimitive("function"))
                                    put("function", buildJsonObject {
                                        put("name", JsonPrimitive(call.name))
                                        put("arguments", JsonPrimitive(call.argumentsJson))
                                    })
                                })
                            }
                        })
                    })
                    else -> add(buildJsonObject {
                        put("role", JsonPrimitive(if (msg.role == MessageRole.ASSISTANT) "assistant" else "user"))
                        put("content", JsonPrimitive(msg.content))
                    })
                }
            }
        }
        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("stream", JsonPrimitive(true))
            put("messages", messages)
            if (config.tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    config.tools.forEach { spec ->
                        add(buildJsonObject {
                            put("type", JsonPrimitive("function"))
                            put("function", buildJsonObject {
                                put("name", JsonPrimitive(spec.name))
                                put("description", JsonPrimitive(spec.description))
                                put("parameters", json.parseToJsonElement(spec.parametersJson))
                            })
                        })
                    }
                })
            }
        }
        val builder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("User-Agent", AppBranding.USER_AGENT)
            .post(bodyObj.toString().toRequestBody(mediaJson))
        if (config.apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${config.apiKey}")
        }
        return builder.build()
    }

    private fun anthropicContent(msg: AiPromptMessage): JsonArray = buildJsonArray {
        if (msg.role == MessageRole.TOOL) {
            add(buildJsonObject {
                put("type", JsonPrimitive("tool_result"))
                put("tool_use_id", JsonPrimitive(msg.toolCallId ?: ""))
                put("content", JsonPrimitive(msg.content))
            })
        } else {
            if (msg.content.isNotBlank()) {
                add(buildJsonObject {
                    put("type", JsonPrimitive("text"))
                    put("text", JsonPrimitive(msg.content))
                })
            }
            msg.toolCalls.forEach { call ->
                add(buildJsonObject {
                    put("type", JsonPrimitive("tool_use"))
                    put("id", JsonPrimitive(call.id))
                    put("name", JsonPrimitive(call.name))
                    put("input", json.parseToJsonElement(call.argumentsJson))
                })
            }
        }
    }

    private fun buildAnthropicRequest(baseUrl: String, model: String, config: AiRequestConfig): Request {
        val messages = buildJsonArray {
            config.messages.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
                add(buildJsonObject {
                    put("role", JsonPrimitive(if (msg.role == MessageRole.ASSISTANT) "assistant" else "user"))
                    put("content", anthropicContent(msg))
                })
            }
        }
        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("max_tokens", JsonPrimitive(4096))
            put("stream", JsonPrimitive(true))
            if (config.systemPrompt.isNotBlank()) {
                put("system", JsonPrimitive(config.systemPrompt))
            }
            put("messages", messages)
            if (config.tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    config.tools.forEach { spec ->
                        add(buildJsonObject {
                            put("name", JsonPrimitive(spec.name))
                            put("description", JsonPrimitive(spec.description))
                            put("input_schema", json.parseToJsonElement(spec.parametersJson))
                        })
                    }
                })
            }
        }
        return Request.Builder()
            .url("$baseUrl/messages")
            .header("User-Agent", AppBranding.USER_AGENT)
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyObj.toString().toRequestBody(mediaJson))
            .build()
    }

    // ------------------------------------------------------------------ parsing

    /** A partial tool call seen in the stream. */
    private data class ToolDelta(
        val index: Int,
        val id: String? = null,
        val name: String? = null,
        val argumentsChunk: String? = null,
        val complete: Boolean = false
    )

    private data class ParsedChunk(
        val text: String = "",
        val thinking: String = "",
        val toolDeltas: List<ToolDelta> = emptyList(),
        val blockFinished: Boolean = false
    )

    /** Collects streamed tool-call fragments into complete calls. */
    private class ToolCallAccumulator {
        private class Builder(
            var id: String? = null,
            var name: String? = null,
            val arguments: StringBuilder = StringBuilder()
        )

        private val builders = LinkedHashMap<Int, Builder>()
        private var synthetic = 0

        fun apply(deltas: List<ToolDelta>) {
            deltas.forEach { delta ->
                val builder = builders.getOrPut(delta.index) { Builder() }
                delta.id?.let { if (it.isNotBlank()) builder.id = it }
                delta.name?.let { if (it.isNotBlank()) builder.name = it }
                delta.argumentsChunk?.let { builder.arguments.append(it) }
            }
        }

        fun finishOpenBlocks() = Unit

        fun build(): List<ToolCall> = builders.entries.mapNotNull { (index, builder) ->
            val name = builder.name ?: return@mapNotNull null
            val id = builder.id ?: "call_${index}_${synthetic++}"
            ToolCall(
                id = id,
                name = name,
                argumentsJson = builder.arguments.toString().ifBlank { "{}" }
            )
        }
    }

    private fun parseSseChunk(kind: ProviderKind, rawJson: String): ParsedChunk {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return ParsedChunk()
        return when (kind) {
            ProviderKind.GEMINI -> parseGeminiChunk(root)
            ProviderKind.ANTHROPIC -> parseAnthropicChunk(root)
            ProviderKind.OPENAI_COMPAT,
            ProviderKind.LOCAL_OLLAMA -> parseOpenAiChunk(root)
            ProviderKind.ON_DEVICE -> ParsedChunk()
        }
    }

    private fun parseGeminiChunk(root: JsonObject): ParsedChunk {
        val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray ?: JsonArray(emptyList())
        val text = StringBuilder()
        val thinking = StringBuilder()
        val calls = mutableListOf<ToolDelta>()
        var callIndex = 0
        parts.forEach { elem ->
            val obj = elem.jsonObject
            val functionCall = obj["functionCall"]?.jsonObject
            if (functionCall != null) {
                val name = functionCall["name"]?.jsonPrimitive?.contentOrNull
                val args = functionCall["args"]?.toString() ?: "{}"
                if (!name.isNullOrBlank()) {
                    calls += ToolDelta(index = callIndex++, name = name, argumentsChunk = args)
                }
            } else {
                val chunk = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isThought = obj["thought"]?.jsonPrimitive?.contentOrNull == "true"
                if (isThought) thinking.append(chunk) else text.append(chunk)
            }
        }
        return ParsedChunk(text.toString(), thinking.toString(), calls)
    }

    private fun parseOpenAiChunk(root: JsonObject): ParsedChunk {
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return ParsedChunk()
        val delta = choice["delta"]?.jsonObject ?: return ParsedChunk()
        val content = delta["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val calls = mutableListOf<ToolDelta>()
        delta["tool_calls"]?.jsonArray?.forEach { elem ->
            val obj = elem.jsonObject
            val index = obj["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            calls += ToolDelta(
                index = index,
                id = obj["id"]?.jsonPrimitive?.contentOrNull,
                name = obj["function"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull,
                argumentsChunk = obj["function"]?.jsonObject?.get("arguments")?.jsonPrimitive?.contentOrNull
            )
        }
        return ParsedChunk(content, reasoning, calls)
    }

    private fun parseAnthropicChunk(root: JsonObject): ParsedChunk {
        val type = root["type"]?.jsonPrimitive?.contentOrNull ?: return ParsedChunk()
        return when (type) {
            "content_block_start" -> {
                val index = root["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val block = root["content_block"]?.jsonObject
                if (block?.get("type")?.jsonPrimitive?.contentOrNull == "tool_use") {
                    ParsedChunk(
                        toolDeltas = listOf(
                            ToolDelta(
                                index = index,
                                id = block["id"]?.jsonPrimitive?.contentOrNull,
                                name = block["name"]?.jsonPrimitive?.contentOrNull
                            )
                        )
                    )
                } else {
                    ParsedChunk()
                }
            }
            "content_block_delta" -> {
                val index = root["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val delta = root["delta"]?.jsonObject ?: return ParsedChunk()
                when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                    "text_delta" -> ParsedChunk(text = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    "thinking_delta" -> ParsedChunk(thinking = delta["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    "input_json_delta" -> ParsedChunk(
                        toolDeltas = listOf(
                            ToolDelta(
                                index = index,
                                argumentsChunk = delta["partial_json"]?.jsonPrimitive?.contentOrNull
                            )
                        )
                    )
                    else -> ParsedChunk()
                }
            }
            "content_block_stop" -> ParsedChunk(blockFinished = true)
            else -> ParsedChunk()
        }
    }
}
