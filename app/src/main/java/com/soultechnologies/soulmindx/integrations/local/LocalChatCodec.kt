package com.soultechnologies.soulmindx.integrations.local

import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.core.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/** One piece of a local answer as the native side streams it. */
sealed interface LocalEvent {
    data class Text(val delta: String) : LocalEvent
    data class Thinking(val delta: String) : LocalEvent
}

/** What a finished local turn produced. */
data class LocalFinish(
    val calls: List<ToolCall>,
    val inputTokens: Int,
    val outputTokens: Int,
    val stopReason: String,
)

/** How a model's thinking is handled, carried from SoulMind v1.6. */
enum class LocalThinkingMode {
    AUTO, THINKING, DIRECT;

    fun enabled(requested: Boolean): Boolean = when (this) {
        AUTO -> requested
        THINKING -> true
        DIRECT -> false
    }
}

enum class LocalSpeculativeMode { OFF, NGRAM_SIMPLE, NGRAM_MOD }

/**
 * Speaks llama.cpp's chat format, adapted from SoulMind v1.6 to SoulMindX's own types.
 *
 * The request carries the conversation and the tool definitions, and the native side renders
 * both through the model's own chat template. The reply's tool calls come back parsed into the
 * same [ToolCall] the cloud providers produce, and a name that is not in the registry is
 * refused here rather than executed.
 */
internal object LocalChatCodec {

    fun request(
        system: String,
        messages: List<AiPromptMessage>,
        tools: List<ToolSpec>,
        thinking: Boolean = false,
        thinkingMode: LocalThinkingMode = LocalThinkingMode.AUTO,
        speculative: LocalSpeculativeMode = LocalSpeculativeMode.OFF,
    ): String = buildJsonObject {
        put("enable_thinking", thinkingMode.enabled(thinking))
        put("thinking_model", thinkingMode.name)
        put("speculative", speculative.name)
        putJsonArray("messages") {
            if (system.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", system) })
            messages.forEach { message ->
                add(buildJsonObject {
                    put("role", message.role.name.lowercase())
                    put("content", message.content)
                    message.toolCallId?.let { put("tool_call_id", it) }
                    message.toolName?.let { put("name", it) }
                    if (message.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
                        message.toolCalls.forEach { call ->
                            add(buildJsonObject {
                                put("id", call.id)
                                put("type", "function")
                                putJsonObject("function") {
                                    put("name", call.name)
                                    put("arguments", call.argumentsJson)
                                }
                            })
                        }
                    }
                })
            }
        }
        putJsonArray("tools") {
            tools.forEach { tool ->
                add(buildJsonObject {
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", Json.parseToJsonElement(tool.parametersJson))
                    }
                })
            }
        }
    }.toString()

    fun events(data: String): List<LocalEvent> = buildList {
        val event = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@buildList
        event["text"]?.jsonPrimitive?.content?.takeIf(String::isNotEmpty)?.let { add(LocalEvent.Text(it)) }
        event["thinking"]?.jsonPrimitive?.content?.takeIf(String::isNotEmpty)?.let { add(LocalEvent.Thinking(it)) }
    }

    fun finish(result: JsonObject, tools: List<ToolSpec>): LocalFinish {
        val ended = result["ended"]?.jsonPrimitive?.content?.toBoolean() ?: false
        val calls = if (ended) {
            result["calls"]?.jsonArray.orEmpty().map { item ->
                val call = item.jsonObject
                val name = call.getValue("name").jsonPrimitive.content
                // The registry guard: a name the app does not offer is refused, not run.
                require(tools.any { it.name == name }) { "Local model requested an unknown tool: $name" }
                val arguments = call["arguments"]?.jsonObject ?: JsonObject(emptyMap())
                val required = runCatching {
                    Json.parseToJsonElement(tools.first { it.name == name }.parametersJson)
                        .jsonObject["required"]?.jsonArray
                }.getOrNull()
                required?.forEach {
                    require(arguments.containsKey(it.jsonPrimitive.content)) {
                        "Local tool call is missing ${it.jsonPrimitive.content}."
                    }
                }
                ToolCall(
                    id = call["id"]?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
                        ?: "local-${UUID.randomUUID()}",
                    name = name,
                    argumentsJson = arguments.toString(),
                )
            }
        } else {
            emptyList()
        }
        return LocalFinish(
            calls = calls,
            inputTokens = result["input"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
            outputTokens = result["output"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
            stopReason = if (calls.isNotEmpty()) "tool_calls" else if (ended) "stop" else "length",
        )
    }

    /** Messages for a model that should not see tool traffic (plain chat). */
    fun plain(messages: List<AiPromptMessage>): List<AiPromptMessage> = messages
        .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
        .map { it.copy(toolCalls = emptyList(), toolCallId = null, toolName = null) }
        .filter { it.role == MessageRole.USER || it.content.isNotBlank() }
}
