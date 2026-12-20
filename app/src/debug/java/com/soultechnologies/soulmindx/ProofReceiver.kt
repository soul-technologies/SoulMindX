package com.soultechnologies.soulmindx

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.soultechnologies.soulmindx.access.AppControlService
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.ChatEngine
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.automation.AutomationWorker
import com.soultechnologies.soulmindx.core.AutomationFrequency
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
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
        val result = runCatching { runBlocking { run(context.applicationContext, op, port) } }
            .getOrElse { "FAIL ${it::class.simpleName}: ${it.message}" }
        Log.i(TAG, "RESULT $op :: $result")
    }

    private suspend fun run(context: Context, op: String, port: Int): String {
        val container = AppContainer(context)
        return when (op) {
            "tool_loop" -> toolLoop(container, port)
            "file_tools" -> fileTools(container)
            "screen_read" -> screenRead()
            "screen_tap" -> screenTap()
            "stop" -> {
                val service = AppControlService.instance ?: return "FAIL app control not connected"
                service.stop()
                "PASS stopped=${service.isStopped()} message=${service.stoppedMessage()}"
            }
            "automation" -> automation(container, port)
            "screen_read_lock" -> {
                val service = AppControlService.instance ?: return "FAIL app control not connected"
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
            else -> "FAIL unknown op '$op'"
        }
    }

    private suspend fun toolLoop(container: AppContainer, port: Int): String {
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
                baseUrl = "http://127.0.0.1:$port/openai",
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

    private fun screenRead(): String {
        val service = AppControlService.instance ?: return "FAIL app control not connected"
        val rows = service.read()
        if (rows.isEmpty()) return "FAIL no rows"
        val labelled = rows.count { it.label.isNotBlank() }
        return "PASS package=${service.foregroundPackage()} rows=${rows.size} labelled=$labelled"
    }

    private fun screenTap(): String {
        val service = AppControlService.instance ?: return "FAIL app control not connected"
        val rows = service.read()
        val target = rows.firstOrNull { it.clickable && it.label.isNotBlank() }
            ?: return "FAIL no tappable labelled row"
        val error = service.tap(target)
        return if (error == null) "PASS tapped='${target.label}'" else "FAIL tap='$error'"
    }

    private suspend fun automation(container: AppContainer, port: Int): String {
        if (port == 0) return "FAIL no mock port"
        container.keyVault.setApiKey(ProviderKind.OPENAI_COMPAT, "proof-key")
        container.keyVault.setBaseUrlOverride(ProviderKind.OPENAI_COMPAT, "http://127.0.0.1:$port/openai")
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
        AutomationWorker.runOnce(container.context, automation)

        val deadline = System.currentTimeMillis() + 90_000
        var status = ""
        while (System.currentTimeMillis() < deadline) {
            status = container.repository.observeAutomations().first()
                .firstOrNull { it.id == id }?.lastStatus.orEmpty()
            if (status.startsWith("Ran:") || status.startsWith("Failed:") || status.startsWith("Skipped:")) break
            kotlinx.coroutines.delay(1000)
        }
        return if (status.startsWith("Ran:")) "PASS status='$status'" else "FAIL status='$status'"
    }

    companion object {
        const val TAG = "PROOF"
        const val ACTION = "com.soultechnologies.soulmindx.PROOF"
    }
}
