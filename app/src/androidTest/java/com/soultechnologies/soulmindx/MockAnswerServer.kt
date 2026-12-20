package com.soultechnologies.soulmindx

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * A provider that answers every request with one fixed word, so an automation can be
 * proved end to end without a key or a network.
 */
object MockAnswerServer {
    const val ANSWER = "proof-word"

    private val socket: ServerSocket by lazy {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).also { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching {
                        client.use { sock ->
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                            reader.readLine()
                            var length = 0
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Content-Length:", true)) {
                                    length = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                }
                            }
                            val body = CharArray(length)
                            var read = 0
                            while (read < length) {
                                val n = reader.read(body, read, length - read)
                                if (n < 0) break
                                read += n
                            }
                            val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"$ANSWER\"}}]}\n\n"
                            val bytes = sse.toByteArray()
                            val out = sock.getOutputStream()
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n" +
                                    "Content-Length: ${bytes.size}\r\n\r\n").toByteArray()
                            )
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    val port: Int get() = socket.localPort
}
