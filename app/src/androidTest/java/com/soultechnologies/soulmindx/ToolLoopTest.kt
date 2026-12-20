package com.soultechnologies.soulmindx

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.ChatEngine
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.core.ProviderKind
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Proves the tool loop on a real device: a local provider that speaks each of the three
 * wire formats asks for a tool, the app runs it for real (it writes a file into the
 * workspace), the result goes back to the model, and the model's next turn is the answer.
 *
 * Nothing here is mocked except the provider itself, which is the one thing that needs a
 * network and a key.
 */
@RunWith(AndroidJUnit4::class)
class ToolLoopTest {

    private lateinit var server: MockProviderServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        server = MockProviderServer().also { it.start() }
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun gemini_function_call_runs_the_tool_and_answers() = runLoop(ProviderKind.GEMINI)

    @Test
    fun openai_tool_call_runs_the_tool_and_answers() = runLoop(ProviderKind.OPENAI_COMPAT)

    @Test
    fun anthropic_tool_use_runs_the_tool_and_answers() = runLoop(ProviderKind.ANTHROPIC)

    private fun runLoop(kind: ProviderKind) {
        val container = AppContainer(context)
        val folder = "proof-project"
        container.workspaceManager.ensureProjectFolder(folder, seedStarterFiles = false)
        runCatching { container.workspaceManager.deleteEntry(folder, "proof.txt") }

        val registry = container.builtinTools.build(folder, PermissionMode.FULL_AUTO)
        assertTrue(
            "the model must be offered the workspace tools",
            registry.specs().any { it.name == "write_file" }
        )

        val events = runBlocking {
            ChatEngine(container.aiClient).run(
                AiRequestConfig(
                    kind = kind,
                    baseUrl = server.baseUrl(kind),
                    model = "proof-model",
                    apiKey = "proof-key",
                    systemPrompt = "proof",
                    messages = listOf(AiPromptMessage(MessageRole.USER, "write the proof file"))
                ),
                registry
            ).toList()
        }

        val toolStarted = events.filterIsInstance<ChatEvent.ToolStarted>()
        assertEquals("exactly one tool call expected for $kind", 1, toolStarted.size)
        assertEquals("write_file", toolStarted.first().call.name)

        val toolFinished = events.filterIsInstance<ChatEvent.ToolFinished>().first()
        assertTrue("tool must not fail: ${toolFinished.result.content}", !toolFinished.result.isError)

        val written = container.workspaceManager.readFile(folder, "proof.txt").getOrNull()
        assertEquals("hello from the loop", written)

        val finalTurn = events.filterIsInstance<ChatEvent.AssistantTurn>().last()
        assertEquals("done", finalTurn.text.trim())

        assertTrue("the loop must end cleanly", events.any { it is ChatEvent.Done })
        assertTrue("the provider must have received the tool declaration", server.sawToolDeclaration)
        assertTrue("the provider must have received the tool result back", server.sawToolResult)
    }
}

/**
 * A tiny HTTP/SSE server that behaves like each provider for exactly two turns: the first
 * asks for write_file, the second answers "done" once it sees the tool result.
 */
private class MockProviderServer {
    private lateinit var socket: ServerSocket
    private var thread: Thread? = null

    @Volatile var sawToolDeclaration: Boolean = false
    @Volatile var sawToolResult: Boolean = false

    val port: Int get() = socket.localPort

    fun baseUrl(kind: ProviderKind): String = when (kind) {
        ProviderKind.GEMINI -> "http://127.0.0.1:$port/gemini"
        ProviderKind.ANTHROPIC -> "http://127.0.0.1:$port/anthropic"
        else -> "http://127.0.0.1:$port/openai"
    }

    fun start() {
        socket = ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        thread = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { handle(client) }
            }
        }
    }

    fun stop() {
        runCatching { socket.close() }
        thread?.interrupt()
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val body = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(body, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val payload = String(body, 0, read)
            if (payload.contains("write_file")) sawToolDeclaration = true
            if (payload.contains("hello from the loop") && payload.contains("tool_result")
                || payload.contains("functionResponse")
                || payload.contains("\"role\":\"tool\"")
            ) {
                sawToolResult = true
            }

            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            val secondTurn = payload.contains("hello from the loop") &&
                (payload.contains("functionResponse") || payload.contains("\"role\":\"tool\"") || payload.contains("tool_result"))

            val sse = when {
                path.startsWith("/gemini") -> if (!secondTurn) GEMINI_CALL else GEMINI_ANSWER
                path.startsWith("/anthropic") -> if (!secondTurn) ANTHROPIC_CALL else ANTHROPIC_ANSWER
                else -> if (!secondTurn) OPENAI_CALL else OPENAI_ANSWER
            }
            write(sock.getOutputStream(), sse)
        }
    }

    private fun write(out: OutputStream, sse: String) {
        val bytes = sse.toByteArray()
        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/event-stream\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: close\r\n" +
            "Content-Length: ${bytes.size}\r\n\r\n"
        out.write(header.toByteArray())
        out.write(bytes)
        out.flush()
    }

    companion object {
        private const val GEMINI_CALL =
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"write_file\"," +
                "\"args\":{\"path\":\"proof.txt\",\"content\":\"hello from the loop\"}}}]}}]}\n\n"
        private const val GEMINI_ANSWER =
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"done\"}]}}]}\n\n"
        private const val OPENAI_CALL =
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\"," +
                "\"function\":{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"proof.txt\\\",\\\"content\\\":\\\"hello from the loop\\\"}\"}}]}}]}\n\n"
        private const val OPENAI_ANSWER =
            "data: {\"choices\":[{\"delta\":{\"content\":\"done\"}}]}\n\n"
        private const val ANTHROPIC_CALL =
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"write_file\"}}\n\n" +
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"proof.txt\\\",\\\"content\\\":\\\"hello from the loop\\\"}\"}}\n\n" +
                "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
        private const val ANTHROPIC_ANSWER =
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"done\"}}\n\n"
    }
}
