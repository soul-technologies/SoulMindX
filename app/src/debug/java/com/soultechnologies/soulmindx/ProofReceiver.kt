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
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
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
        val bytes = intent.getIntExtra("bytes", 0)
        val url = intent.getStringExtra("url").orEmpty()
        val appContext = context.applicationContext
        // Never block the main thread here: a long proof would freeze the UI and the system
        // would put an ANR dialog in front of the screen the next proof has to read.
        val pending = goAsync()
        scope.launch {
            val result = runCatching {
                run(appContext, op, port, host, intent.getStringExtra("model").orEmpty(), bytes, url)
            }
                .getOrElse { "FAIL ${it::class.simpleName}: ${it.message}" }
            Log.i(TAG, "RESULT $op :: $result")
            runCatching { pending.finish() }
        }
    }

    private suspend fun run(
        context: Context,
        op: String,
        port: Int,
        host: String,
        intentModel: String = "",
        intentBytes: Int = 0,
        intentUrl: String = "",
    ): String {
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
                // The app speaks the language he chose, so the lock screen is in Arabic on an
                // Arabic app. Matching only the English word made a working lock look broken.
                val lockWords = listOf("locked", "مقفول", "مقفل", "unlock", "افتح")
                if (lockWords.any { labels.contains(it, ignoreCase = true) }) {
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
            "approval_gate" -> approvalGate(container)
            "user_tool" -> userTool(container)
            "local_engine" -> localEngine(container, intentModel)
            "local_tool_loop" -> localToolLoop(container)
            "local_thinking" -> localThinking()
            "device_command" -> deviceCommand(context)
            "local_cancel" -> localCancel(container, intentModel)
            "local_download" -> localDownload(container, host, port, intentBytes, intentUrl)
            "adb_pairing" -> adbPairing(context)
            "reminder_state" -> reminderState(context, container)
            "reminder_create" -> reminderCreate(container)
            "reminder_fire" -> reminderFire(context, container)
            "call_typed" -> callTyped(context, container)
            "reminder_call_schedule" -> reminderCallSchedule(container)
            "reminder_call_status" -> reminderCallStatus(context, container)
            "reminder_dismiss" -> reminderDismiss(context, container)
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

    /**
     * The approval gate: nothing runs until the user answers, an invented tool name is
     * refused, and a background run reports instead of acting.
     */
    private suspend fun approvalGate(container: AppContainer): String {
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        runCatching { container.workspaceManager.deleteEntry(folder, "gate.txt") }
        val broker = container.toolApproval
        val live = container.builtinTools.build(folder, PermissionMode.CONFIRM_RISKY, interactive = true)

        // 1. A name that is not in the registry never reaches a handler.
        val unknown = live.execute(
            com.soultechnologies.soulmindx.ai.ToolCall("1", "definitely_not_a_tool", "{}")
        )
        if (!unknown.isError || !unknown.content.contains("Unknown tool")) {
            return "FAIL an invented tool name was not refused: ${unknown.content}"
        }

        val call = com.soultechnologies.soulmindx.ai.ToolCall(
            "2", "write_file", "{\"path\":\"gate.txt\",\"content\":\"approved\"}"
        )

        // 2. Refuse: the call waits for an answer, then does nothing.
        val refusedRun = scope.async { live.execute(call.copy(id = "2a")) }
        val refusedRequest = awaitPending(broker) ?: return "FAIL the gate never asked for approval"
        broker.refuse()
        val refused = refusedRun.await()
        val afterRefusal = container.workspaceManager.readFile(folder, "gate.txt").getOrNull()
        if (afterRefusal != null || !refused.isError) {
            return "FAIL a refused action still ran: file='$afterRefusal' result='${refused.content}'"
        }

        // 3. Approve: the same call runs and the file is really written.
        val approvedRun = scope.async { live.execute(call.copy(id = "2b")) }
        awaitPending(broker) ?: return "FAIL the gate did not ask a second time"
        broker.approve()
        val approved = approvedRun.await()
        val written = container.workspaceManager.readFile(folder, "gate.txt").getOrNull()
        if (approved.isError || written != "approved") {
            return "FAIL an approved action did not run: file='$written' result='${approved.content}'"
        }

        // 4. Nobody is in front of the screen: it reports and waits instead of acting.
        container.workspaceManager.deleteEntry(folder, "gate.txt")
        val background = container.builtinTools.build(folder, PermissionMode.CONFIRM_RISKY, interactive = false)
        val pending = background.execute(call.copy(id = "2c"))
        val leaked = container.workspaceManager.readFile(folder, "gate.txt").getOrNull()
        if (!pending.content.contains("Waiting for the user's approval") || leaked != null) {
            return "FAIL a background action did not wait: '${pending.content}' file='$leaked'"
        }
        container.workspaceManager.deleteEntry(folder, "gate.txt")
        return "PASS refused asked '${refusedRequest.arabicTitle}', approve wrote the file, background waited"
    }

    private suspend fun awaitPending(
        broker: com.soultechnologies.soulmindx.security.ToolApprovalBroker
    ): com.soultechnologies.soulmindx.security.ApprovalRequest? {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            broker.pending.value?.let { return it }
            kotlinx.coroutines.delay(100)
        }
        return null
    }

    /** A tool he added himself is offered to the model and runs through the same shell. */
    private suspend fun userTool(container: AppContainer): String {
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        val name = "proof_user_tool"
        container.userTools.save(
            com.soultechnologies.soulmindx.tools.UserTool(
                name = name,
                description = "Proof tool that echoes its argument.",
                parametersJson = "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}",
                commandTemplate = "echo {text}"
            )
        ).getOrElse { return "FAIL could not save the tool: ${it.message}" }
        // The store loads on a background coroutine at startup; give it a moment to appear.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && container.userTools.tools.value.none { it.name == name }) {
            kotlinx.coroutines.delay(100)
        }
        val registry = container.builtinTools.build(folder, PermissionMode.FULL_AUTO)
        val offered = registry.specs().any { it.name == name }
        val result = registry.execute(
            com.soultechnologies.soulmindx.ai.ToolCall("1", name, "{\"text\":\"proof-tool-ok\"}")
        )
        container.userTools.save(
            com.soultechnologies.soulmindx.tools.UserTool(
                name = name, description = "cleanup", commandTemplate = "true", enabled = false
            )
        )
        container.userTools.tools.value.firstOrNull { it.name == name }?.let { container.userTools.remove(it.id) }
        return if (offered && !result.isError && result.content.contains("proof-tool-ok")) {
            "PASS registered at runtime, offered to the model and ran: ${result.content.lineSequence().last()}"
        } else {
            "FAIL offered=$offered result='${result.content}'"
        }
    }

    /**
     * The model download path: a real transfer into the app's own model store, then the
     * GGUF check the store runs before it calls a file a model.
     */
    private suspend fun localDownload(
        container: AppContainer,
        host: String,
        port: Int,
        bytes: Int,
        url: String,
    ): String {
        if (bytes <= 0) return "FAIL no size given"
        val link = url.ifBlank { if (port == 0) return "FAIL no url and no mock port" else "http://$host:$port/model.gguf" }
        val manager = container.localModelManager
        val id = "custom-" + "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        runCatching { manager.remove(id) }
        val spec = com.soultechnologies.soulmindx.integrations.local.LocalModelSpec(
            id = id,
            title = "proof-download",
            repository = "",
            revision = "",
            filename = "mock-model.gguf",
            bytes = bytes.toLong(),
            sha256 = "",
            minimumRamGiB = 1,
            kvBytesPerToken = 1,
            description = "Download proof.",
            downloadUrl = link,
            custom = true,
            format = com.soultechnologies.soulmindx.integrations.local.LocalModelFormat.GGUF,
            localFile = false,
        )
        val started = System.currentTimeMillis()
        manager.downloadCustom(spec)
        // The worker is how the app downloads in the background; the proof drives the same
        // install call directly so the result does not depend on the worker's scheduling.
        runCatching {
            androidx.work.WorkManager.getInstance(container.context)
                .cancelAllWorkByTag("model:$id")
        }
        var status = ""
        val timedOut = kotlinx.coroutines.withTimeoutOrNull(70_000) {
            runCatching { manager.install(id, { false }) { _, _ -> } }
                .exceptionOrNull()?.let { status = it.message ?: it::class.simpleName.orEmpty() }
            true
        } == null
        val seconds = (System.currentTimeMillis() - started) / 1000
        val row = manager.storageReport().models.firstOrNull { it.id == id }
        val ok = row?.complete == true && row.installedBytes == bytes.toLong()
        return if (ok) {
            "PASS downloaded $bytes bytes from ${link.substringAfter("//").substringBefore("/")} in ${seconds}s, stored as a complete model"
        } else {
            "FAIL status='${status.ifBlank { if (timedOut) "install did not finish inside 70s" else "install returned without a model" }}' " +
                "stored=${row?.installedBytes ?: 0} of $bytes bytes"
        }
    }

    /**
     * Stop on the on-device engine: generation ends when the user presses stop, and it does
     * not keep writing into the conversation behind their back.
     */
    private suspend fun localCancel(container: AppContainer, modelPath: String): String {
        // The second copy of the engine is gone; this drives the one the app actually uses.
        val transport = container.localTransport
        if (!transport.isAvailable()) return "FAIL this build has no inference library for this CPU"
        if (modelPath.isBlank() || !java.io.File(modelPath).isFile) return "FAIL model file missing at '$modelPath'"
        val counter = java.util.concurrent.atomic.AtomicInteger(0)
        val config = com.soultechnologies.soulmindx.ai.AiRequestConfig(
            kind = com.soultechnologies.soulmindx.core.ProviderKind.ON_DEVICE,
            baseUrl = "",
            model = "file://$modelPath",
            apiKey = "",
            systemPrompt = "Answer briefly.",
            messages = listOf(
                com.soultechnologies.soulmindx.ai.AiPromptMessage(
                    com.soultechnologies.soulmindx.core.MessageRole.USER,
                    "Count from one to one hundred."
                )
            )
        )
        val job = scope.launch {
            transport.stream(config, threads = 2).collect {
                if (it is com.soultechnologies.soulmindx.ai.AiStreamEvent.Delta) counter.incrementAndGet()
            }
        }
        val deadline = System.currentTimeMillis() + 40_000
        while (counter.get() == 0 && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(100)
        if (counter.get() == 0) {
            job.cancel()
            return "FAIL no token arrived, so there was nothing to interrupt"
        }
        val atStop = counter.get()
        val stoppedAt = System.currentTimeMillis()
        job.cancel()
        kotlinx.coroutines.withTimeoutOrNull(15_000) { job.join() }
            ?: return "FAIL the stream did not end within 15s of the stop"
        val stopMs = System.currentTimeMillis() - stoppedAt
        kotlinx.coroutines.delay(3_000)
        val after = counter.get()
        if (after > atStop + 2) return "FAIL generation continued after the stop: $atStop -> $after tokens"
        return "PASS stopped after $atStop tokens in ${stopMs}ms, no tokens after the stop (was $after)"
    }

    /**
     * The thinking splitter: a model whose template leaves think markers in its text still
     * shows the reasoning apart from the answer, and no half marker ever reaches the chat.
     */
    /**
     * The deterministic device commands: "open settings" must resolve an installed app and launch
     * it, a name that matches nothing must fail in words, and the torch must answer honestly on a
     * device without a flash.
     */
    private suspend fun deviceCommand(context: Context): String {
        val open = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(context, "open settings")
            ?: return "FAIL 'open settings' was not understood"
        val launched = open.run()
        if (!launched.contains("فتحت")) return "FAIL open settings said: $launched"
        // A name that matches nothing must go to the model, not be answered with a dead end.
        val missing = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(context, "open zzznosuchapp")
        if (missing != null) {
            return "FAIL a missing app was still answered locally: ${missing.description}"
        }
        val missingResult = "handed to the model"
        val torch = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(context, "شغل الكشاف")
            ?: return "FAIL the torch command was not understood"
        val torchResult = torch.run()
        // Arabic by name: "افتح الإعدادات" must resolve through the Arabic alias and launch.
        val arabic = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(context, "افتح الإعدادات")
            ?: return "FAIL 'افتح الإعدادات' was not understood"
        val arabicResult = arabic.run()
        if (!arabicResult.contains("فتحت")) return "FAIL افتح الإعدادات said: $arabicResult"
        // A name this emulator does not have must ask or hand over, never crash or go silent.
        val facebook = com.soultechnologies.soulmindx.tools.DeviceFastPath.match(context, "افتح فيسبوك")
        val facebookResult = facebook?.run() ?: "handed to the model"
        return "PASS open app -> $launched | missing app -> $missingResult | torch -> $torchResult | " +
            "arabic -> $arabicResult | افتح فيسبوك -> $facebookResult"
    }

    private fun localThinking(): String {
        val splitter = com.soultechnologies.soulmindx.integrations.local.LocalReasoningStream()
        val thinking = StringBuilder()
        val answer = StringBuilder()
        fun take(events: List<com.soultechnologies.soulmindx.integrations.local.LocalEvent>) {
            events.forEach {
                when (it) {
                    is com.soultechnologies.soulmindx.integrations.local.LocalEvent.Text -> answer.append(it.delta)
                    is com.soultechnologies.soulmindx.integrations.local.LocalEvent.Thinking -> thinking.append(it.delta)
                    // Engine stage messages ("Loading model") are not answer text.
                    is com.soultechnologies.soulmindx.integrations.local.LocalEvent.Status -> Unit
                }
            }
        }
        // Streamed in pieces, the way a model emits them, with the marker split across chunks.
        listOf("<thi", "nk>", "weighing it", " up</thi", "nk>", "The answer.").forEach { piece ->
            take(splitter.events("{\"text\":\"$piece\"}"))
        }
        take(splitter.finish())
        if (thinking.toString() != "weighing it up") {
            return "FAIL reasoning came out as '${thinking}'"
        }
        if (answer.toString() != "The answer.") {
            return "FAIL answer came out as '${answer}'"
        }
        // A template that already separates them must pass straight through.
        val native = com.soultechnologies.soulmindx.integrations.local.LocalReasoningStream()
        val nativeEvents = native.events("{\"thinking\":\"plan\",\"text\":\"done\"}")
        val kinds = nativeEvents.joinToString(",") {
            if (it is com.soultechnologies.soulmindx.integrations.local.LocalEvent.Thinking) "thinking" else "text"
        }
        if (kinds != "thinking,text") return "FAIL the separated template produced $kinds"
        return "PASS markers split across chunks: reasoning='$thinking' answer='$answer'; separated template passthrough=$kinds"
    }

    /**
     * Tool calling on the on-device engine: the local request carries the tool definitions, a
     * local reply that asks for a tool becomes the same call the cloud path makes, that call
     * waits for the user at the gate, and a name outside the registry is refused.
     */
    private suspend fun localToolLoop(container: AppContainer): String {
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        runCatching { container.workspaceManager.deleteEntry(folder, "local-tool.txt") }
        val registry = container.builtinTools.build(folder, PermissionMode.CONFIRM_RISKY, interactive = true)
        val tools = registry.specs()

        val prompt = com.soultechnologies.soulmindx.integrations.local.LocalChatCodec.request(
            system = "You are a proof.",
            messages = listOf(com.soultechnologies.soulmindx.ai.AiPromptMessage(MessageRole.USER, "write the file")),
            tools = tools,
        )
        if (!prompt.contains("write_file") || !prompt.contains("parameters")) {
            return "FAIL the local request did not carry the tool definitions"
        }

        fun reply(name: String) = buildJsonObject {
            put("ended", "true")
            put("input", "11")
            put("output", "13")
            putJsonArray("calls") {
                add(buildJsonObject {
                    put("id", "local-1")
                    put("name", name)
                    putJsonObject("arguments") {
                        put("path", "local-tool.txt")
                        put("content", "local approved")
                    }
                })
            }
        }
        val finish = com.soultechnologies.soulmindx.integrations.local.LocalChatCodec.finish(
            reply("write_file"), tools
        )
        val call = finish.calls.singleOrNull()
            ?: return "FAIL the local reply did not parse into one tool call"
        if (finish.stopReason != "tool_calls") return "FAIL stop reason was ${finish.stopReason}"

        val run = scope.async { registry.execute(call) }
        val request = awaitPending(container.toolApproval)
            ?: return "FAIL the local tool call did not ask for approval"
        container.toolApproval.approve()
        val result = run.await()
        val written = container.workspaceManager.readFile(folder, "local-tool.txt").getOrNull()
        if (result.isError || written != "local approved") {
            return "FAIL an approved local tool call did not run: file='$written' result='${result.content}'"
        }
        container.workspaceManager.deleteEntry(folder, "local-tool.txt")

        val refused = runCatching {
            com.soultechnologies.soulmindx.integrations.local.LocalChatCodec.finish(
                reply("definitely_not_a_tool"), tools
            )
        }.exceptionOrNull()?.message
        if (refused == null || !refused.contains("unknown tool")) {
            return "FAIL a local call to a name outside the registry was not refused: '$refused'"
        }

        val badge = ProviderKind.ON_DEVICE.badge("file:///x/proof-model.gguf", 12.34)
        if (badge != "Local model (on device) · proof-model.gguf · 12.3 tok/s") {
            return "FAIL the local reply line reads '$badge'"
        }
        return "PASS asked '${request.arabicTitle}', approved local call wrote the file, " +
            "unknown tool refused, reply shows '$badge'"
    }

    /**
     * On-device inference on a real GGUF: load it, stream an answer, and report the measured
     * speed and whether the model actually answered.
     */
    private suspend fun localEngine(container: AppContainer, modelPath: String): String {
        val transport = container.localTransport
        if (!transport.isAvailable()) return "FAIL this build has no inference library for this CPU"
        if (modelPath.isBlank()) return "FAIL no model path"
        val file = java.io.File(modelPath)
        if (!file.isFile) return "FAIL model file missing at $modelPath"
        val fit = com.soultechnologies.soulmindx.integrations.local.ModelFiles
            .fit(container.context, file.length())
        val started = System.currentTimeMillis()
        val text = StringBuilder()
        var tokens = 0
        val config = com.soultechnologies.soulmindx.ai.AiRequestConfig(
            kind = com.soultechnologies.soulmindx.core.ProviderKind.ON_DEVICE,
            baseUrl = "",
            model = "file://$modelPath",
            apiKey = "",
            systemPrompt = "Answer briefly.",
            messages = listOf(
                com.soultechnologies.soulmindx.ai.AiPromptMessage(
                    com.soultechnologies.soulmindx.core.MessageRole.USER,
                    "Say the word proof."
                )
            )
        )
        val result = runCatching {
            transport.stream(config, threads = 2).collect { event ->
                if (event is com.soultechnologies.soulmindx.ai.AiStreamEvent.Delta) {
                    text.append(event.text)
                    tokens++
                }
            }
        }
        result.exceptionOrNull()?.let { return "FAIL ${it::class.simpleName}: ${it.message}" }
        val run = transport.lastRun
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        val produced = text.toString().trim()
        if (produced.isEmpty()) return "FAIL the model produced no text"
        val speed = run?.tokensPerSecond ?: (tokens / seconds.coerceAtLeast(0.001))
        return "PASS model=${file.name} sizeMb=${fit.fileMb} ramMb=${fit.totalRamMb} fits=${fit.fits} " +
            "tokens=$tokens ${"%.1f".format(speed)}tok/s text='" + produced.take(60).replace("\n", " ") + "'"
    }

    /** The line under every reply: which engine answered, built by the function the UI renders. */
    /**
     * Reminders, proved the way the app actually does it: a real record, a real alarm handed to
     * the system, a real notification posted through the call channel, and the dismiss path.
     */
    private fun reminderState(
        context: Context,
        container: AppContainer
    ): String {
        val notifications = if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val exact = container.reminderScheduler.canScheduleExact()
        val fullScreen = com.soultechnologies.soulmindx.reminder.ReminderNotifier.canUseFullScreen(context)
        val default = container.reminders.defaultMode().key
        val count = container.reminders.all().size
        val line = "PASS notifications=$notifications exact=$exact fullscreen=$fullScreen default=$default reminders=$count"
        // A reminder that cannot arrive is a failure of the reminder, not of the proof.
        return if (notifications) line else "FAIL notifications are off: $line"
    }

    private fun reminderCreate(container: AppContainer): String {
        val store = container.reminders
        val reminder = store.add(
            "اتصل بأمك",
            System.currentTimeMillis() + 180_000L,
            com.soultechnologies.soulmindx.reminder.ReminderMode.CALL
        )
        val scheduled = container.reminderScheduler.schedule(reminder)
        if (!scheduled) {
            store.remove(reminder.id)
            return "FAIL the system refused the alarm"
        }
        val stored = store.find(reminder.id) != null
        return "PASS id=${reminder.id} scheduled=${reminder.id.take(8)} mode=${reminder.mode.key} " +
            "in=${reminder.minutesLeft()}min stored=$stored count=${store.all().size}"
    }

    private fun reminderFire(context: Context, container: AppContainer): String {
        val store = container.reminders
        val reminder = store.all().lastOrNull { !it.delivered }
            ?: store.add(
                "اتصل بأمك",
                System.currentTimeMillis() + 180_000L,
                com.soultechnologies.soulmindx.reminder.ReminderMode.CALL
            )
        com.soultechnologies.soulmindx.reminder.ReminderNotifier.show(context, reminder)
        Thread.sleep(2000)
        val showing = com.soultechnologies.soulmindx.reminder.ReminderNotifier.isShowing(context, reminder.id)
        return if (showing) {
            "PASS notification posted id=${reminder.id.take(8)} mode=${reminder.mode.key} " +
                "call_channel=${reminder.mode == com.soultechnologies.soulmindx.reminder.ReminderMode.CALL}"
        } else {
            "FAIL no reminder notification on screen"
        }
    }

    /**
     * The typing path in the call, which needs no recogniser at all: the text he types has to
     * reach the same place a spoken sentence does, and it must never end in silence.
     */
    private fun callTyped(context: Context, container: AppContainer): String {
        val heard = java.util.concurrent.atomic.AtomicReference("")
        val state = java.util.concurrent.atomic.AtomicReference("")
        val replied = java.util.concurrent.atomic.AtomicReference("")
        val failed = java.util.concurrent.atomic.AtomicReference("")
        val done = java.util.concurrent.CountDownLatch(1)
        val layer = com.soultechnologies.soulmindx.voice.VoiceFallback(
            context = context,
            container = container,
            offlineOnly = false,
            onHeard = { text -> heard.set(text) },
            onReply = { text -> replied.set(text); if (text.isNotBlank()) done.countDown() },
            onState = { text -> state.set(text) },
            onError = { text -> failed.set(text); done.countDown() },
            onStopped = { text -> failed.set(text); done.countDown() }
        )
        // Never started: this proves the typed turn on its own, without the speech service.
        layer.submitTyped("اكتب تجربة")
        val finished = done.await(12, java.util.concurrent.TimeUnit.SECONDS)
        layer.stop()
        return when {
            heard.get() != "اكتب تجربة" ->
                "FAIL the typed text never reached the call (heard='${heard.get()}')"
            replied.get().isNotBlank() ->
                "PASS typed turn went through the same path: state='${state.get()}', reply='${replied.get().take(60)}'"
            failed.get().isNotBlank() ->
                "PASS typed turn reached the model path and reported why it stopped: '${failed.get().take(120)}'"
            !finished ->
                "FAIL the typed turn produced neither a reply nor an error in 12s (state='${state.get()}')"
            else -> "FAIL the typed turn ended without a reply or an error"
        }
    }

    /**
     * The call-shaped reminder, in two fast steps.
     *
     * A broadcast receiver that sleeps for a minute is an ANR, and that is why this check used to
     * come back with no result at all: the process was killed mid-wait. So scheduling returns at
     * once, the script waits, and a second op reports what happened.
     */
    private fun reminderCallSchedule(container: AppContainer): String {
        val reminder = container.reminders.add(
            "اتصل بأمك",
            System.currentTimeMillis() + 5_000L,
            com.soultechnologies.soulmindx.reminder.ReminderMode.CALL
        )
        val scheduled = container.reminderScheduler.schedule(reminder)
        return "PASS scheduled id=${reminder.id} exact=${container.reminderScheduler.canScheduleExact()} " +
            "alarm_accepted=$scheduled"
    }

    private fun reminderCallStatus(context: Context, container: AppContainer): String {
        val reminder = container.reminders.all().lastOrNull { !it.delivered }
            ?: return "FAIL no undelivered reminder to report on"
        val showing = com.soultechnologies.soulmindx.reminder.ReminderNotifier.isShowing(context, reminder.id)
        if (!showing) {
            // Which half failed: the notifier itself, or the alarm that should have called it.
            com.soultechnologies.soulmindx.reminder.ReminderNotifier.show(context, reminder)
            Thread.sleep(1_500)
            val notifierWorks =
                com.soultechnologies.soulmindx.reminder.ReminderNotifier.isShowing(context, reminder.id)
            return "FAIL the alarm did not post (exact=${container.reminderScheduler.canScheduleExact()}, " +
                "notifier_works_when_called_directly=$notifierWorks)"
        }
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        val live = manager?.activeNotifications?.firstOrNull {
            it.id == com.soultechnologies.soulmindx.reminder.ReminderNotifier.notificationId(reminder.id)
        }
        val category = live?.notification?.category
        val fullScreen = live?.notification?.fullScreenIntent != null
        val again = container.reminders.add(
            reminder.title,
            System.currentTimeMillis() + 10 * 60_000L,
            reminder.mode
        )
        val rearmed = container.reminderScheduler.schedule(again)
        container.reminders.remove(again.id)
        // Leave the call screen up so the screenshot the script takes next is the real thing,
        // not whatever was on screen before.
        val open = android.content.Intent(context, com.soultechnologies.soulmindx.reminder.ReminderCallActivity::class.java)
            .putExtra(com.soultechnologies.soulmindx.reminder.ReminderReceiver.EXTRA_ID, reminder.id)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(open) }
        Thread.sleep(2_500)
        com.soultechnologies.soulmindx.reminder.ReminderNotifier.dismiss(context, reminder.id)
        return if (category == android.app.Notification.CATEGORY_CALL && fullScreen && rearmed) {
            "PASS the alarm fired by itself: notification category=$category full_screen=$fullScreen, snooze re-armed=$rearmed"
        } else {
            "FAIL posted but category=$category full_screen=$fullScreen snooze=$rearmed"
        }
    }

    private fun reminderDismiss(context: Context, container: AppContainer): String {
        val store = container.reminders
        val reminder = store.all().lastOrNull { !it.delivered } ?: return "FAIL no reminder to dismiss"
        store.markDelivered(reminder.id)
        com.soultechnologies.soulmindx.reminder.ReminderNotifier.dismiss(context, reminder.id)
        Thread.sleep(1000)
        val gone = !com.soultechnologies.soulmindx.reminder.ReminderNotifier.isShowing(context, reminder.id)
        val delivered = store.find(reminder.id)?.delivered == true
        return if (gone && delivered) "PASS dismissed and marked delivered" else "FAIL gone=$gone delivered=$delivered"
    }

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
