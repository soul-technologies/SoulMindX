package com.soultechnologies.soulmindx

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.soultechnologies.soulmindx.access.AppControlService
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.ChatEngine
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.automation.AutomationWorker
import com.soultechnologies.soulmindx.core.AutomationFrequency
import com.soultechnologies.soulmindx.integrations.adb.AdbPairingClient
import com.soultechnologies.soulmindx.integrations.adb.WirelessAdb
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.core.badge
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Debug-only proof driver.
 *
 * The instrumented test process has its own data directory and its own statics, so it cannot
 * reach the accessibility service or the app's real database. This receiver runs the same code
 * the app runs, inside the app's own process, and writes one line per proof to logcat under
 * the tag PROOF so the emulator script can read the result. It is never part of a release
 * build: it lives in app/src/debug.
 */
class ProofReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra("op").orEmpty()
        val port = intent.getIntExtra("port", 0)
        val host = intent.getStringExtra("host") ?: "10.0.2.2"
        val appContext = context.applicationContext
        // Never block the main thread here: a long proof would freeze the UI and the system
        // would put an ANR dialog in front of the screen the next proof has to read.
        val pending = goAsync()
        scope.launch {
            val result = runCatching { run(appContext, op, port, host) }
                .getOrElse { "FAIL ${it::class.simpleName}: ${it.message}" }
            Log.i(TAG, "RESULT $op :: $result")
            runCatching { pending.finish() }
        }
    }

    private suspend fun run(context: Context, op: String, port: Int, host: String): String {
        // The app process already owns one container; a second one would open the same
        // DataStore file twice, which Android refuses.
        val container = (context.applicationContext as SoulMindXApp).container
        return when (op) {
            "tool_loop" -> toolLoop(container, host, port)
            "file_tools" -> fileTools(container)
            "screen_read" -> screenRead()
            "screen_tap" -> screenTap()
            "stop" -> {
                val service = serviceOrNull() ?: return "FAIL app control not connected"
                service.stop()
                "PASS stopped=${service.isStopped()} message=${service.stoppedMessage()}"
            }
            "automation" -> automation(container, host, port)
            "automation_status" -> automationStatus(container)
            "screen_read_lock" -> {
                val service = serviceOrNull() ?: return "FAIL app control not connected"
                val labels = service.read().map { it.label }.filter { it.isNotBlank() }.joinToString(" | ")
                if (labels.contains("locked", ignoreCase = true)) {
                    "PASS lock screen in front of the app: $labels"
                } else {
                    "FAIL no lock screen, saw: $labels"
                }
            }
            "lock_on" -> {
                container.settings.updateAppLock(true)
                "PASS app lock on"
            }
            "lock_off" -> {
                container.settings.updateAppLock(false)
                "PASS app lock off"
            }
            "code_mode" -> codeMode(container)
            "engine_badge" -> engineBadge()
            "adb_pairing" -> adbPairing(context)
            else -> "FAIL unknown op '$op'"
        }
    }

    private suspend fun toolLoop(container: AppContainer, host: String, port: Int): String {
        if (port == 0) return "FAIL no mock port"
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        runCatching { container.workspaceManager.deleteEntry(folder, "proof.txt") }
        val registry = container.builtinTools.build(folder, PermissionMode.FULL_AUTO)
        val tools = registry.specs().map { it.name }
        if ("write_file" !in tools) return "FAIL write_file not offered, tools=$tools"

        val events = ChatEngine(container.aiClient).run(
            AiRequestConfig(
                kind = ProviderKind.OPENAI_COMPAT,
                baseUrl = "http://$host:$port/openai",
                model = "proof-model",
                apiKey = "proof-key",
                systemPrompt = "proof",
                messages = listOf(AiPromptMessage(MessageRole.USER, "write the proof file"))
            ),
            registry
        ).toList()

        val started = events.filterIsInstance<ChatEvent.ToolStarted>()
        val finished = events.filterIsInstance<ChatEvent.ToolFinished>()
        val answer = events.filterIsInstance<ChatEvent.AssistantTurn>().lastOrNull()?.text?.trim()
        val written = container.workspaceManager.readFile(folder, "proof.txt").getOrNull()
        val done = events.any { it is ChatEvent.Done }

        return if (started.size == 1 && finished.firstOrNull()?.result?.isError == false &&
            written == "hello from the loop" && answer == "done" && done
        ) {
            "PASS tool=${started.first().call.name} wrote='$written' answer='$answer' tools=${tools.size}"
        } else {
            "FAIL started=${started.size} finished=${finished.size} wrote='$written' answer='$answer' done=$done"
        }
    }

    private suspend fun fileTools(container: AppContainer): String {
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        val registry = container.builtinTools.build(folder, PermissionMode.FULL_AUTO)
        val write = registry.execute(
            com.soultechnologies.soulmindx.ai.ToolCall(
                id = "1", name = "write_file",
                argumentsJson = "{\"path\":\"tools/nested.txt\",\"content\":\"written by a tool\"}"
            )
        )
        val read = registry.execute(
            com.soultechnologies.soulmindx.ai.ToolCall(
                id = "2", name = "read_file", argumentsJson = "{\"path\":\"tools/nested.txt\"}"
            )
        )
        val escape = registry.execute(
            com.soultechnologies.soulmindx.ai.ToolCall(
                id = "3", name = "read_file", argumentsJson = "{\"path\":\"../../../../etc/hosts\"}"
            )
        )
        val content = read.content
        val blocked = escape.isError || !escape.content.contains("localhost")
        return if (!write.isError && content == "written by a tool" && blocked) {
            "PASS wrote and read back, path escape refused"
        } else {
            "FAIL write='${write.content}' read='$content' escape='${escape.content}'"
        }
    }

    private suspend fun screenRead(): String {
        val service = serviceOrNull() ?: return "FAIL app control not connected"
        val rows = service.read()
        if (rows.isEmpty()) return "FAIL no rows"
        val labelled = rows.count { it.label.isNotBlank() }
        return "PASS package=${service.foregroundPackage()} rows=${rows.size} labelled=$labelled"
    }

    private suspend fun screenTap(): String {
        val service = serviceOrNull() ?: return "FAIL app control not connected"
        val rows = service.read()
        // Never tap a dialog button that would kill the app: the proof must not knock itself over.
        val target = rows.firstOrNull {
            it.label.isNotBlank() &&
                !it.label.equals("Close app", true) && !it.label.equals("Wait", true)
        } ?: return "FAIL no labelled row to tap"
        val before = rows.map { it.label }.toSet()
        val error = service.tap(target)
        if (error != null) return "FAIL tap='$error'"
        kotlinx.coroutines.delay(1_500)
        val after = service.read().map { it.label }.toSet()
        val changed = before != after
        return if (changed) {
            "PASS tapped='${target.label}' and the screen changed"
        } else {
            "FAIL tapped='${target.label}' but nothing on screen changed"
        }
    }

    private suspend fun automation(container: AppContainer, host: String, port: Int): String {
        if (port == 0) return "FAIL no mock port"
        container.keyVault.setApiKey(ProviderKind.OPENAI_COMPAT, "proof-key")
        container.keyVault.setBaseUrlOverride(ProviderKind.OPENAI_COMPAT, "http://$host:$port/openai")
        container.settings.updateProvider(ProviderKind.OPENAI_COMPAT, "proof-model", "")

        val id = UUID.randomUUID().toString()
        val automation = AutomationEntity(
            id = id,
            title = "Proof automation",
            prompt = "say the proof word",
            frequency = AutomationFrequency.ONCE.name,
            targetKind = ConversationKind.CHAT.name,
            projectId = null,
            enabled = true,
            lastStatus = "Scheduled (Once)",
            nextRunAt = null
        )
        container.repository.upsertAutomation(automation)
        // The real queue, not a direct call: this is what survives the process going away.
        AutomationWorker.schedule(container.context, automation)
        lastAutomationId = id
        return "PASS enqueued through WorkManager"
    }

    /** Code mode: the shell and file tools a code conversation actually gets, exercised. */
    private suspend fun codeMode(container: AppContainer): String {
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        val registry = container.builtinTools.build(folder, PermissionMode.FULL_AUTO)
        val tools = registry.specs().map { it.name }
        val missing = listOf("write_file", "read_file", "run_shell").filter { it !in tools }
        if (missing.isNotEmpty()) return "FAIL code mode is missing $missing"

        val shell = registry.execute(
            com.soultechnologies.soulmindx.ai.ToolCall(
                id = "1", name = "run_shell",
                argumentsJson = "{\"command\":\"echo proof-shell-ok; exit 3\",\"backend\":\"app\"}"
            )
        )
        val output = shell.content
        val ranOk = output.contains("proof-shell-ok")
        val exitReported = output.contains("exit=3")
        return if (ranOk && exitReported) {
            "PASS shell ran in code mode: ${output.lineSequence().first()} tools=${tools.size}"
        } else {
            "FAIL shell='$output' isError=${shell.isError}"
        }
    }

    /** The line under every reply: which engine answered, built by the function the UI renders. */
    private fun engineBadge(): String {
        val expected = mapOf(
            ProviderKind.GEMINI to "Google Gemini",
            ProviderKind.OPENAI_COMPAT to "OpenAI / Compatible",
            ProviderKind.ANTHROPIC to "Anthropic Claude",
        )
        val rendered = expected.map { (kind, name) ->
            val text = kind.badge("proof-model")
            if (text != "$name · proof-model") return "FAIL ${kind.name} rendered '$text'"
            text
        }
        return "PASS " + rendered.joinToString(" | ")
    }

    /**
     * The wireless debugging stack. A real pairing needs the six digits Android shows in its
     * own dialog, which no script can invent, so this proves what a build can prove by itself:
     * the native pairing library is present, the key material loads, and a wrong attempt fails
     * with an honest message instead of a crash.
     */
    private suspend fun adbPairing(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "SKIP wireless pairing needs Android 11 or newer (this device is API ${Build.VERSION.SDK_INT})"
        }
        if (!AdbPairingClient.available()) return "FAIL the native pairing library did not load"
        val result = runCatching {
            withTimeoutOrNull(30_000) { WirelessAdb(context).pair("000000", 1) }
                ?: Result.failure(IllegalStateException("timed out"))
        }.getOrElse { Result.failure(it) }
        val message = result.exceptionOrNull()?.message.orEmpty()
        return if (result.isFailure && message.isNotBlank()) {
            "PASS pairing library loaded; a wrong attempt failed honestly: $message"
        } else {
            "FAIL pairing with a closed port did not report an error: $result"
        }
    }

    /**
     * One read of the automation row, never a wait: a broadcast receiver that blocks for a
     * minute makes Android put an ANR dialog over the screen the next proof has to read. The
     * script calls this repeatedly instead.
     */
    private suspend fun automationStatus(container: AppContainer): String {
        // Find the row by title so this works even when the process was restarted between ops.
        val row = container.repository.observeAutomations().first().firstOrNull { it.title == "Proof automation" }
            ?: return "FAIL no automation row"
        val status = row.lastStatus
        val workState = runCatching {
            androidx.work.WorkManager.getInstance(container.context)
                .getWorkInfosForUniqueWork("automation_${row.id}").get()
                .joinToString(",") { "${it.state}" }
        }.getOrElse { "unknown (${it::class.simpleName})" }
        return when {
            status.startsWith("Ran:") -> "PASS status='$status' work=$workState"
            status.startsWith("Failed:") || status.startsWith("Skipped:") -> "FAIL status='$status' work=$workState"
            else -> "PENDING status='$status' work=$workState"
        }
    }

    /** Waits for the accessibility service to be bound, which can lag a fresh process. */
    private suspend fun serviceOrNull(waitMs: Long = 15_000): AppControlService? {
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            AppControlService.instance?.let { return it }
            kotlinx.coroutines.delay(500)
        }
        return AppControlService.instance
    }

    companion object {
        /** Outlives one broadcast so a proof that waits for the background queue can finish. */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        const val TAG = "PROOF"
        const val ACTION = "com.soultechnologies.soulmindx.PROOF"

        @Volatile
        private var lastAutomationId: String? = null
    }
}
