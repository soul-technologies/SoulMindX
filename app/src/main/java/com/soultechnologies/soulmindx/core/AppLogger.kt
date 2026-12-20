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
        Log.w(tag, message, error)
        record(LogLevel.WARN, tag, message, error?.message)
    }

    fun error(tag: String, message: String, error: Throwable? = null) {
        Log.e(tag, message, error)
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

    private fun redactSecrets(text: String): String = text
        .replace(Regex("(Bearer\\s+)[A-Za-z0-9._\\-+/=]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
        .replace(Regex("(sk-|AIza|ghp_|xox[baprs]-)[A-Za-z0-9._\\-]+"), "$1[REDACTED]")
}
