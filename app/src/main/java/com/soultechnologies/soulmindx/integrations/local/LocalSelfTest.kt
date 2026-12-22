package com.soultechnologies.soulmindx.integrations.local

import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The app asking itself the only question that matters for a phone model: can this one actually
 * call a tool?
 *
 * It is one prompt with one harmless tool. Nothing is carried out, nothing reaches the registry
 * and no approval card appears, because the tool is a test tool the model is asked to call and
 * the answer is read, not run. That keeps the test safe to press with any model loaded and any
 * permission mode set.
 *
 * The verdict is a value here rather than a sentence in the screen, so a JVM test can hold it:
 * a call that parsed, a call whose arguments did not, a model that answered in words, and a run
 * that failed.
 */
object LocalSelfTest {

    const val TOOL = "echo"

    /** The one tool the model is offered. It repeats text; it touches nothing. */
    val tools: List<ToolSpec> = listOf(
        ToolSpec(
            name = TOOL,
            description = "Repeat the text back to the caller.",
            parametersJson = """{"type":"object","properties":{"text":{"type":"string","description":"The text to repeat"}},"required":["text"]}"""
        )
    )

    /** Said to the model, so a model that can call a tool has every reason to. */
    const val INSTRUCTION: String =
        "You are being tested. Call the echo tool with the text soulmind. " +
            "Call the tool; do not answer in words."

    const val PROMPT: String = "Call the echo tool with the text soulmind."

    enum class Outcome { CALLED, NO_CALL, ERROR }

    data class Result(
        val outcome: Outcome,
        val tool: String = "",
        val arguments: String = "",
        /** The call carried the required text argument, so the app would have run it. */
        val argumentsOk: Boolean = false,
        val seconds: Double = 0.0,
        val decodePerSecond: Double = 0.0,
        val said: String = "",
        val error: String = "",
    )

    /**
     * What happened, from what came back. [failure] is the engine's own error, if it gave one.
     */
    fun read(
        calls: List<ToolCall>,
        text: String,
        seconds: Double,
        decodePerSecond: Double,
        failure: String? = null,
    ): Result {
        if (!failure.isNullOrBlank()) {
            return Result(Outcome.ERROR, seconds = seconds, error = failure)
        }
        val call = calls.firstOrNull()
            ?: return Result(
                Outcome.NO_CALL,
                seconds = seconds,
                decodePerSecond = decodePerSecond,
                said = text.trim().take(400),
            )
        val arguments = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
        val carried = arguments?.get("text")?.jsonPrimitive?.content?.isNotBlank() == true
        val shown = arguments?.entries?.joinToString(", ") { entry ->
            val value = runCatching { entry.value.jsonPrimitive.content }.getOrNull() ?: entry.value.toString()
            "${entry.key} = ${value.take(80)}"
        }.orEmpty()
        return Result(
            outcome = Outcome.CALLED,
            tool = call.name,
            arguments = shown,
            argumentsOk = carried,
            seconds = seconds,
            decodePerSecond = decodePerSecond,
            said = text.trim().take(400),
        )
    }
}
