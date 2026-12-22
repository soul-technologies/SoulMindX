package com.soultechnologies.soulmindx.voice
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * A live voice session with Gemini.
 *
 * It is one WebSocket. He speaks, the phone sends 16 kHz PCM up as it is captured, the model
 * sends 24 kHz PCM back and the phone plays it as it arrives, so the answer starts before the
 * sentence is finished. Google ends such sessions after a while and says so first with a
 * goAway message; the session keeps the resumption handle it is given and opens a new socket
 * with it, so the conversation continues instead of dropping.
 *
 * Everything here is visible to the screen: [Listener] gets the connection state, both
 * transcripts and the audio, so nothing about the call is hidden from him.
 */
class LiveSession(
    private val apiKey: String,
    private val model: String = "gemini-live-1",
    private val voiceName: String = "Aoede",
    private val instructions: String = "",
    private val listener: Listener
) {

    enum class State { CONNECTING, READY, RECONNECTING, CLOSED, FAILED }

    interface Listener {
        fun onState(state: State, detail: String)
        fun onInputTranscript(text: String)
        fun onOutputTranscript(text: String)
        fun onAudio(pcm16: ByteArray)
        fun onTurnComplete()
        fun onInterrupted()
    }

    private val client = shared

    private val json = Json { ignoreUnknownKeys = true }

    private var socket: WebSocket? = null
    private var resumeHandle: String? = null
    private var closedByUser = false

    @Volatile
    private var ready = false

    fun connect() {
        closedByUser = false
        listener.onState(State.CONNECTING, t("Opening the connection to Google"))
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        socket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(setupMessage())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handle(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    ready = false
                    if (closedByUser) {
                        listener.onState(State.CLOSED, t("The call is closed"))
                    } else {
                        listener.onState(State.FAILED, t.message ?: t("The connection failed"))
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    ready = false
                    if (!closedByUser) listener.onState(State.CLOSED, tf("Google closed the connection (%s)", code.toString()))
                }
            }
        )
    }

    /** Send one chunk of 16 kHz mono PCM16, base64 encoded the way the API expects. */
    fun sendAudio(pcm16: ByteArray) {
        if (!ready) return
        val encoded = Base64.encodeToString(pcm16, Base64.NO_WRAP)
        val message = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", encoded)
                }
            }
        }.toString()
        socket?.send(message)
    }

    /** Ask something by typing instead of speaking, in the same live session. */
    fun sendText(text: String) {
        if (!ready) return
        val message = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") { add(buildJsonObject { put("text", text) }) }
                    })
                }
                put("turnComplete", true)
            }
        }.toString()
        socket?.send(message)
    }

    fun close() {
        closedByUser = true
        ready = false
        runCatching { socket?.close(1000, "bye") }
        socket = null
    }

    private fun setupMessage(): String = buildJsonObject {
        putJsonObject("setup") {
            put("model", "models/$model")
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") { put("voiceName", voiceName) }
                    }
                }
            }
            if (instructions.isNotBlank()) {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") { add(buildJsonObject { put("text", instructions) }) }
                }
            }
            // Both transcripts come back so the screen can show what was heard and what was said.
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
            resumeHandle?.let { handle ->
                putJsonObject("sessionResumption") { put("handle", handle) }
            }
        }
    }.toString()

    private fun handle(text: String) {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        if (root.containsKey("setupComplete")) {
            ready = true
            listener.onState(State.READY, t("Connected · the audio is going to Google"))
        }
        root["goAway"]?.let { away ->
            val left = away.jsonObject["timeLeft"]?.jsonPrimitive?.contentOrNull.orEmpty()
            ready = false
            listener.onState(
                State.RECONNECTING,
                t("Google is about to close the connection") + if (left.isBlank()) "" else tf(" in %s", left)
            )
            reconnect()
        }
        root["sessionResumptionUpdate"]?.let { update ->
            val body = update.jsonObject
            val handle = body["newHandle"]?.jsonPrimitive?.contentOrNull
            val resumable = body["resumable"]?.jsonPrimitive?.booleanOrNull ?: true
            if (resumable && !handle.isNullOrBlank()) resumeHandle = handle
        }
        root["serverContent"]?.let { content -> handleServerContent(content.jsonObject) }
    }

    private fun reconnect() {
        if (closedByUser) return
        runCatching { socket?.close(1000, "resume") }
        connect()
    }

    private fun handleServerContent(content: kotlinx.serialization.json.JsonObject) {
        content["interrupted"]?.jsonPrimitive?.booleanOrNull?.let { interrupted ->
            if (interrupted) listener.onInterrupted()
        }
        content["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            ?.let { listener.onInputTranscript(it) }
        content["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            ?.let { listener.onOutputTranscript(it) }
        content["modelTurn"]?.jsonObject?.get("parts")?.jsonArray?.forEach { part ->
            val inline = part.jsonObject["inlineData"]?.jsonObject ?: return@forEach
            val data = inline["data"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val pcm = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return@forEach
            if (pcm.isNotEmpty()) listener.onAudio(pcm)
        }
        content["turnComplete"]?.jsonPrimitive?.booleanOrNull?.let { done ->
            if (done) listener.onTurnComplete()
        }
    }

    companion object {
        /** One client for every session: building one per call leaked threads and sockets. */
        private val shared: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .pingInterval(20, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        /** What one minute of live audio costs, from Google's published prices. */
        const val AUDIO_IN_PER_MINUTE_USD = 0.005
        const val AUDIO_OUT_PER_MINUTE_USD = 0.018
    }
}
