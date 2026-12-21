package com.soultechnologies.soulmindx.integrations.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Splits a local answer into thinking and answer, adapted from SoulMind v1.6.
 *
 * When the model's template marks thinking, the native side already separates it and this
 * passes it straight through. When a template leaves `think` markers in the text instead, this
 * holds the marker back until it knows which side the text belongs to, so the chat never
 * shows half a tag or files the answer as reasoning.
 */
internal class LocalReasoningStream {

    private enum class Phase { START, THINKING, ANSWER }

    private var phase = Phase.START
    private val pending = StringBuilder()

    fun events(data: String): List<LocalEvent> = buildList {
        val item = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@buildList
        item["status"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let {
            add(LocalEvent.Status(it))
            return@buildList
        }
        item["thinking"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let {
            // The template separated it: whatever is held belongs to the answer.
            pending.clear()
            phase = Phase.ANSWER
            add(LocalEvent.Thinking(it))
        }
        item["text"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let {
            pending.append(it)
            drain(this)
        }
    }

    /** Whatever is still held when the turn ends. */
    fun finish(): List<LocalEvent> {
        if (pending.isEmpty()) return emptyList()
        val value = pending.toString()
        pending.clear()
        return listOf(
            if (phase == Phase.THINKING) LocalEvent.Thinking(value) else LocalEvent.Text(value)
        )
    }

    private fun drain(output: MutableList<LocalEvent>) {
        if (phase == Phase.START) {
            val text = pending.toString().trimStart()
            // Not enough characters yet to tell a marker from ordinary text.
            if (text.length < OPEN.length && OPEN.startsWith(text)) return
            if (text.startsWith(OPEN)) {
                pending.clear()
                pending.append(text.removePrefix(OPEN))
                phase = Phase.THINKING
            } else {
                phase = Phase.ANSWER
            }
        }
        if (phase == Phase.THINKING) {
            val index = pending.indexOf(CLOSE)
            if (index >= 0) {
                if (index > 0) output.add(LocalEvent.Thinking(pending.substring(0, index)))
                pending.delete(0, index + CLOSE.length)
                phase = Phase.ANSWER
            } else {
                val text = pending.toString()
                // Hold back anything that could be the beginning of the closing marker.
                val held = (1 until CLOSE.length).lastOrNull { text.endsWith(CLOSE.take(it)) } ?: 0
                val ready = text.length - held
                if (ready > 0) {
                    output.add(LocalEvent.Thinking(text.take(ready)))
                    pending.delete(0, ready)
                }
            }
        }
        if (phase == Phase.ANSWER && pending.isNotEmpty()) {
            output.add(LocalEvent.Text(pending.toString()))
            pending.clear()
        }
    }

    private companion object {
        const val OPEN = "<think>"
        const val CLOSE = "</think>"
    }
}
