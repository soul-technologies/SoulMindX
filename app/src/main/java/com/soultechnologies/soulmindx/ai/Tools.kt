package com.soultechnologies.soulmindx.ai

import kotlinx.serialization.json.JsonObject

/**
 * A tool the model is allowed to call.
 *
 * [parametersJson] is a JSON Schema object describing the arguments, exactly as the
 * provider expects it ("type":"object", "properties":{...}, "required":[...]).
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val parametersJson: String
)

/** One tool invocation requested by the model. */
data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

/** The outcome of running a tool call, fed back to the model. */
data class ToolResult(
    val callId: String,
    val name: String,
    val content: String,
    val isError: Boolean = false
)

/** What the approval gate decided about one tool call. */
enum class ApprovalDecision { APPROVED, REFUSED, PENDING }

/** Executes a single tool call. Implementations must never throw; they return an error result. */
interface ToolExecutor {
    suspend fun execute(call: ToolCall): ToolResult
}

/**
 * Registry of the tools available for a conversation turn.
 *
 * A tool is offered to the model only when it has both a spec and a handler, so a
 * permission that is missing (no Shizuku, no accessibility service) removes the tool
 * from the model's menu instead of producing a call that fails later.
 */
class ToolRegistry {
    private val specs = LinkedHashMap<String, ToolSpec>()
    private val handlers = LinkedHashMap<String, suspend (ToolCall) -> ToolResult>()

    fun register(spec: ToolSpec, handler: suspend (ToolCall) -> ToolResult): ToolRegistry {
        specs[spec.name] = spec
        handlers[spec.name] = handler
        return this
    }

    fun specs(): List<ToolSpec> = specs.values.toList()

    fun has(name: String): Boolean = handlers.containsKey(name)

    /**
     * Asked before any tool runs. Null means run without asking. The app installs the
     * approval broker here, so every path (chat, code mode, automations, proofs) passes
     * through the same gate.
     */
    var gate: (suspend (ToolSpec?, ToolCall) -> ApprovalDecision)? = null

    suspend fun execute(call: ToolCall): ToolResult {
        // The only refusal that is not the user's: a name that is not in the registry at all,
        // which is how an invented tool name is caught instead of executed.
        val handler = handlers[call.name]
            ?: return ToolResult(call.id, call.name, "Unknown tool: ${call.name}. Nothing was run.", isError = true)
        when (gate?.invoke(specs[call.name], call) ?: ApprovalDecision.APPROVED) {
            ApprovalDecision.APPROVED -> Unit
            ApprovalDecision.REFUSED ->
                return ToolResult(call.id, call.name, "The user refused this action. Nothing was run.", isError = true)
            ApprovalDecision.PENDING ->
                return ToolResult(call.id, call.name, "Waiting for the user's approval. Nothing was run yet.", isError = true)
        }
        return runCatching { handler(call) }.getOrElse { err ->
            ToolResult(call.id, call.name, "Tool failed: ${err.message ?: err::class.simpleName}", isError = true)
        }
    }
}

/** Minimal JSON-Schema helpers so tool specs stay readable in code. */
object ToolSchema {
    fun obj(vararg properties: Pair<String, String>, required: List<String> = emptyList()): String {
        val props = properties.joinToString(",") { (name, schema) -> "\"$name\":$schema" }
        val req = required.joinToString(",") { "\"$it\"" }
        return buildString {
            append("{\"type\":\"object\",\"properties\":{")
            append(props)
            append("}")
            if (required.isNotEmpty()) {
                append(",\"required\":[")
                append(req)
                append("]")
            }
            append("}")
        }
    }

    fun string(description: String, enum: List<String> = emptyList()): String = buildString {
        append("{\"type\":\"string\",\"description\":")
        append(JsonString.quote(description))
        if (enum.isNotEmpty()) {
            append(",\"enum\":[")
            append(enum.joinToString(",") { JsonString.quote(it) })
            append("]")
        }
        append("}")
    }

    fun integer(description: String): String =
        "{\"type\":\"integer\",\"description\":${JsonString.quote(description)}}"

    fun boolean(description: String): String =
        "{\"type\":\"boolean\",\"description\":${JsonString.quote(description)}}"

    fun objectRef(description: String): String =
        "{\"type\":\"object\",\"description\":${JsonString.quote(description)}}"
}

/** Tiny JSON string quoting helper (no dependency on the serialization runtime here). */
object JsonString {
    fun quote(value: String): String {
        val sb = StringBuilder("\"")
        value.forEach { ch ->
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append("\"")
        return sb.toString()
    }
}

/** Parsed arguments, tolerant of an empty or malformed object. */
fun parseToolArguments(raw: String): JsonObject =
    runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw).let {
        if (it is JsonObject) it else JsonObject(emptyMap())
    } }.getOrDefault(JsonObject(emptyMap()))
