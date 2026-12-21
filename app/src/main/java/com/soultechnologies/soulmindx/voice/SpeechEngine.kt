package com.soultechnologies.soulmindx.voice

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.data.KeyVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The two voices he chose: the online Gemini voice, and the phone's own. */
enum class SpeechVoice(val key: String, val label: String, val arabic: String) {
    GEMINI("gemini", "Gemini · Aoede", "جيميني · أويدي"),
    PHONE("phone", "This phone's voice", "صوت الموبايل"),
    ;

    companion object {
        fun from(key: String?): SpeechVoice = entries.firstOrNull { it.key == key } ?: GEMINI
    }
}

/**
 * Speaking: two paths, one interface.
 *
 * [SpeechVoice.GEMINI] asks Gemini's TTS model for a WAV and plays it, so it needs the network
 * and the Gemini key he already configured. [SpeechVoice.PHONE] uses Android's own engine with
 * an Egyptian Arabic locale, so it works offline and costs nothing, and sounds like the phone.
 *
 * When the online path cannot run - no key, no network, an error from the service - the phone
 * voice speaks instead and [lastNote] says why, rather than the button doing nothing.
 */
class SpeechEngine(private val context: Context, private val keyVault: KeyVault) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val preferences = context.getSharedPreferences("speech", Context.MODE_PRIVATE)

    @Volatile
    var lastNote: String = ""
        private set

    @Volatile
    private var player: MediaPlayer? = null

    private var system: TextToSpeech? = null
    private var systemReady = false
    /** Requests made before the engine finished loading, in the order they were made. */
    private val pendingSystem = ArrayDeque<Pair<String, ((Boolean) -> Unit)?>>()

    /** Who to tell when the phone's own voice has actually finished speaking. */
    private var utteranceCallback: ((Boolean) -> Unit)? = null

    var voice: SpeechVoice
        get() = SpeechVoice.from(preferences.getString("voice", SpeechVoice.GEMINI.key))
        set(value) {
            // A note about the engine that was speaking a moment ago is not about the voice he
            // just picked, so choosing a voice clears it instead of leaving a red line behind.
            lastNote = ""
            preferences.edit().putString("voice", value.key).apply()
        }

    /** Speak [text] with [voice], reporting when it finishes. */
    fun speak(text: String, voice: SpeechVoice = this.voice, onDone: ((Boolean) -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone?.invoke(false)
            return
        }
        stop()
        when (voice) {
            SpeechVoice.GEMINI -> speakOnline(clean, onDone)
            SpeechVoice.PHONE -> speakWithPhone(clean, onDone)
        }
    }

    /** A short sample in the voice he picked, for the picker. */
    fun sample(voice: SpeechVoice) {
        speak(
            "أهلاً يا أحمد، ده صوتي الجديد. جرب كده وقولي رأيك.",
            voice,
        )
    }

    fun stop() {
        runCatching { player?.stop(); player?.release() }
        player = null
        runCatching { system?.stop() }
    }

    fun release() {
        stop()
        runCatching { system?.shutdown() }
        system = null
        systemReady = false
    }

    private fun speakOnline(text: String, onDone: ((Boolean) -> Unit)?) {
        val key = keyVault.getApiKey(ProviderKind.GEMINI)
        if (key.isBlank()) {
            lastNote = "No Gemini key, so the phone's voice spoke instead."
            speakWithPhone(text, onDone)
            return
        }
        Thread {
            val audio = runCatching { requestSpeech(text, key) }.getOrElse { error ->
                lastNote = "Gemini TTS failed (${error.message}). The phone's voice spoke instead."
                null
            }
            if (audio == null) {
                speakWithPhone(text, onDone)
                return@Thread
            }
            val file = File(context.cacheDir, "speech").apply { mkdirs() }
                .resolve("reply-" + System.currentTimeMillis() + ".wav")
            // Gemini TTS answers with raw PCM (audio/L16, 24 kHz, mono, 16-bit), not a RIFF
            // file. MediaPlayer refuses it, which is why the Gemini voice was silent.
            val playable = wavHeader(audio.size) + audio
            runCatching { file.writeBytes(playable) }.onFailure {
                lastNote = "Could not keep the spoken reply: ${it.message}"
                speakWithPhone(text, onDone)
                return@Thread
            }
            lastNote = ""
            play(file, text, onDone)
        }.start()
    }

    /** A 44-byte RIFF header for 24 kHz mono 16-bit PCM, so a player accepts the payload. */
    private fun wavHeader(dataSize: Int, sampleRate: Int = 24_000, channels: Int = 1, bits: Int = 16): ByteArray {
        val byteRate = sampleRate * channels * bits / 8
        fun le32(value: Int) = byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )
        fun le16(value: Int) = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
        return "RIFF".toByteArray(Charsets.US_ASCII) + le32(36 + dataSize) +
            "WAVEfmt ".toByteArray(Charsets.US_ASCII) + le32(16) + le16(1) + le16(channels) +
            le32(sampleRate) + le32(byteRate) + le16(channels * bits / 8) + le16(bits) +
            "data".toByteArray(Charsets.US_ASCII) + le32(dataSize)
    }

    private val playerLock = Any()

    private fun play(file: File, text: String, onDone: ((Boolean) -> Unit)?) {
        // stop() and play() used to race on the player and the reply went silent.
        synchronized(playerLock) {
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    onDone?.invoke(true)
                    file.delete()
                }
                setOnErrorListener { _, _, _ ->
                    file.delete()
                    lastNote = "The Gemini voice could not play here, so the phone's voice spoke instead."
                    speakWithPhone(text, onDone)
                    true
                }
                prepare()
                start()
            }
        }.onFailure {
            lastNote = "Could not play the spoken reply: ${it.message}"
            speakWithPhone(text, onDone)
        }
        }
    }

    private fun requestSpeech(text: String, key: String): ByteArray {
        val body = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    putJsonArray("parts") { add(buildJsonObject { put("text", text) }) }
                })
            }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") { put("voiceName", "Aoede") }
                    }
                }
            }
        }.toString()
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val root = json.parseToJsonElement(payload).jsonObject
            val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                ?: error("no audio in the answer")
            val data = parts.firstNotNullOfOrNull { part ->
                part.jsonObject["inlineData"]?.jsonObject?.get("data")?.jsonPrimitive?.content
            } ?: error("no audio in the answer")
            return Base64.getDecoder().decode(data)
        }
    }

    private fun speakWithPhone(text: String, onDone: ((Boolean) -> Unit)?) {
        val engine = system ?: TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                systemReady = true
                while (pendingSystem.isNotEmpty()) {
                    val (queued, callback) = pendingSystem.removeFirst()
                    utteranceCallback = callback
                    applyLanguageFor(queued)
                    system?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "soulmindx-voice")
                }
            } else {
                // No engine at all: say what to do about it, and tell the caller so the reply is
                // not left silent with no explanation.
                lastNote = "مفيش محرك صوت شغال على الموبايل. ثبّت محرك نص لكلام من إعدادات أندرويد " +
                    "(Settings ← Accessibility ← Text-to-speech) واختاره هناك."
                while (pendingSystem.isNotEmpty()) {
                    pendingSystem.removeFirst().second?.invoke(false)
                }
            }
        }.also { created ->
            system = created
            created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                // "Done" now means the phone has finished speaking, so a call does not open the
                // microphone over its own voice.
                override fun onDone(utteranceId: String?) {
                    val callback = utteranceCallback
                    utteranceCallback = null
                    callback?.invoke(true)
                }

                override fun onError(utteranceId: String?) {
                    val callback = utteranceCallback
                    utteranceCallback = null
                    callback?.invoke(false)
                }
            })
        }
        if (!systemReady) {
            pendingSystem.addLast(text to onDone)
            return
        }
        utteranceCallback = onDone
        applyLanguageFor(text)
        val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "soulmindx-voice")
        if (queued == TextToSpeech.ERROR) {
            // The engine he picked may have been replaced or switched off since it was created.
            // Rebuild it once rather than keeping a dead one.
            runCatching { engine.shutdown() }
            system = null
            systemReady = false
            lastNote = "محرك الصوت اتغيّر، فبجرّب من جديد."
            speakWithPhone(text, onDone)
        }
    }

    /**
     * The phone voice follows the language of the words it is about to say.
     *
     * It used to pin Egyptian Arabic, so an English reply was read by an Arabic voice - which is
     * why every English voice he tried sounded wrong. Arabic text still gets ar-EG, then plain
     * "ar" when the engine has no Egyptian data; anything else asks for English and falls back to
     * the engine's own default.
     */
    private fun applyLanguageFor(text: String) {
        val engine = system ?: return
        val arabic = text.any { it in '\u0600'..'\u06FF' }
        val wanted = if (arabic) listOf(Locale.forLanguageTag("ar-EG"), Locale("ar"))
        else listOf(Locale.US, Locale.ENGLISH)
        for (locale in wanted) {
            val result = engine.setLanguage(locale)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) return
        }
        // Only the phone engine can be missing a language. Gemini speaks the language or it does
        // not, and a fallback that ran while Gemini was selected must not blame the phone engine.
        if (voice == SpeechVoice.PHONE) {
            // Name the engine and the language, so one line says which of the two to change.
            val engineName = runCatching { engine.defaultEngine }.getOrNull()
                ?.substringAfterLast('.')?.takeIf { it.isNotBlank() } ?: "محرك الموبايل"
            val language = if (arabic) "العربي" else "الإنجليزي"
            lastNote = "$engineName مش بيعرف ينطق $language. اختار محرك تاني من إعدادات الصوت " +
                "في أندرويد، أو استخدم صوت Gemini من هنا."
        }
    }

    private companion object {
        const val MODEL = "gemini-3.8-flash-tts"
    }
}
