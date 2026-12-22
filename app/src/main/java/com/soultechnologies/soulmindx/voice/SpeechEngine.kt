package com.soultechnologies.soulmindx.voice
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.ar
import com.soultechnologies.soulmindx.ui.i18n.t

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
enum class SpeechVoice(val key: String, val label: String) {
    GEMINI("gemini", "Gemini · Aoede"),
    PHONE("phone", "This phone's voice"),
    ;

    companion object {
        fun from(key: String?): SpeechVoice = entries.firstOrNull { it.key == key } ?: GEMINI

        /** Which source speaks a language, from his two choices. */
        fun sourceFor(arabic: Boolean, forArabic: SpeechVoice, forEnglish: SpeechVoice): SpeechVoice =
            if (arabic) forArabic else forEnglish

        /** Arabic letters in the text: the language decides which choice applies. */
        fun isArabicText(text: String): Boolean = text.any { it in '\u0600'..'\u06FF' }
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
    /** Engines he chose by language, created on first use and kept per package. */
    private val chosenEngines = mutableMapOf<String, TextToSpeech>()
    private val chosenReady = mutableSetOf<String>()
    private val pendingChosen = mutableMapOf<String, ArrayDeque<Pair<String, ((Boolean) -> Unit)?>>>()
    private var systemReady = false
    /** Requests made before the engine finished loading, in the order they were made. */
    private val pendingSystem = ArrayDeque<Pair<String, ((Boolean) -> Unit)?>>()

    /** Who to tell when the phone's own voice has actually finished speaking. */
    private var utteranceCallback: ((Boolean) -> Unit)? = null

    /**
     * Which installed engine speaks which language.
     *
     * One engine is rarely good at both: he has Marmalade, which is natural but has no Arabic,
     * and Google's engine, which has Arabic but sounds plain in English. So the language of the
     * text picks the engine, and an engine that turns out not to support that language is never
     * used for it - the system default speaks instead, silently, because silence is the only
     * outcome that is not allowed.
     */
    var engineForEnglish: String
        get() = preferences.getString("engine_en", "") ?: ""
        set(value) {
            lastNote = ""
            preferences.edit().putString("engine_en", value).apply()
        }

    var engineForArabic: String
        get() = preferences.getString("engine_ar", "") ?: ""
        set(value) {
            lastNote = ""
            preferences.edit().putString("engine_ar", value).apply()
        }

    /**
     * The voice inside that engine, by the name the engine itself reports.
     *
     * An engine is not a voice: Marmalade ships several, and the same engine sounds different in
     * Arabic and in English. Empty means "whatever the engine picks for that language", which is
     * what he had before, so nothing changes until he chooses.
     */
    var voiceNameForArabic: String
        get() = preferences.getString("voice_name_ar", "") ?: ""
        set(value) {
            lastNote = ""
            preferences.edit().putString("voice_name_ar", value).apply()
        }

    var voiceNameForEnglish: String
        get() = preferences.getString("voice_name_en", "") ?: ""
        set(value) {
            lastNote = ""
            preferences.edit().putString("voice_name_en", value).apply()
        }

    /** How fast it speaks, 0.5 to 2.0. One per language, because Arabic and English do not want
     * the same pace to sound natural. */
    var rateForArabic: Float
        get() = preferences.getFloat("rate_ar", 1.0f)
        set(value) {
            lastNote = ""
            preferences.edit().putFloat("rate_ar", value.coerceIn(0.5f, 2.0f)).apply()
        }

    var rateForEnglish: Float
        get() = preferences.getFloat("rate_en", 1.0f)
        set(value) {
            lastNote = ""
            preferences.edit().putFloat("rate_en", value.coerceIn(0.5f, 2.0f)).apply()
        }

    /**
     * The voices an engine offers for a language, as display name to the name the engine wants.
     * Asking the engine is the only honest way to know: the list is whatever is installed.
     */
    fun voicesFor(enginePackage: String, arabic: Boolean): List<Pair<String, String>> = runCatching {
        val probe = TextToSpeech(context, null, enginePackage)
        try {
            val locale = if (arabic) java.util.Locale.forLanguageTag("ar-EG") else java.util.Locale.US
            probe.voices.orEmpty()
                .filter { it.locale.language == locale.language }
                // Network voices used to be hidden. A phone whose Arabic lives in a network voice
                // then showed an empty list and silently used the default, so they are listed and
                // marked instead: offline or not is a fact he needs, not a filter.
                .map { voice ->
                    val name = voice.name.substringAfterLast('-').ifBlank { voice.name }
                    (if (voice.isNetworkConnectionRequired) "$name · net" else name) to voice.name
                }
                .distinctBy { it.second }
                .sortedBy { it.first }
        } finally {
            runCatching { probe.shutdown() }
        }
    }.getOrDefault(emptyList())

    /** The recognition services installed on the phone, as label to "package/class". */
    fun recogniserServices(): List<Pair<String, String>> = runCatching {
        val pm = context.packageManager
        pm.queryIntentServices(
            android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0
        ).mapNotNull { info ->
            val service = info.serviceInfo ?: return@mapNotNull null
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(service.packageName, 0)).toString()
            }.getOrDefault(service.packageName)
            label to "${service.packageName}/${service.name}"
        }.distinctBy { it.second }
    }.getOrDefault(emptyList())

    /** The recogniser he picked, as "package/class". Empty means the system default. */
    var recogniserComponent: String
        get() = preferences.getString("stt_component", "") ?: ""
        set(value) {
            lastNote = ""
            preferences.edit().putString("stt_component", value).apply()
        }

    /** What will speak this language now, in one line, for the settings row. */
    fun speakingLine(arabic: Boolean): String {
        val enginePkg = if (arabic) engineForArabic else engineForEnglish
        val voiceName = if (arabic) voiceNameForArabic else voiceNameForEnglish
        val rate = if (arabic) rateForArabic else rateForEnglish
        val engineLabel = enginePkg.ifBlank { t("the phone's default engine") }
        val voiceLabel = voiceName.substringAfterLast('-').ifBlank { t("the engine's own pick") }
        val phone = tf("%s · %s · speed %s", engineLabel, voiceLabel, String.format(java.util.Locale.US, "%.1f", rate))
        return if (sourceFor(arabic) == SpeechVoice.GEMINI) {
            tf("Gemini voice · falls back to %s", phone)
        } else {
            phone
        }
    }

    /** Applies the voice and the pace he chose, and says so when the engine cannot honour it. */
    private fun applyChosenVoice(engine: TextToSpeech, arabic: Boolean): Boolean {
        val wanted = if (arabic) voiceNameForArabic else voiceNameForEnglish
        val rate = if (arabic) rateForArabic else rateForEnglish
        runCatching { engine.setSpeechRate(rate) }
        if (wanted.isBlank()) return true
        val match = runCatching { engine.voices?.firstOrNull { it.name == wanted } }.getOrNull()
        if (match == null) {
            lastNote = tf("The voice %s is not on this engine any more, so it used its own.", wanted)
            return false
        }
        val ok = runCatching {
            engine.voice = match
            engine.voice?.name == wanted
        }.getOrDefault(false)
        if (!ok) lastNote = tf("The engine refused the voice %s, so it used its own.", wanted)
        return ok
    }

    /** Installed text-to-speech engines, as label to package, for the settings rows. */
    fun installedEngines(): List<Pair<String, String>> = runCatching {
        val pm = context.packageManager
        val intent = android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        pm.queryIntentServices(intent, 0).mapNotNull { service ->
            val pkg = service.serviceInfo?.packageName ?: return@mapNotNull null
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
            label to pkg
        }.distinctBy { it.second }
    }.getOrDefault(emptyList())

    var voice: SpeechVoice
        get() = SpeechVoice.from(preferences.getString("voice", SpeechVoice.GEMINI.key))
        set(value) {
            // A note about the engine that was speaking a moment ago is not about the voice he
            // just picked, so choosing a voice clears it instead of leaving a red line behind.
            lastNote = ""
            preferences.edit().putString("voice", value.key).apply()
        }

    /**
     * Which source speaks a language: the Gemini voice or this phone's own engine.
     *
     * He asked to choose it, and the two are genuinely different things: Gemini needs the network
     * and his key and sounds better; the phone's engine works offline and costs nothing. One
     * choice per language, because Arabic and English rarely want the same one. Until he picks,
     * both read the single old preference, so an existing install behaves exactly as before.
     */
    var sourceForArabic: SpeechVoice
        get() = SpeechVoice.from(preferences.getString("source_ar", voice.key))
        set(value) {
            lastNote = ""
            preferences.edit().putString("source_ar", value.key).apply()
        }

    var sourceForEnglish: SpeechVoice
        get() = SpeechVoice.from(preferences.getString("source_en", voice.key))
        set(value) {
            lastNote = ""
            preferences.edit().putString("source_en", value.key).apply()
        }

    /** The source that will speak a language, so the screen and the speaker cannot disagree. */
    fun sourceFor(arabic: Boolean): SpeechVoice =
        SpeechVoice.sourceFor(arabic, sourceForArabic, sourceForEnglish)

    /** Speak [text] with [voice], reporting when it finishes. */
    fun speak(
        text: String,
        voice: SpeechVoice = sourceFor(SpeechVoice.isArabicText(text)),
        onDone: ((Boolean) -> Unit)? = null
    ) {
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

    /** The sentence a sample speaks, in the language it is sampling. */
    fun sampleText(arabic: Boolean): String = if (arabic) {
        // The sample is spoken data, not interface text: it must be in the language being
        // sampled, whatever language the interface is in.
        ar("أهلاً يا أحمد، ده صوتي الجديد. جرب كده وقولي رأيك.")
    } else {
        "Hi Ahmed, this is my new voice. Try it and tell me what you think."
    }

    /**
     * Hear the voice chosen for one language, engine, voice and pace all included. This is the
     * button that answers "which engine is actually going to speak to me".
     */
    fun sampleFor(arabic: Boolean) {
        // Whatever he chose for that language, Gemini or the phone: the sample is the proof.
        speak(sampleText(arabic), sourceFor(arabic))
    }

    /**
     * Hear one specific voice before choosing it. It builds its own engine instance, speaks, and
     * shuts it down: the picker must be able to let him try a voice without committing to it.
     */
    fun previewVoice(
        enginePackage: String,
        voiceName: String,
        arabic: Boolean,
        onDone: ((Boolean) -> Unit)? = null
    ) {
        val text = sampleText(arabic)
        val locale = if (arabic) java.util.Locale.forLanguageTag("ar-EG") else java.util.Locale.US
        var probe: TextToSpeech? = null
        probe = TextToSpeech(context, { status ->
            val engine = probe
            if (status != TextToSpeech.SUCCESS || engine == null) {
                lastNote = t("This engine could not start, so the sample did not play.")
                onDone?.invoke(false)
                runCatching { probe?.shutdown() }
                return@TextToSpeech
            }
            runCatching { engine.setLanguage(locale) }
            runCatching { engine.voices?.firstOrNull { it.name == voiceName } }.getOrNull()?.let { wanted ->
                runCatching { engine.voice = wanted }
            }
            runCatching { engine.setSpeechRate(if (arabic) rateForArabic else rateForEnglish) }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    runCatching { engine.shutdown() }
                    onDone?.invoke(true)
                }
                @Deprecated("the old callback the platform still calls")
                override fun onError(utteranceId: String?) {
                    lastNote = t("The engine refused this voice, so the sample did not play.")
                    runCatching { engine.shutdown() }
                    onDone?.invoke(false)
                }
            })
            val queued = runCatching {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "soulmindx-sample")
            }.getOrDefault(TextToSpeech.ERROR)
            if (queued == TextToSpeech.ERROR) {
                lastNote = t("The engine refused this voice, so the sample did not play.")
                runCatching { engine.shutdown() }
                onDone?.invoke(false)
            }
        }, enginePackage.takeIf { it.isNotBlank() })
    }

    fun stop() {
        runCatching { player?.stop(); player?.release() }
        player = null
        // The spoken file used to survive stop(): every interrupted reply left a wav behind.
        playingFile?.let { stale -> runCatching { stale.delete() } }
        playingFile = null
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
            lastNote = t("No Gemini key, so the phone's voice spoke instead.")
            speakWithPhone(text, onDone)
            return
        }
        Thread {
            val audio = runCatching { requestSpeech(text, key) }.getOrElse { error ->
                lastNote = tf("Gemini TTS failed (%s). The phone's voice spoke instead.", error.message)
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
                lastNote = tf("Could not keep the spoken reply: %s", it.message)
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

    /** The file the player is on, so stop() can delete it instead of leaking it. */
    private var playingFile: File? = null

    private fun play(file: File, text: String, onDone: ((Boolean) -> Unit)?) {
        playingFile = file
        // Anything from an earlier run that never reached stop() goes now.
        runCatching {
            file.parentFile?.listFiles()
                ?.filter { it != file && it.name.endsWith(".wav") }
                ?.forEach { it.delete() }
        }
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
                    lastNote = t("The Gemini voice could not play here, so the phone's voice spoke instead.")
                    speakWithPhone(text, onDone)
                    true
                }
                prepare()
                start()
            }
        }.onFailure {
            lastNote = tf("Could not play the spoken reply: %s", it.message)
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
                lastNote = t("No working voice engine on this phone. Install a text-to-speech engine from Android settings ") +
                    t("(Settings ← Accessibility ← Text-to-speech) and choose it there.")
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
        // The language of the text picks the engine he chose for that language, when it can
        // actually speak it; otherwise the system default does, without a complaint.
        val arabicText = text.any { it in '\u0600'..'\u06FF' }
        val chosen = if (arabicText) engineForArabic else engineForEnglish
        if (chosen.isNotBlank()) {
            val locale = if (arabicText) java.util.Locale.forLanguageTag("ar-EG") else java.util.Locale.US
            if (speakWithChosen(text, chosen, locale, if (arabicText) "soulmindx-voice-ar" else "soulmindx-voice-en", onDone)) return
        }
        if (!systemReady) {
            pendingSystem.addLast(text to onDone)
            return
        }
        utteranceCallback = onDone
        applyLanguageFor(text)
        applyChosenVoice(engine, text.any { it in '\u0600'..'\u06FF' })
        val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "soulmindx-voice")
        if (queued == TextToSpeech.ERROR) {
            // The engine he picked may have been replaced or switched off since it was created.
            // Rebuild it once rather than keeping a dead one.
            runCatching { engine.shutdown() }
            system = null
            systemReady = false
            lastNote = t("The voice engine changed, so I am starting again.")
            speakWithPhone(text, onDone)
        }
    }

    /**
     * Speaks through the engine chosen for this language. Returns false when that engine cannot
     * actually speak it, so the caller falls back to the system default instead of going silent.
     */
    private fun speakWithChosen(
        text: String,
        packageName: String,
        locale: java.util.Locale,
        utterance: String,
        onDone: ((Boolean) -> Unit)?
    ): Boolean {
        val engine = chosenEngines[packageName] ?: runCatching {
            TextToSpeech(context, { status ->
                if (status == TextToSpeech.SUCCESS) {
                    chosenReady.add(packageName)
                    val queue = pendingChosen[packageName] ?: return@TextToSpeech
                    while (queue.isNotEmpty()) {
                        val (queued, callback) = queue.removeFirst()
                        utteranceCallback = callback
                        chosenEngines[packageName]?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, utterance)
                    }
                } else {
                    chosenEngines.remove(packageName)
                    chosenReady.remove(packageName)
                    val queue = pendingChosen.remove(packageName) ?: return@TextToSpeech
                    while (queue.isNotEmpty()) queue.removeFirst().second?.invoke(false)
                }
            }, packageName)
        }.getOrNull()?.also { created -> created.setOnUtteranceProgressListener(progressListener()) }
        if (engine == null) return false
        chosenEngines[packageName] = engine
        if (!chosenReady.contains(packageName)) {
            pendingChosen.getOrPut(packageName) { ArrayDeque() }.addLast(text to onDone)
            return true
        }
        if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE) {
            // Not a match after all: drop this engine for that language and let the default speak.
            runCatching { engine.shutdown() }
            chosenEngines.remove(packageName)
            chosenReady.remove(packageName)
            return false
        }
        engine.setLanguage(locale)
        applyChosenVoice(engine, locale.language.startsWith("ar"))
        utteranceCallback = onDone
        return engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utterance) != TextToSpeech.ERROR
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
                ?.substringAfterLast('.')?.takeIf { it.isNotBlank() } ?: t("the phone's engine")
            val language = if (arabic) t("Arabic") else t("English")
            lastNote = tf("%s cannot pronounce %s. Choose another engine in the phone's voice settings, ", engineName, language) +
                t("or use the Gemini voice from here.")
        }
    }

    /** The same completion reporting for whichever engine is speaking. */
    private fun progressListener() = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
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
    }

    private companion object {
        const val MODEL = "gemini-3.8-flash-tts"
    }
}
