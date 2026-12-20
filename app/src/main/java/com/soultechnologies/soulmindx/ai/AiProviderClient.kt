package com.soultechnologies.soulmindx.ai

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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder

data class AiPromptMessage(
    val role: MessageRole,
    val content: String
)

data class AiRequestConfig(
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val systemPrompt: String,
    val messages: List<AiPromptMessage>
)

sealed class AiStreamEvent {
    data class Delta(val text: String) : AiStreamEvent()
    data class Thinking(val text: String) : AiStreamEvent()
    data class Completed(val fullText: String, val fullThinking: String, val latencyMs: Long) : AiStreamEvent()
    data class Failed(val message: String) : AiStreamEvent()
}

/**
 * Multi-provider streaming client built on a single shared OkHttpClient pool
 * (fixing the duplicate OkHttpClient allocation found during the audit).
 */
class AiProviderClient(
    private val sharedHttpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    fun streamChat(config: AiRequestConfig): Flow<AiStreamEvent> = flow {
        val started = System.currentTimeMillis()
        if (config.kind.requiresApiKey && config.apiKey.isBlank()) {
            emit(AiStreamEvent.Failed("Missing API key for ${config.kind.displayName}. Add one in Settings → Providers."))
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
            }
        }.getOrElse { err ->
            AppLogger.error("AiProviderClient", "Request build failed for ${config.kind}", err)
            emit(AiStreamEvent.Failed("Could not build request: ${err.message}"))
            return@flow
        }

        val textBuffer = StringBuilder()
        val thinkingBuffer = StringBuilder()

        try {
            sharedHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string()?.take(300).orEmpty()
                    val reason = "HTTP ${response.code}: ${errBody.ifBlank { response.message }}"
                    AppLogger.warn("AiProviderClient", "${config.kind.displayName} returned $reason")
                    emit(AiStreamEvent.Failed(reason))
                    return@flow
                }
                val source = response.body?.byteStream()
                    ?: run {
                        emit(AiStreamEvent.Failed("Empty response body from ${config.kind.displayName}."))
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
                    }
                }
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            emit(AiStreamEvent.Completed(textBuffer.toString(), thinkingBuffer.toString(), elapsed))
        } catch (err: Exception) {
            AppLogger.error("AiProviderClient", "Streaming error from ${config.kind.displayName}", err)
            emit(AiStreamEvent.Failed(err.message ?: "Network error while contacting provider."))
        }
    }.flowOn(Dispatchers.IO)

    suspend fun testConnection(kind: ProviderKind, baseUrl: String, apiKey: String): Result<String> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val resolvedBase = baseUrl.ifBlank { kind.defaultBaseUrl }.trimEnd('/')
                val requestBuilder = Request.Builder().header("User-Agent", AppBranding.USER_AGENT)
                val req = when (kind) {
                    ProviderKind.GEMINI -> {
                        val encoded = URLEncoder.encode(apiKey, "UTF-8")
                        requestBuilder.url("$resolvedBase/models?key=$encoded").get().build()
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
                }
                sharedHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        "Connected (HTTP ${resp.code})"
                    } else {
                        error("HTTP ${resp.code} ${resp.message}")
                    }
                }
            }.onFailure { err ->
                AppLogger.warn("AiProviderClient", "Connection test failed for ${kind.displayName}", err)
            }
        }

    private fun buildGeminiRequest(baseUrl: String, model: String, config: AiRequestConfig): Request {
        val contents = buildJsonArray {
            config.messages.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
                add(buildJsonObject {
                    put("role", JsonPrimitive(if (msg.role == MessageRole.ASSISTANT) "model" else "user"))
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(msg.content)) })
                    })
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
        }
        val encodedKey = URLEncoder.encode(config.apiKey, "UTF-8")
        val url = "$baseUrl/models/$model:streamGenerateContent?alt=sse&key=$encodedKey"
        return Request.Builder()
            .url(url)
            .header("User-Agent", AppBranding.USER_AGENT)
            .post(bodyObj.toString().toRequestBody(mediaJson))
            .build()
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
                val role = if (msg.role == MessageRole.ASSISTANT) "assistant" else "user"
                add(buildJsonObject {
                    put("role", JsonPrimitive(role))
                    put("content", JsonPrimitive(msg.content))
                })
            }
        }
        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("stream", JsonPrimitive(true))
            put("messages", messages)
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

    private fun buildAnthropicRequest(baseUrl: String, model: String, config: AiRequestConfig): Request {
        val messages = buildJsonArray {
            config.messages.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
                val role = if (msg.role == MessageRole.ASSISTANT) "assistant" else "user"
                add(buildJsonObject {
                    put("role", JsonPrimitive(role))
                    put("content", JsonPrimitive(msg.content))
                })
            }
        }
        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("max_tokens", JsonPrimitive(2048))
            put("stream", JsonPrimitive(true))
            if (config.systemPrompt.isNotBlank()) {
                put("system", JsonPrimitive(config.systemPrompt))
            }
            put("messages", messages)
        }
        return Request.Builder()
            .url("$baseUrl/messages")
            .header("User-Agent", AppBranding.USER_AGENT)
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyObj.toString().toRequestBody(mediaJson))
            .build()
    }

    private data class Chunk(val text: String = "", val thinking: String = "")

    private fun parseSseChunk(kind: ProviderKind, rawJson: String): Chunk {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return Chunk()
        return when (kind) {
            ProviderKind.GEMINI -> parseGeminiChunk(root)
            ProviderKind.ANTHROPIC -> parseAnthropicChunk(root)
            ProviderKind.OPENAI_COMPAT,
            ProviderKind.LOCAL_OLLAMA -> parseOpenAiChunk(root)
        }
    }

    private fun parseGeminiChunk(root: JsonObject): Chunk {
        val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray ?: JsonArray(emptyList())
        val text = StringBuilder()
        val thinking = StringBuilder()
        parts.forEach { elem ->
            val obj = elem.jsonObject
            val chunk = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val isThought = obj["thought"]?.jsonPrimitive?.contentOrNull == "true"
            if (isThought) thinking.append(chunk) else text.append(chunk)
        }
        return Chunk(text.toString(), thinking.toString())
    }

    private fun parseOpenAiChunk(root: JsonObject): Chunk {
        val delta = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("delta")?.jsonObject ?: return Chunk()
        val content = delta["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return Chunk(content, reasoning)
    }

    private fun parseAnthropicChunk(root: JsonObject): Chunk {
        val type = root["type"]?.jsonPrimitive?.contentOrNull ?: return Chunk()
        if (type != "content_block_delta") return Chunk()
        val delta = root["delta"]?.jsonObject ?: return Chunk()
        val deltaType = delta["type"]?.jsonPrimitive?.contentOrNull
        return when (deltaType) {
            "text_delta" -> Chunk(text = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "thinking_delta" -> Chunk(thinking = delta["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty())
            else -> Chunk()
        }
    }
}
