package com.soultechnologies.soulmindx.integrations.device

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Bound Shizuku UserService implementation executed with ADB/Root privilege
 * via Shizuku's IPC binder. Zero reflection against hidden APIs.
 */
class ShizukuShellService : IShizukuShellService.Stub() {
    override fun executeCommand(command: String?, timeoutSeconds: Int): String {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) return "EXIT:1\nEmpty command"
        val timeout = timeoutSeconds.coerceIn(3, 120).toLong()
        return try {
            val process = ProcessBuilder("sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = ByteArrayOutputStream()
            val readerThread = Thread {
                runCatching {
                    val buf = ByteArray(4096)
                    val stream = process.inputStream
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        if (out.size() < 196_608) {
                            out.write(buf, 0, n)
                        }
                    }
                }
            }
            readerThread.start()
            val finished = process.waitFor(timeout, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(500)
                return "EXIT:124\nCommand timed out after ${timeout}s\n${out.toString(StandardCharsets.UTF_8.name())}"
            }
            readerThread.join(1000)
            "EXIT:${process.exitValue()}\n${out.toString(StandardCharsets.UTF_8.name())}"
        } catch (err: Exception) {
            "EXIT:1\n${err.message ?: "Execution failed"}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
