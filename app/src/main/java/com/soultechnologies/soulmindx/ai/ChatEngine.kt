package com.soultechnologies.soulmindx.ai

import com.soultechnologies.soulmindx.core.MessageRole
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** What the chat engine reports while it works a turn. */
sealed class ChatEvent {
    data class Text(val delta: String) : ChatEvent()
    data class Thinking(val delta: String) : ChatEvent()
    data class ToolStarted(val call: ToolCall) : ChatEvent()
    data class ToolFinished(val result: ToolResult) : ChatEvent()
    /** One completed model turn: its text plus any tools it asked for. */
    data class AssistantTurn(
        val text: String,
        val thinking: String,
        val toolCalls: List<ToolCall>
    ) : ChatEvent()
    data class Failed(val message: String) : ChatEvent()
    data class Done(val latencyMs: Long, val rounds: Int) : ChatEvent()
}

/**
 * Runs one user turn to completion: stream the model, execute any tool calls it asks
 * for, feed the results back, and repeat until the model answers without tools.
 *
 * The loop is provider agnostic because [AiProviderClient] already normalises the three
 * wire formats; this class only owns the ordering and the cap on rounds.
 */
class ChatEngine(
    private val aiClient: AiProviderClient,
    /** Present when the app carries on-device inference; used only for the local provider. */
    private val localTransport: com.soultechnologies.soulmindx.integrations.local.LocalTransport? = null,
) {

    fun run(
        initial: AiRequestConfig,
        registry: ToolRegistry,
        // Four rounds, not eight: every extra round is another full request with the whole
        // conversation and every tool result in it, and on his phone that is the wait he feels.
        maxRounds: Int = 4,
        // The on-device turn gets a small, ordered tool set; the cloud turns keep every tool.
        toolOrder: List<String> = emptyList(),
        toolLimit: Int = Int.MAX_VALUE
    ): Flow<ChatEvent> = flow {
        val history = initial.messages.toMutableList()
        // The tools follow the request: the few that could serve what he just asked, or the
        // eight that cover a phone when nothing matches. Cloud turns keep every tool.
        val asked = initial.messages.lastOrNull { it.role == MessageRole.USER }?.content.orEmpty()
        val offered = LocalToolSelection.forRequest(asked, registry.specs(), toolOrder, toolLimit)
        val started = System.currentTimeMillis()
        var rounds = 0

        while (true) {
            val config = initial.copy(messages = history, tools = offered)
            val text = StringBuilder()
            val thinking = StringBuilder()
            var calls: List<ToolCall> = emptyList()
            var failure: String? = null

            val stream = if (config.kind == com.soultechnologies.soulmindx.core.ProviderKind.ON_DEVICE && localTransport != null) {
                localTransport.stream(config)
            } else {
                aiClient.streamChat(config)
            }
            stream.collect { event ->
                when (event) {
                    is AiStreamEvent.Delta -> {
                        text.append(event.text)
                        emit(ChatEvent.Text(event.text))
                    }
                    is AiStreamEvent.Thinking -> {
                        thinking.append(event.text)
                        emit(ChatEvent.Thinking(event.text))
                    }
                    is AiStreamEvent.ToolCallsRequested -> {
                        calls = event.calls
                    }
                    is AiStreamEvent.Completed -> {
                        if (event.toolCalls.isNotEmpty()) calls = event.toolCalls
                        if (text.isEmpty() && event.fullText.isNotEmpty()) text.append(event.fullText)
                        if (thinking.isEmpty() && event.fullThinking.isNotEmpty()) thinking.append(event.fullThinking)
                    }
                    is AiStreamEvent.Failed -> failure = event.message
                }
            }

            if (failure != null) {
                emit(ChatEvent.Failed(failure))
                return@flow
            }

            emit(ChatEvent.AssistantTurn(text.toString(), thinking.toString(), calls))
            history += AiPromptMessage(
                role = MessageRole.ASSISTANT,
                content = text.toString(),
                toolCalls = calls
            )

            if (calls.isEmpty()) {
                emit(ChatEvent.Done(System.currentTimeMillis() - started, rounds))
                return@flow
            }

            rounds++
            if (rounds > maxRounds) {
                emit(ChatEvent.Failed("Stopped after $maxRounds tool rounds without a final answer."))
                return@flow
            }

            calls.forEach { call ->
                emit(ChatEvent.ToolStarted(call))
                val result = registry.execute(call)
                emit(ChatEvent.ToolFinished(result))
                // A tool that returns a whole file or a screen dump would otherwise be resent in
                // every later round, which is slow and buries the conversation under it.
                val kept = result.content.take(MAX_TOOL_RESULT_CHARS)
                history += AiPromptMessage(
                    role = MessageRole.TOOL,
                    content = if (result.isError) "ERROR: $kept" else kept,
                    toolCallId = result.callId,
                    toolName = result.name
                )
            }
        }
    }

    private companion object {
        /** Enough for a file listing, a command's output or a screen read; not a whole file. */
        const val MAX_TOOL_RESULT_CHARS = 6000
    }
}
