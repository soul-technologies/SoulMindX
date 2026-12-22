package com.soultechnologies.soulmindx.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.ai.ToolRegistry
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.ui.i18n.ar
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.ui.i18n.tf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The call without the live socket: the phone's own recogniser hears him, the normal chat model
 * answers, and the chosen voice speaks the answer.
 *
 * This is the path that works with any key and on any connection, so a call is never dead just
 * because the live service is unavailable. It is a turn-taking call, not a simultaneous one:
 * he speaks, it answers, then it listens again.
 */
class VoiceFallback(
    private val context: Context,
    private val container: AppContainer,
    /**
     * Ask Android for on-device recognition only. It works where the phone has an offline
     * Arabic model and fails where it does not, so the call says which one it is using instead
     * of pretending the network is not there.
     */
    private val offlineOnly: Boolean = false,
    private val onHeard: (String) -> Unit,
    private val onReply: (String) -> Unit,
    private val onState: (String) -> Unit,
    private val onError: (String) -> Unit,
    /** Called when listening has stopped for good: the reason, and the call needs his tap. */
    private val onStopped: (String) -> Unit = {},
    /** Called just before the microphone opens: the screen drops the keyboard and the caret. */
    private val onBeforeListen: () -> Unit = {},
    /**
     * What the recogniser refused and which language it listens in instead. The call screen keeps
     * this line until a listen succeeds in the language he chose, so the step-down is never silent.
     */
    private val onLanguageNote: (String) -> Unit = {}
) {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val history = mutableListOf<AiPromptMessage>()

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var job: Job? = null
    private var retries = 0
    /** 0 = the language he chose, 1 = the phone's language, 2 = no language at all. */
    private var languageAttempt = 0
    /** The tag the last listen asked for, so a change in the setting resets the step-down. */
    private var lastAsked = ""
    /** One re-listen is allowed when the text came back in the wrong script. */
    private var scriptRetried = false
    /** The last words that came back, so the spoken cover word matches the language he speaks. */
    private var lastHeard = ""

    /**
     * The persona he made active. The call path had none at all, so the voice he picked and the
     * persona he wrote were both ignored on the path he actually uses.
     */
    @Volatile
    private var personaPrompt = ""

    /**
     * The tag the recogniser is asked for: his choice from Settings or the call screen, and the
     * app's own language until he makes one. It is passed as the standard EXTRA_LANGUAGE, so any
     * recognition service - Marmalade STT included - reads it.
     */
    private fun requestedLanguageTag(): String {
        val settings = container.settings.settings.value
        val chosen = runCatching {
            com.soultechnologies.soulmindx.core.AppLanguage.valueOf(settings.recognitionLanguage)
        }.getOrNull() ?: settings.language
        return CallPrompt.recogniserTag(chosen == com.soultechnologies.soulmindx.core.AppLanguage.ARABIC)
    }
    private var focusWaits = 0
    /** The last error code the service gave, and the language we asked it for: both go in the
     * one diagnostic line, so a refusal can be identified instead of guessed at. */
    private var lastErrorCode = -1
    private var languageAsked = "ar-EG"

    /** Set by stop(): nothing may open the microphone again after he closed the call. */
    @Volatile
    private var stopped = false

    fun start() {
        stopped = false
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val message = t("This phone has no speech recognition service installed, so it cannot hear you on this path.")
            onError(message)
            onStopped(message)
            return
        }
        // Offline recognition needs a language pack that this phone may not have. Saying so
        // beats listening into a void and calling the silence an error code.
        if (offlineOnly && android.os.Build.VERSION.SDK_INT >= 31 &&
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            val message = t("Offline speech recognition is not available on this phone: there is no downloaded language pack for the speech service. Try the phone-voice path with a network, or the live call.")
            onError(message)
            onStopped(message)
            return
        }
        listening = true
        loadPersona()
        // Which engine is answering is on screen, because "on the phone" and "in the cloud" are
        // different promises: one works offline and costs nothing, the other needs a key.
        val settings = container.settings.settings.value
        val where = if (settings.activeProviderKind == ProviderKind.ON_DEVICE) {
            t("the model on the phone")
        } else {
            t("the cloud model")
        }
        onState(
            if (offlineOnly) {
                t("Offline · speech recognition on the phone (needs a downloaded offline model)")
            } else {
                tf("%s · %s", where, settings.activeModel)
            }
        )
        listen()
    }

    /**
     * Reads the active persona once, when the call starts. A miss here is not fatal: the call
     * still answers, it just answers as the plain assistant.
     */
    private fun loadPersona() {
        scope.launch {
            runCatching {
                val id = container.settings.settings.value.activeProfileId.ifBlank { "agent-general" }
                container.repository.agentById(id)
            }.getOrNull()?.let { agent ->
                personaPrompt = "${agent.name}: ${agent.instructions}"
            }
        }
    }

    /**
     * Feeds the "Follow what I speak" switch. Nothing ever wrote the detected language, so the
     * status line under that switch described behaviour that did not exist.
     */
    private fun noteSpokenLanguage(text: String) {
        if (text.isBlank()) return
        val settings = container.settings.settings.value
        if (settings.languageMode != com.soultechnologies.soulmindx.core.LanguageMode.AUTO) return
        // Fewer than three letters is a cough or an "ok", not a language: it must not flip the line.
        if (text.count { it.isLetter() } < 3) return
        val picked = if (CallPrompt.spokenIsArabic(text)) {
            com.soultechnologies.soulmindx.core.AppLanguage.ARABIC
        } else {
            com.soultechnologies.soulmindx.core.AppLanguage.ENGLISH
        }
        if (settings.detectedLanguage == picked.name) return
        scope.launch { runCatching { container.settings.updateDetectedLanguage(picked) } }
    }

    /** He switched the listening language on the call screen: the next listen uses it. */
    fun reloadLanguage() {
        languageAttempt = 0
    }

    /** His tap on "try again" after the recogniser gave up. */
    fun retry() {
        retries = 0
        listening = true
        relisten(300)
    }

    fun stop() {
        stopped = true
        listening = false
        job?.cancel()
        job = null
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun listen() {
        if (!listening) return
        // Creating and starting a recogniser off the main thread gives ERROR_CLIENT with no
        // callback at all, so both happen on the main looper.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { listen() }
            return
        }
        // The microphone permission is checked at the moment of listening, not only when the
        // screen opened: a permission revoked in between otherwise shows up as a service refusal.
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            stopWith(t("The microphone permission is not granted right now. Allow the microphone in the app settings and try again."))
            return
        }
        // A speech service can refuse while our activity is not the one in front - a dialog, the
        // keyboard, or an overlay on MIUI. Wait for the window instead of starting into that.
        val activity = context as? android.app.Activity
        if (activity != null && !activity.hasWindowFocus() && focusWaits < 8) {
            focusWaits++
            main.postDelayed({ if (listening) listen() }, 400)
            return
        }
        focusWaits = 0
        // He can change the language while the call is open; the step-down from an earlier
        // failure must not carry over into the new language.
        val asked = requestedLanguageTag()
        if (asked != lastAsked) {
            lastAsked = asked
            languageAttempt = 0
            scriptRetried = false
        }
        // A speech service refuses the request when our window is not the focused one, and an
        // open keyboard holds that focus. Both go before the microphone opens.
        clearKeyboardAndFocus()
        val fresh = ensureRecognizer()
        onState(t("Listening… talk"))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // The language steps down when the service refuses it: ar-EG first, then the phone's
            // own language, then no language at all and let the service choose. A service with no
            // Arabic pack refuses ar-EG outright, which is what looked like a dead recogniser.
            languageAttempt.let { attempt ->
                when (attempt) {
                    0 -> {
                        languageAsked = requestedLanguageTag()
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageAsked)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageAsked)
                    }
                    1 -> {
                        languageAsked = java.util.Locale.getDefault().toLanguageTag()
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageAsked)
                    }
                    else -> languageAsked = "none"
                }
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (offlineOnly) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        val start = { runCatching { recognizer?.startListening(intent) }
            .onFailure { onError(tf("I cannot start the microphone: %s", it.message.orEmpty())) } }
        if (fresh) {
            // A just-created recogniser is not bound to its service yet, and a start that lands
            // in that window is refused as a client error. Give the binding a moment.
            main.postDelayed({ if (listening) start() }, 250)
        } else {
            start()
        }
    }

    /**
     * The one line every failure carries: the error code, the recognition service Android
     * resolved, the language we asked for, and whether our window had focus at the moment of the
     * call. Those four facts separate a refused service from a refused language from a lost
     * window, without another round of guessing.
     */
    private fun diagnostic(): String {
        val kind = when {
            context is android.app.Activity -> "Activity"
            context === context.applicationContext -> "Application"
            else -> context.javaClass.simpleName
        }
        val main = if (Looper.myLooper() == Looper.getMainLooper()) "main" else "off-main"
        val activity = context as? android.app.Activity
        val focus = when {
            activity == null -> "no-activity"
            activity.hasWindowFocus() -> "true"
            else -> "false"
        }
        return " [code=$lastErrorCode, svc=${recognitionService()}, lang=$languageAsked, " +
            "focus=$focus, ctx=$kind, thread=$main]"
    }

    /** Which recognition service Android resolved, and how many others are installed. */
    private fun recognitionService(): String {
        val chosen = runCatching {
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                "voice_recognition_service"
            )
        }.getOrNull()
        val installed = runCatching {
            context.packageManager.queryIntentServices(
                Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0
            ).mapNotNull { info -> info.serviceInfo?.let { "${it.packageName}/${it.name}" } }
        }.getOrNull().orEmpty()
        val resolved = chosen?.takeIf { it.isNotBlank() }
            ?: installed.firstOrNull()
            ?: "none"
        return if (installed.size > 1) "$resolved(+${installed.size - 1})" else resolved
    }

    /**
     * Give up the keyboard and the caret before listening. Without this the IME keeps the window
     * focus, and a service that requires it refuses every request - which looks like a dead
     * recogniser rather than a focused text field.
     */
    private fun clearKeyboardAndFocus() {
        runCatching { onBeforeListen() }
        val activity = context as? android.app.Activity ?: return
        runCatching {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            val view = activity.currentFocus
            if (view != null) {
                imm?.hideSoftInputFromWindow(view.windowToken, 0)
                view.clearFocus()
            }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = onState(t("Listening… talk"))
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = onState(t("Working out what you said…"))
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotBlank()) onHeard(text)
        }

        override fun onResults(results: Bundle?) {
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            noteScriptMismatch(text)
            // It listened in the language he chose: the step-down note is no longer true.
            if (languageAttempt == 0) onLanguageNote("")
            lastHeard = text
            noteSpokenLanguage(text)
            if (text.isBlank()) {
                listen()
            } else {
                retries = 0
                onHeard(text)
                answer(text)
            }
        }

        override fun onError(error: Int) {
            lastErrorCode = error
            if (!listening) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    retries = 0
                    onState(t("I did not hear anything, listening again"))
                    relisten(400)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    stopWith(t("The microphone permission is not granted, so no sound comes in. Allow the microphone in the app settings and try again."))
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> stepDownLanguage()
                SpeechRecognizer.ERROR_CLIENT -> {
                    // Some stacks report a refused language as a client error, so the next language
                    // down is tried before this is treated as a dead service.
                    if (languageAttempt < 2) {
                        stepDownLanguage()
                    } else {
                        retryOrStop(
                            t("The speech recognition service is installed but refused the request. Make sure the Google app is not disabled and that voice services are running: Android Settings → Apps → Google → remove the disable, then System → Languages & input → Voice input. You can also type your message below instead of talking, and the call carries on.")
                        )
                    }
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                    retryOrStop(t("The speech recognition service is busy with another app."))
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    retryOrStop(t("Speech recognition needs a network on this path and the network is not responding."))
                SpeechRecognizer.ERROR_AUDIO ->
                    retryOrStop(t("The microphone is not delivering sound to the service. Close any other app using the microphone and try again."))
                SpeechRecognizer.ERROR_SERVER ->
                    retryOrStop(t("The speech recognition service returned an error on its side."))
                else ->
                    retryOrStop(tf("Speech recognition stopped with error %s.", error.toString()))
            }
        }
    }

    /**
     * A turn he typed instead of spoke.
     *
     * A phone with no working recogniser used to leave him stuck on a call screen he could not
     * talk to. Typing goes down the same path a spoken sentence does - same history, same model,
     * same spoken reply - so the call still works when the speech service does not.
     */
    fun submitTyped(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        stopped = false
        listening = false
        runCatching { recognizer?.stopListening() }
        onHeard(clean)
        answer(clean)
    }

    private fun answer(text: String) {
        listening = false
        onState(t("Thinking…"))
        // A local model can take several seconds per sentence, and a silent line feels broken.
        // One short word in his chosen voice covers the wait; it never touches the listening loop
        // and it is cut the moment the real reply starts speaking.
        main.postDelayed(filler, FILLER_DELAY_MS)
        history += AiPromptMessage(MessageRole.USER, text)
        val settings = container.settings.settings.value
        val provider = settings.activeProviderKind
        // Which language this turn answers in is decided from the words that came back from the
        // recogniser, not from the app's language: "hello hello" with the app in Arabic used to be
        // answered in Arabic. The rule comes last, after everything else, so nothing above it can
        // overrule it.
        val spokenRule = CallPrompt.answerRule(text)
        val config = AiRequestConfig(
            kind = provider,
            baseUrl = settings.customBaseUrl,
            model = settings.activeModel,
            apiKey = container.keyVault.getApiKey(provider),
            systemPrompt = buildString {
                append("You are SoulMindX, Ahmed Adel's assistant from Soul Technologies. ")
                append("Never translate your own answer. ")
                append("Keep the reply to one or two short sentences: it is read aloud in a call. ")
                if (personaPrompt.isNotBlank()) {
                    append("Persona (tone and content, never the language rule after it): ")
                    append(personaPrompt)
                    append(". ")
                }
                // The language rule is last on purpose: on a small model the prompt's own
                // language and the persona both push, and the rule has to outrank them.
                append(spokenRule)
            },
            messages = history.takeLast(12)
        )
        // The reply is spoken as it is written, one finished sentence at a time, instead of
        // waiting for the last word of the whole answer. On a phone-sized model that is the
        // difference between a call that answers and a call that sits silent for half a minute.
        val builderText = StringBuilder()
        val sentenceQueue = ArrayDeque<String>()
        val handedToVoice = StringBuilder()
        var speaking = false
        var finished = false
        var resumed = false
        fun pump() {
            if (speaking) return
            val next = sentenceQueue.removeFirstOrNull()
            if (next == null) {
                if (finished && !resumed) {
                    resumed = true
                    resumeListening()
                }
                return
            }
            speaking = true
            container.speech.speak(next) { ok ->
                main.post {
                    speaking = false
                    if (!ok) onError(container.speech.lastNote.ifBlank { t("The voice did not run") })
                    pump()
                }
            }
        }
        // Takes every complete sentence out of the text that has not been spoken yet.
        fun flushSentences(final: Boolean) {
            val unspoken = builderText.toString().removePrefix(handedToVoice.toString())
            if (unspoken.isBlank()) return
            var cut = -1
            for (i in unspoken.indices) {
                if (unspoken[i] in ".!?\u061F\n") cut = i
            }
            val take = when {
                cut >= 0 -> unspoken.substring(0, cut + 1)
                final -> unspoken
                else -> ""
            }
            val clean = take.trim()
            if (clean.isNotBlank()) {
                sentenceQueue.addLast(clean)
                handedToVoice.append(take)
            }
            pump()
        }
        job = scope.launch {
            var failure: String? = null
            container.chatEngine.run(config, ToolRegistry()).collect { event ->
                when (event) {
                    is ChatEvent.Text -> {
                        // Every read and write of the buffer happens on the main thread, so the
                        // splitter never reads a half-written sentence.
                        val delta = event.delta
                        main.post {
                            builderText.append(delta)
                            onReply(builderText.toString())
                            flushSentences(final = false)
                        }
                    }
                    is ChatEvent.Failed -> failure = event.message
                    else -> Unit
                }
            }
            main.removeCallbacks(filler)
            val failed = failure
            main.post {
                val reply = builderText.toString().trim()
                if (reply.isBlank()) {
                    onError(failed ?: t("No reply from the model"))
                    resumeListening()
                    return@post
                }
                history += AiPromptMessage(MessageRole.ASSISTANT, reply)
                onState(t("Answering in your chosen voice"))
                finished = true
                flushSentences(final = true)
                pump()
            }
        }
    }

    /**
     * Says one line when the recognised text is not in the script of the language asked for: the
     * service transcribed him into the other language, and answering that would be nonsense. The
     * answer still follows what he said, so the line explains rather than blocks.
     */
    private fun noteScriptMismatch(text: String) {
        if (text.isBlank()) return
        val asked = languageAsked
        val arabicLetters = text.count { it in '\u0600'..'\u06FF' }
        val latinLetters = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        val mismatch = (asked.startsWith("ar") && arabicLetters == 0 && latinLetters > 0) ||
            (asked.startsWith("en") && latinLetters == 0 && arabicLetters > 0)
        if (!mismatch) return
        if (!scriptRetried) {
            // He spoke one language and the service handed back the other. Asking once more with
            // the other language is the only thing that can still recover his actual words.
            scriptRetried = true
            onState(
                if (asked.startsWith("en")) {
                    t("I heard Arabic, trying to hear you again in English")
                } else {
                    t("I heard English, trying to hear you again in Arabic")
                }
            )
            relisten(400)
            return
        }
        val line = if (asked.startsWith("en")) {
            t("The recogniser heard Arabic while you have English selected. Change the language above if that is not what you said.")
        } else {
            t("The recogniser heard English while you have Arabic selected. Change the language above if that is not what you said.")
        }
        onState(line)
        onLanguageNote(line)
    }

    /** The one-word cover for a slow local model: spoken once, never chained, never resumable. */
    private val filler = Runnable {
        if (!stopped) {
            // The cover word is spoken in the language he is speaking, not the interface language.
            val arabic = CallPrompt.spokenIsArabic(lastHeard)
            onState(t("Thinking… one second"))
            runCatching { container.speech.speak(if (arabic) ar("ثانية واحدة") else "One second") }
        }
    }

    /** Two tries with a growing wait, then stop and say why. A tight loop is what made it spin. */
    private fun retryOrStop(reason: String) {
        retries++
        if (retries > MAX_RETRIES) {
            stopWith(tf("%s I stopped trying after %s attempts.", reason, MAX_RETRIES.toString()))
            return
        }
        val wait = 1000L shl (retries - 1)
        onState(tf("%s Trying again in %s seconds (%s/%s)", reason, (wait / 1000).toString(), retries.toString(), MAX_RETRIES.toString()))
        relisten(wait)
    }

    /**
     * Try the next language down; only a refusal at every step is a real failure. Every step is
     * announced twice: once in the moving status line, and once in the note that stays on the
     * call screen, because a language that changes under him is exactly what he objects to.
     */
    private fun stepDownLanguage() {
        if (languageAttempt < 2) {
            val refused = languageAsked
            languageAttempt++
            val note = when (CallPrompt.stepDownLevel(languageAttempt)) {
                CallPrompt.StepDown.PHONE_LANGUAGE -> tf(
                    "The recogniser refused %s, so it is listening in the phone's own language now. What it hears is not in the language you chose.",
                    refused
                )
                CallPrompt.StepDown.SERVICE_PICK -> tf(
                    "The recogniser refused %s and the phone's language too, so it is listening in whatever language it picks.",
                    refused
                )
            }
            onLanguageNote(note)
            onState(note)
            relisten(400)
        } else {
            retryOrStop(t("The speech recognition service refused the language you asked for."))
        }
    }

    private fun stopWith(rawReason: String) {
        val reason = rawReason + diagnostic()
        listening = false
        runCatching { recognizer?.cancel() }
        onError(reason)
        onStopped(reason)
    }

    /** One recogniser at a time: the on-device one where the offline path asked for it. */
    /** Returns true when a new recogniser was just created and is not bound yet. */
    private fun ensureRecognizer(): Boolean {
        if (recognizer != null) return false
        val picked = runCatching { container.speech.recogniserComponent }.getOrDefault("")
        val pickedComponent = picked.takeIf { it.isNotBlank() }
            ?.let { runCatching { android.content.ComponentName.unflattenFromString(it) }.getOrNull() }
        recognizer = if (offlineOnly && android.os.Build.VERSION.SDK_INT >= 31) {
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
                .getOrElse { SpeechRecognizer.createSpeechRecognizer(context) }
        } else if (pickedComponent != null) {
            // The recogniser he chose in Settings - Marmalade STT, for instance. If it cannot be
            // created the system default listens, and the screen says which one did.
            runCatching { SpeechRecognizer.createSpeechRecognizer(context, pickedComponent) }
                .getOrElse { SpeechRecognizer.createSpeechRecognizer(context) }
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer?.setRecognitionListener(listener)
        return true
    }

    private fun relisten(delayMs: Long) {
        // A fresh instance each time: a recogniser whose service was torn down answers every
        // later startListening with ERROR_CLIENT, which is exactly the loop he saw.
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        main.postDelayed({ if (listening) listen() }, delayMs)
    }

    companion object {
        const val MAX_RETRIES = 2
        /** How long the model gets before a short spoken filler covers the wait. */
        const val FILLER_DELAY_MS = 1400L

        /**
         * Android's own voice input, as a last resort: a phone whose in-app recogniser refuses
         * still has the system's voice entry, so a refusal is never a dead end on the call screen.
         */
        fun systemVoiceIntent(
            languageTag: String = CallPrompt.recogniserTag(arabic = true)
        ): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PROMPT, t("Talk and I will listen"))
        }
    }

    private fun resumeListening() {
        // A reply finishing after he hung up must not start listening again.
        if (stopped) return
        if (!listening) {
            listening = true
        }
        listen()
    }
}
