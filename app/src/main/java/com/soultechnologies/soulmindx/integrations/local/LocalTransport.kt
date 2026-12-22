package com.soultechnologies.soulmindx.integrations.local

import android.content.Context
import android.net.Uri
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.AiStreamEvent
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.buffer

/** The threads to use: the small cores are usually slower than the big ones. */
// Four, not six: the Snapdragon 660 has four big and four little cores, and every token
// waits for the slowest thread, so threads on the little cores make the whole answer slower.
private fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 4)

    /** Whether the text has reached a tool call, or is a token away from one. */
    private fun looksLikeToolCall(text: CharSequence): Boolean {
        val marker = "<tool_call>"
        if (text.contains(marker)) return true
        val tail = text.toString().takeLast(marker.length - 1)
        return tail.startsWith("<") && marker.startsWith(tail)
    }

/** What one on-device run measured, so the app can show numbers instead of claims. */
data class LocalRun(
    val promptTokens: Int,
    val generatedTokens: Int,
    val endedNaturally: Boolean,
    val seconds: Double,
    val firstTokenSeconds: Double,
) {
    /**
     * Tokens per second after the first word: the model's speed. It used to divide the reply by
     * the whole turn, loading and prompt processing included, which read 0.2 tok/s on a phone
     * that was writing perfectly well and made the app look broken.
     */
    val tokensPerSecond: Double
        get() {
            val decode = (seconds - firstTokenSeconds).coerceAtLeast(0.001)
            return if (generatedTokens > 1) (generatedTokens - 1) / decode else 0.0
        }

    /** Everything before the first word: loading the model and reading the prompt. */
    val promptSeconds: Double get() = firstTokenSeconds
}

/** Whether a model file fits this phone's memory, and the sentence to show him. */
data class ModelFit(
    val totalRamMb: Long,
    val freeRamMb: Long,
    val fileMb: Long,
    val fits: Boolean,
    val note: String,
)

/**
 * The local model as a transport for SoulMindX's own chat engine.
 *
 * It emits the same [AiStreamEvent]s the cloud client emits, so the chat screen, the tool
 * loop, the approval gate and the engine badge are the same code for both engines. The model
 * is whatever GGUF the user picked; nothing here is tied to one file.
 */
class LocalTransport(private val context: Context) {

    private val native by lazy { runCatching { LocalNative }.getOrNull() }

    fun isAvailable(): Boolean = native != null

    /** The measurement of the last finished run, for the screen to show. */
    @Volatile
    var lastRun: LocalRun? = null
        private set

    private val _status = kotlinx.coroutines.flow.MutableStateFlow("")

    /** What the engine is doing before it has a word to show: loading, processing, generating. */
    val status: kotlinx.coroutines.flow.StateFlow<String> = _status

    fun stream(config: AiRequestConfig, threads: Int = defaultThreads()): Flow<AiStreamEvent> = callbackFlow {
        val lib = native ?: run {
            trySend(AiStreamEvent.Failed("This build has no on-device inference library for this CPU."))
            close()
            return@callbackFlow
        }
        val path = ModelFiles.resolve(context, config.model)
        if (path == null) {
            trySend(AiStreamEvent.Failed("The model file could not be opened. Import it again from the GGUF screen."))
            close()
            return@callbackFlow
        }
        val handle = lib.create()
        // cancel() dereferences the pointer and destroy() frees it, so the two must never race:
        // whichever gets there first wins, and the other is skipped.
        val handleLock = Any()
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = System.currentTimeMillis()
        val firstTokenAt = AtomicLong(0)
        val text = StringBuilder()
        val thinking = StringBuilder()
        val pending = StringBuilder()
        var lastFlush = System.currentTimeMillis()
        // Local turns run without thinking. On a phone sized model the thinking tokens are most
        // of the wait - 149 seconds before the first useful word on a 1.7B - so DIRECT renders
        // enable_thinking false, which opens and closes an empty think block, and /no_think is
        // the model-side switch for templates that ignore the flag.
        val system = if (config.systemPrompt.contains("/no_think")) {
            config.systemPrompt
        } else {
            config.systemPrompt + "\n/no_think"
        }
        val request = LocalChatCodec.request(
            system = system,
            messages = config.messages,
            tools = config.tools,
            thinking = false,
            thinkingMode = LocalThinkingMode.DIRECT,
        )
        val splitter = LocalReasoningStream()
        fun emit(event: LocalEvent) {
            when (event) {
                is LocalEvent.Text -> {
                    // The clock starts on the first word, not on the first callback: the engine
                    // reports "Loading model" and "Processing conversation" through the same
                    // channel, which is why this used to print 0.0s every time.
                    if (firstTokenAt.get() == 0L) firstTokenAt.set(System.currentTimeMillis())
                    text.append(event.delta)
                    // LFM3 writes its call as XML. Once that starts, the words are not an answer
                    // to show him, so they are held back and turned into a call below.
                    if (looksLikeToolCall(text)) return
                    pending.append(event.delta)
                    val now = System.currentTimeMillis()
                    if (pending.length >= 60 || now - lastFlush >= 220) {
                        lastFlush = now
                        trySend(AiStreamEvent.Delta(pending.toString()))
                        pending.clear()
                    }
                }
                is LocalEvent.Thinking -> {
                    thinking.append(event.delta)
                    trySend(AiStreamEvent.Thinking(event.delta))
                }
                is LocalEvent.Status -> {
                    _status.value = event.stage
                    AppLogger.info(
                        "LocalTransport",
                        "stage: ${event.stage} after ${String.format(java.util.Locale.US, "%.1f", (System.currentTimeMillis() - started) / 1000.0)}s"
                    )
                }
            }
        }
        val worker = launch(Dispatchers.IO) {
            try {
                val raw = lib.generateChat(
                    handle,
                    path.absolutePath.toByteArray(Charsets.UTF_8),
                    ByteArray(0),
                    request.toByteArray(Charsets.UTF_8),
                    emptyArray(),
                    2048,
                    1536,
                    // An essay at three tokens a second is minutes of silence; the reply stops at
                    // a readable length and he can ask for more.
                    320,
                    threads.coerceIn(1, 12),
                    threads.coerceIn(1, 12),
                    false,
                    config.model.toByteArray(Charsets.UTF_8),
                    object : LocalNative.ChatCallback {
                        override fun onEvent(bytes: ByteArray): Boolean {
                            splitter.events(bytes.toString(Charsets.UTF_8)).forEach(::emit)
                            return true
                        }

                        override fun onWarning(bytes: ByteArray): Boolean {
                            AppLogger.warn("LocalTransport", bytes.toString(Charsets.UTF_8))
                            return true
                        }
                    },
                )
                splitter.finish().forEach(::emit)
                if (pending.isNotEmpty()) {
                    trySend(AiStreamEvent.Delta(pending.toString()))
                    pending.clear()
                }
                val result = runCatching { Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject }
                    .getOrElse { JsonObject(emptyMap()) }
                val finish = LocalChatCodec.finish(result, config.tools)
                // The engine parses the model's own format. When it does not, the call may still
                // be in the text as LFM3 writes it, and a call is better than a wall of XML.
                val calls = if (finish.calls.isNotEmpty()) {
                    finish.calls
                } else {
                    when (val parsed = LocalToolXml.parse(text.toString(), config.tools)) {
                        is LocalToolXml.Parsed.Calls -> parsed.calls
                        is LocalToolXml.Parsed.Refused -> {
                            AppLogger.warn("LocalTools", "refused an XML tool call: ${parsed.reason}")
                            emptyList()
                        }
                        LocalToolXml.Parsed.None -> emptyList()
                    }
                }
                val answer = LocalToolXml.strip(text.toString())
                val seconds = (System.currentTimeMillis() - started) / 1000.0
                lastRun = LocalRun(
                    promptTokens = finish.inputTokens,
                    generatedTokens = finish.outputTokens,
                    endedNaturally = finish.stopReason == "stop",
                    seconds = seconds,
                    firstTokenSeconds = firstTokenAt.get().let { if (it == 0L) seconds else (it - started) / 1000.0 },
                )
                if (calls.isNotEmpty()) trySend(AiStreamEvent.ToolCallsRequested(calls))
                trySend(
                    AiStreamEvent.Completed(
                        fullText = answer,
                        fullThinking = thinking.toString(),
                        latencyMs = System.currentTimeMillis() - started,
                        toolCalls = calls,
                    )
                )
                AppLogger.info(
                    "LocalTransport",
                    "local turn: ${finish.outputTokens} tokens in " +
                        "${String.format(java.util.Locale.US, "%.1f", seconds)}s (" +
                        "${String.format(java.util.Locale.US, "%.1f", finish.outputTokens / seconds.coerceAtLeast(0.001))} tok/s overall), " +
                        "first token after ${String.format(java.util.Locale.US, "%.1f", lastRun?.firstTokenSeconds ?: 0.0)}s, " +
                        "decode ${String.format(java.util.Locale.US, "%.1f", finish.outputTokens / (seconds - (lastRun?.firstTokenSeconds ?: 0.0)).coerceAtLeast(0.001))} tok/s, " +
                        "prompt=${finish.inputTokens} tok, stop=${finish.stopReason}"
                )
                // What a tool-eligible turn actually produced: the tools it was given, whether
                // anything parsed as a call, and the words it answered with instead.
                if (config.tools.isNotEmpty()) {
                    AppLogger.info(
                        "LocalTools",
                        "offered ${config.tools.size} tools [${config.tools.joinToString { it.name }}]; " +
                            "parsed ${calls.size} call(s) [engine ${finish.calls.size}]; raw: " +
                            text.toString().replace("\n", " ").take(400)
                    )
                }
                _status.value = ""
                close()
            } catch (err: Throwable) {
                _status.value = ""
                AppLogger.warn("LocalTransport", "Local generation failed", err)
                trySend(AiStreamEvent.Failed(err.message ?: "Local inference failed."))
                close()
            } finally {
                synchronized(handleLock) {
                    if (finished.compareAndSet(false, true)) runCatching { lib.destroy(handle) }
                }
            }
        }
        awaitClose {
            synchronized(handleLock) {
                if (!finished.get()) runCatching { lib.cancel(handle) }
            }
            worker.cancel()
        }
    }.buffer(capacity = 512).flowOn(Dispatchers.IO)
}

/** Where a picked model file actually lives on disk, copied once out of a content URI. */
internal object ModelFiles {
    fun resolve(context: Context, uriString: String): File? {
        if (uriString.isBlank()) return null
        val direct = File(uriString)
        if (direct.isFile) return direct
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        if (uri.scheme == "file") return uri.path?.let { File(it) }?.takeIf { it.isFile }
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(dir, uriString.hashCode().toString() + ".gguf")
        if (target.isFile && target.length() > 0) return target
        // Copy to .part and check the byte count against the source: an interrupted copy used to
        // be accepted as the model forever, and the only way out was picking the file again.
        val partial = File(dir, target.name + ".part")
        return runCatching {
            val expected = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
            }.getOrNull() ?: -1L
            context.contentResolver.openInputStream(uri)?.use { input ->
                partial.outputStream().use { output -> input.copyTo(output) }
            }
            val written = partial.length()
            if (written <= 0 || (expected > 0 && written != expected)) {
                partial.delete()
                AppLogger.warn(
                    "ModelFiles",
                    "Model copy incomplete ($written of $expected bytes), discarded"
                )
                return null
            }
            if (!partial.renameTo(target)) {
                partial.delete()
                return null
            }
            target
        }.onFailure { AppLogger.warn("ModelFiles", "Could not copy the model into app storage", it) }.getOrNull()
    }

    /**
     * Whether this model fits this phone's RAM, with the number to show him. It lived in a second
     * copy of the engine that nothing streamed through; this is the only place it is used.
     */
    fun fit(context: Context, bytes: Long): ModelFit {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val totalMb = info.totalMem / (1024 * 1024)
        // Free RAM, not total: on a 4GB phone with 900MB free, a 1.1GB model plus its KV cache
        // does not fit, and the old check against total memory told him it did and then thrashed.
        val freeMb = info.availMem / (1024 * 1024)
        val fileMb = bytes / (1024 * 1024)
        // Weights plus roughly a quarter again for the KV cache and runtime buffers.
        val needed = (fileMb * 1.25).toLong() + 128
        val fits = needed < freeMb
        return ModelFit(
            totalRamMb = totalMb,
            freeRamMb = freeMb,
            fileMb = fileMb,
            fits = fits,
            note = if (fits) {
                "Needs about ${needed}MB, and ${freeMb}MB is free of ${totalMb}MB."
            } else {
                "Too big for this phone right now: about ${needed}MB needed and ${freeMb}MB free of ${totalMb}MB. Close other apps, or use a smaller quantisation or a smaller model."
            },
        )
    }

    /** A tiny JSON payload the native side reads for the cache key. */
    fun cacheKey(model: String): ByteArray = buildJsonObject { put("model", model) }.toString().toByteArray()
}
