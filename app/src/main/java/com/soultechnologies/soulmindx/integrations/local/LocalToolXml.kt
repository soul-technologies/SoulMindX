package com.soultechnologies.soulmindx.integrations.local

import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * LFM3 writes a tool call as XML, not JSON:
 *
 * ```
 * <tool_call>
 * <function=get_weather>
 * <parameter=city>
 * Paris
 * </parameter>
 * </function>
 * </tool_call>
 * ```
 *
 * llama.cpp normally turns that into a structured call before it reaches the app, because the
 * engine applies the model's own chat template and parses the result. This is the app's own
 * reader for the case where it does not: a call the engine left as text is still a call, and a
 * call that cannot be run is refused with a reason instead of being half applied.
 *
 * The format is Liquid's, documented as a superset of Qwen3-Coder's, so a Qwen3-Coder answer
 * parses here too.
 */
internal object LocalToolXml {

    sealed interface Parsed {
        data class Calls(val calls: List<ToolCall>) : Parsed
        /** It looked like a call and cannot be run: never half applied. */
        data class Refused(val reason: String) : Parsed
        /** No call in the text at all: an ordinary answer. */
        data object None : Parsed
    }

    private const val OPEN = "<tool_call>"
    private val block = Regex("<tool_call>(.*?)</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val function = Regex("<function\\s*=\\s*([^>\\s]+)\\s*>")
    private val parameter = Regex(
        "<parameter\\s*=\\s*([^>\\s]+)\\s*>(.*?)(?:</parameter>|(?=<parameter\\s*=)|(?=</function>)|(?=</tool_call>)|$)",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    fun parse(text: String, tools: List<ToolSpec>): Parsed {
        if (!text.contains(OPEN)) return Parsed.None
        val blocks = block.findAll(text).toList()
        if (blocks.isEmpty()) return Parsed.Refused("a tool call block was opened and never closed")
        val calls = mutableListOf<ToolCall>()
        for (each in blocks) {
            val body = each.groupValues[1]
            val name = function.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            if (name.isEmpty()) return Parsed.Refused("a tool call has no function name")
            val spec = tools.firstOrNull { it.name == name }
                ?: return Parsed.Refused("the model asked for $name, which this app does not offer")
            val arguments = buildJsonObject {
                parameter.findAll(body).forEach { match ->
                    put(match.groupValues[1].trim(), value(match.groupValues[2]))
                }
            }
            val required = runCatching {
                Json.parseToJsonElement(spec.parametersJson).jsonObject["required"]?.jsonArray
            }.getOrNull()
            for (item in required.orEmpty()) {
                val key = item.jsonPrimitive.content
                if (!arguments.containsKey(key)) {
                    return Parsed.Refused("the call to $name is missing $key")
                }
            }
            calls += ToolCall(
                id = "lfm-" + UUID.randomUUID(),
                name = name,
                argumentsJson = arguments.toString()
            )
        }
        return Parsed.Calls(calls)
    }

    /** The answer without the call blocks, so the words he reads are the words meant for him. */
    fun strip(text: String): String = block.replace(text, "").trim()

    /** A parameter value: numbers, booleans and nested JSON stay as they are, the rest is text. */
    private fun value(raw: String): JsonElement {
        val text = raw.trim().removeSurrounding("\"")
        val literal = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return when {
            literal is JsonArray || literal is JsonObject -> literal
            literal is JsonPrimitive && !literal.isString -> literal
            else -> JsonPrimitive(text)
        }
    }
}
