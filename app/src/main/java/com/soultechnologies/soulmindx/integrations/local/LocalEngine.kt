package com.soultechnologies.soulmindx.integrations.local

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.File

/** What one on-device run measured, so the app can show numbers instead of claims. */
data class LocalRun(
    val promptTokens: Int,
    val generatedTokens: Int,
    val endedNaturally: Boolean,
    val seconds: Double,
    val firstTokenSeconds: Double,
) {
    val tokensPerSecond: Double get() = if (seconds > 0) generatedTokens / seconds else 0.0
}

/** Whether a model file fits the phone, judged from the phone's own RAM. */
data class ModelFit(val totalRamMb: Long, val fileMb: Long, val fits: Boolean, val note: String)

/**
 * On-device inference through llama.cpp.
 *
 * The model file is whatever GGUF the user points at: nothing here is tied to one model, so
 * swapping models is a setting. Every run reports its own measured speed.
 */
class LocalEngine(private val context: Context) {

    private val native by lazy { runCatching { LocalNative }.getOrNull() }

    /** True when this build carries the inference library for the device's CPU. */
    fun isAvailable(): Boolean = native != null

    /** The threads to use: the small cores are usually slower than the big ones. */
    fun defaultThreads(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        return (cores - 1).coerceIn(2, 6)
    }

    fun modelFit(fileSizeBytes: Long): ModelFit = with(context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager) {
        val info = ActivityManager.MemoryInfo()
        getMemoryInfo(info)
        val totalMb = info.totalMem / (1024 * 1024)
        val fileMb = fileSizeBytes / (1024 * 1024)
        // Weights plus roughly a quarter again for the KV cache and runtime buffers.
        val needed = (fileMb * 1.25).toLong() + 128
        val fits = needed < totalMb
        ModelFit(
            totalRamMb = totalMb,
            fileMb = fileMb,
            fits = fits,
            note = if (fits) {
                "Needs about ${needed}MB of ${totalMb}MB."
            } else {
                "Too big for this phone: about ${needed}MB needed of ${totalMb}MB. A smaller quantisation or a smaller model will run."
            },
        )
    }

    /**
     * Streams one answer. Each emission is a piece of text as the model produces it, so the
     * same chat screen and the same stop button work for the local engine.
     */
    fun stream(
        modelUri: String,
        messages: List<Pair<String, String>>,
        contextSize: Int = 2048,
        outputTokens: Int = 512,
        threads: Int = defaultThreads(),
    ): Flow<String> = callbackFlow {
        val lib = native ?: error("This build has no on-device inference library for this CPU.")
        val path = resolvePath(modelUri) ?: error("The model file could not be opened. Import it again from the GGUF screen.")
        val handle = lib.create()
        val started = System.currentTimeMillis()
        var firstTokenMs = 0L
        val worker = launch(Dispatchers.IO) {
            try {
                val counts = lib.generate(
                    handle,
                    path.absolutePath.toByteArray(Charsets.UTF_8),
                    messages.map { it.first }.toTypedArray(),
                    messages.map { it.second.toByteArray(Charsets.UTF_8) }.toTypedArray(),
                    contextSize,
                    (contextSize - outputTokens).coerceAtLeast(256),
                    outputTokens,
                    threads.coerceIn(1, 12),
                    object : LocalNative.Callback {
                        override fun onToken(bytes: ByteArray): Boolean {
                            if (firstTokenMs == 0L) firstTokenMs = System.currentTimeMillis() - started
                            val open = trySend(String(bytes, Charsets.UTF_8)).isSuccess
                            return open
                        }
                    },
                )
                val seconds = (System.currentTimeMillis() - started) / 1000.0
                val generated = counts?.getOrNull(1) ?: 0
                lastRun = LocalRun(
                    promptTokens = counts?.getOrNull(0) ?: 0,
                    generatedTokens = generated,
                    endedNaturally = (counts?.getOrNull(2) ?: 1) == 0,
                    seconds = seconds,
                    firstTokenSeconds = firstTokenMs / 1000.0,
                )
                AppLogger.info(
                    "LocalEngine",
                    "generated $generated tokens in ${"%.1f".format(seconds)}s " +
                        "(${"%.1f".format(generated / seconds.coerceAtLeast(0.001))} tok/s)"
                )
                close()
            } catch (err: Throwable) {
                AppLogger.warn("LocalEngine", "Local generation failed", err)
                close(err)
            } finally {
                runCatching { lib.destroy(handle) }
            }
        }
        awaitClose {
            runCatching { lib.cancel(handle) }
            worker.cancel()
        }
    }.flowOn(Dispatchers.IO)

    /** The measurement from the last completed run, for the screen to show. */
    @Volatile
    var lastRun: LocalRun? = null
        private set

    /** A file path for a model the user imported, or null when it cannot be opened. */
    private fun resolvePath(uriString: String): File? {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            return uri.path?.let { File(it) }?.takeIf { it.isFile }
        }
        // A content:// document is copied once into the app's own storage so llama.cpp can
        // mmap a real file.
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val name = uriString.hashCode().toString() + ".gguf"
        val target = File(dir, name)
        if (target.isFile && target.length() > 0) return target
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.takeIf { it.isFile && it.length() > 0 }
        }.onFailure { AppLogger.warn("LocalEngine", "Could not copy the model into app storage", it) }.getOrNull()
    }

    companion object {
        /** Threads the app would use on this device, for the GGUF screen. */
        fun suggestedThreads(): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)

        fun abiLabel(): String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
    }
}
