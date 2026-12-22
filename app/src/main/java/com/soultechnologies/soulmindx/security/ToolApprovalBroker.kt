package com.soultechnologies.soulmindx.security

import com.soultechnologies.soulmindx.ai.ApprovalDecision
import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.data.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlinx.coroutines.sync.withLock

/** One action waiting for the user's tap, written so he can read it without a manual. */
data class ApprovalRequest(
    val id: String,
    val tool: String,
    /** The tool's name, in English: the card translates it. */
    val title: String,
    val target: String,
    val argument: String,
)

/**
 * The one place a tool action can be stopped.
 *
 * Every tool call passes through here before it runs: with the default mode the app
 * asks, and nothing happens until the user taps Approve. A tool he has explicitly
 * exempted runs without asking, and that exemption is his to revoke. An automation that
 * would act while he is away does not act: it reports the request and waits.
 */
class ToolApprovalBroker(private val settings: SettingsRepository) {

    private val _pending = MutableStateFlow<ApprovalRequest?>(null)
    val pending: StateFlow<ApprovalRequest?> = _pending.asStateFlow()

    @Volatile
    private var waiter: CompletableDeferred<Boolean>? = null

    /**
     * The gate handed to a tool registry.
     *
     * @param interactive true when a screen is in front of the user, so the card can be
     * shown and answered. A background automation passes false and gets PENDING instead.
     */
    private val oneAtATime = kotlinx.coroutines.sync.Mutex()

    /**
     * One card at a time. Two conversations can be generating at once, and a single waiter slot
     * meant the second request overwrote the first, whose turn then hung with no card at all.
     */
    fun gate(mode: PermissionMode, interactive: Boolean): suspend (ToolSpec?, ToolCall) -> ApprovalDecision =
        { spec, call ->
            if (interactive) {
                // The lock is held while a person answers. If the card is never answered it is
                // released and the request reported as pending, so one card cannot freeze every
                // later approval in the app.
                kotlinx.coroutines.withTimeoutOrNull(APPROVAL_WAIT_MS) {
                    oneAtATime.withLock { decide(mode, interactive, spec, call) }
                } ?: ApprovalDecision.PENDING
            } else {
                decide(mode, interactive, spec, call)
            }
        }

    private suspend fun decide(
        mode: PermissionMode,
        interactive: Boolean,
        spec: ToolSpec?,
        call: ToolCall,
    ): ApprovalDecision {
        if (mode == PermissionMode.FULL_AUTO) return ApprovalDecision.APPROVED
        // "Do not ask again" never covers a tool that can run commands or destroy files: a
        // single mis-tap must not turn those into silent actions.
        if (call.name in settings.autoApproveTools() && call.name !in ALWAYS_ASK) {
            return ApprovalDecision.APPROVED
        }
        val request = describe(spec, call)
        if (!interactive) {
            // Nobody is here to answer, so no card is left waiting on a screen he cannot see:
            // the caller reports the request in the automation's own status and notification.
            return ApprovalDecision.PENDING
        }
        val answer = CompletableDeferred<Boolean>()
        waiter = answer
        _pending.value = request
        val approved = answer.await()
        waiter = null
        _pending.value = null
        return if (approved) ApprovalDecision.APPROVED else ApprovalDecision.REFUSED
    }

    fun approve() {
        runCatching { waiter?.complete(true) }
    }

    fun refuse() {
        runCatching { waiter?.complete(false) }
    }

    /** "Do not ask again" for this tool only, from his own tap. Revocable in settings. */
    suspend fun approveAlways(tool: String) {
        if (tool in ALWAYS_ASK) {
            // He asked not to be asked again about something that must always ask.
            approve()
            return
        }
        settings.setAutoApprove(tool, true)
        approve()
    }

    private fun describe(spec: ToolSpec?, call: ToolCall): ApprovalRequest {
        val title = TOOL_NAMES[call.name] ?: spec?.description?.take(60) ?: call.name
        val fields = parseArguments(call.argumentsJson)
        val target = fields["path"]
            ?: fields["command"]
            ?: fields["text"]
            ?: fields["target"]
            ?: fields["name"]
            ?: ""
        val argument = fields.entries
            .filter { it.key != "path" }
            .joinToString(if (com.soultechnologies.soulmindx.ui.i18n.Lang.isArabic) "\u060C " else ", ") {
                "${it.key}: ${it.value.take(120)}"
            }
            .ifBlank { call.argumentsJson.take(200) }
        return ApprovalRequest(
            id = UUID.randomUUID().toString(),
            tool = call.name,
            title = title,
            target = target.take(200),
            argument = argument,
        )
    }

    /** A flat read of the JSON arguments: enough to describe the action in plain words. */
    private fun parseArguments(json: String): Map<String, String> {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return emptyMap()
        val body = trimmed.substring(1, trimmed.length - 1)
        val out = LinkedHashMap<String, String>()
        var depth = 0
        var inString = false
        var escaped = false
        var current = StringBuilder()
        val parts = mutableListOf<String>()
        body.forEach { ch ->
            when {
                escaped -> { current.append(ch); escaped = false }
                ch == '\\' && inString -> { current.append(ch); escaped = true }
                ch == '"' -> { inString = !inString; current.append(ch) }
                ch == '{' || ch == '[' -> { depth++; current.append(ch) }
                ch == '}' || ch == ']' -> { depth--; current.append(ch) }
                ch == ',' && depth == 0 && !inString -> { parts.add(current.toString()); current = StringBuilder() }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) parts.add(current.toString())
        parts.forEach { part ->
            val colon = part.indexOf(':')
            if (colon <= 0) return@forEach
            val key = part.substring(0, colon).trim().trim('"')
            val value = part.substring(colon + 1).trim().trim('"')
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    companion object {
        /** Tools that always show the card, whatever he tapped before. */
        val ALWAYS_ASK = setOf("run_shell", "delete_entry", "screen_tap", "screen_type")

        /** How long a card waits for him before it is reported as pending. */
        const val APPROVAL_WAIT_MS = 120_000L

        /**
         * How each tool is named to him. English here and translated by the card, so the same
         * card reads in whichever language the app is in.
         */
        private val TOOL_NAMES = mapOf(
            "list_files" to "List files",
            "read_file" to "Read a file",
            "write_file" to "Write a file",
            "create_folder" to "Create a folder",
            "delete_entry" to "Delete a file or folder",
            "run_shell" to "Run a terminal command",
            "screen_read" to "Read the screen",
            "screen_tap" to "Tap on the screen",
            "screen_type" to "Type on the screen",
            "screen_scroll" to "Scroll the screen",
        )
    }
}
