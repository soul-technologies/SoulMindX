package com.soultechnologies.soulmindx.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class LogLevel { INFO, WARN, ERROR }

data class DiagnosticEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val level: LogLevel,
    val tag: String,
    val message: String,
    val detail: String? = null,
)

/**
 * Structured ring-buffer logger replacing silent/empty catch blocks.
 * Never logs API keys, authorization headers, or raw credentials.
 */
object AppLogger {
    private const val MAX_ENTRIES = 120
    private val _entries = MutableStateFlow<List<DiagnosticEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticEntry>> = _entries.asStateFlow()

    fun info(tag: String, message: String) {
        Log.i(tag, message)
        record(LogLevel.INFO, tag, message, null)
    }

    fun warn(tag: String, message: String, error: Throwable? = null) {
        // The throwable itself is never handed to logcat: its message and stack can carry a URL
        // with an API key in it, which the string redaction below would not reach.
        Log.w(tag, redactSecrets(message) + describe(error))
        record(LogLevel.WARN, tag, message, error?.message)
    }

    fun error(tag: String, message: String, error: Throwable? = null) {
        Log.e(tag, redactSecrets(message) + describe(error))
        record(LogLevel.ERROR, tag, message, error?.message)
    }

    fun clear() {
        _entries.value = emptyList()
    }

    private fun record(level: LogLevel, tag: String, message: String, detail: String?) {
        val redacted = redactSecrets(message)
        val redactedDetail = detail?.let(::redactSecrets)
        val entry = DiagnosticEntry(level = level, tag = tag, message = redacted, detail = redactedDetail)
        _entries.update { current ->
            (listOf(entry) + current).take(MAX_ENTRIES)
        }
    }

    /** What to log about a failure: its type and a redacted message, never the stack trace. */
    private fun describe(error: Throwable?): String {
        if (error == null) return ""
        val message = redactSecrets(error.message.orEmpty())
        val type = error.javaClass.simpleName
        return if (message.isBlank()) " | $type" else " | $type: $message"
    }

    private fun redactSecrets(text: String): String = text
        .replace(Regex("(Bearer\\s+)[A-Za-z0-9._\\-+/=]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
        .replace(Regex("(sk-|AIza|ghp_|xox[baprs]-)[A-Za-z0-9._\\-]+"), "$1[REDACTED]")
}
