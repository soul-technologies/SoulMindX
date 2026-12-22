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
    private val onBeforeListen: () -> Unit = {}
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
        return when (chosen) {
            com.soultechnologies.soulmindx.core.AppLanguage.ARABIC -> "ar-EG"
            else -> "en-US"
        }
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
            val message = "الموبايل ده مفيهوش خدمة تعرف على الكلام متسطبة، فمش هينفع يسمعك في المسار ده."
            onError(message)
            onStopped(message)
            return
        }
        // Offline recognition needs a language pack that this phone may not have. Saying so
        // beats listening into a void and calling the silence an error code.
        if (offlineOnly && android.os.Build.VERSION.SDK_INT >= 31 &&
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            val message = "التعرف على الكلام أوفلاين مش متاح على الموبايل ده: مفيش باك عربي متحمّل " +
                "لخدمة الكلام. جرّب مسار صوت الموبايل بالنت، أو المكالمة المباشرة."
            onError(message)
            onStopped(message)
            return
        }
        listening = true
        // Which engine is answering is on screen, because "on the phone" and "in the cloud" are
        // different promises: one works offline and costs nothing, the other needs a key.
        val settings = container.settings.settings.value
        val where = if (settings.activeProviderKind == ProviderKind.ON_DEVICE) {
            "الموديل على الموبايل"
        } else {
            "الموديل السحابي"
        }
        onState(
            if (offlineOnly) {
                "أوفلاين · التعرف على الكلام على الموبايل (محتاج عربي أوفلاين متحمّل)"
            } else {
                "$where · ${settings.activeModel}"
            }
        )
        listen()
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
            stopWith("إذن الميكروفون مش ممنوح دلوقتي. اسمح بالميكروفون من إعدادات التطبيق وجرّب تاني.")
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
        onState("بسمع… اتكلم")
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
            .onFailure { onError("مش قادر أشغّل الميكروفون: ${it.message}") } }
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
        override fun onReadyForSpeech(params: Bundle?) = onState("بسمع… اتكلم")
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = onState("بفهم اللي قلته…")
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
                    onState("مسمعتش حاجة، بسمع تاني")
                    relisten(400)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    stopWith("إذن الميكروفون مش ممنوح، فمفيش صوت داخل. اسمح بالميكروفون من إعدادات التطبيق وجرّب تاني.")
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> stepDownLanguage()
                SpeechRecognizer.ERROR_CLIENT -> {
                    // Some stacks report a refused language as a client error, so the next language
                    // down is tried before this is treated as a dead service.
                    if (languageAttempt < 2) {
                        stepDownLanguage()
                    } else {
                        retryOrStop(
                            "خدمة التعرف على الكلام متسطبة بس رفضت الطلب. اتأكد إن تطبيق جوجل مش متقفّل " +
                                "وإن خدمة الكلام شغالة: إعدادات أندرويد ← Apps ← Google ← شيل الوقف، " +
                                "وبعدها System ← Languages & input ← Voice input. " +
                                "وتقدر تكتب رسالتك تحت بدل ما تتكلم، والمكالمة هتكمل عادي."
                        )
                    }
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                    retryOrStop("خدمة التعرف على الكلام مشغولة بتطبيق تاني.")
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    retryOrStop("التعرف على الكلام محتاج نت في المسار ده والنت مش راضي يستجيب.")
                SpeechRecognizer.ERROR_AUDIO ->
                    retryOrStop("الميكروفون مش بيوصل صوت للخدمة. اقفل أي تطبيق تاني بيستخدم الميكروفون وجرّب تاني.")
                SpeechRecognizer.ERROR_SERVER ->
                    retryOrStop("خدمة التعرف على الكلام رجّعت خطأ من عندها.")
                else ->
                    retryOrStop("التعرف على الكلام وقف بخطأ ($error).")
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
        onState("بفكر…")
        // A local model can take several seconds per sentence, and a silent line feels broken.
        // One short word in his chosen voice covers the wait; it never touches the listening loop
        // and it is cut the moment the real reply starts speaking.
        main.postDelayed(filler, FILLER_DELAY_MS)
        history += AiPromptMessage(MessageRole.USER, text)
        val settings = container.settings.settings.value
        val provider = settings.activeProviderKind
        val config = AiRequestConfig(
            kind = provider,
            baseUrl = settings.customBaseUrl,
            model = settings.activeModel,
            apiKey = container.keyVault.getApiKey(provider),
            // The answer follows the language he actually spoke: the recogniser decides that, and
            // a fixed rule here made an English question come back in Arabic.
            // The dialect is stated, not left to the model: the same prompt without this line
            // came back in Fusha on his phone, and he has told the app more than once that he
            // speaks Egyptian and does not want MSA.
            systemPrompt = "انت سول مايند، مساعد أحمد عادل من Soul Technologies. " +
                "رد بلغة رسالة المستخدم زي ما هي، ومتترجمش ردك. " +
                "ولو ردك بالعربي: اتكلم بالعامية المصرية بس، وممنوع الفصحى خالص، " +
                "وممنوع الشرح بالفصحى ولا كلمة فصحى في أول الرد. " +
                "خلي الرد جملة أو جملتين قصيرتين، لأن الرد بيتقرا بصوت مسموع في مكالمة.",
            messages = history.takeLast(20)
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
                    if (!ok) onError(container.speech.lastNote.ifBlank { "الصوت مشتغلش" })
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
                if (unspoken[i] in ".!?؟\n") cut = i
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
                    onError(failed ?: "مفيش رد من الموديل")
                    resumeListening()
                    return@post
                }
                history += AiPromptMessage(MessageRole.ASSISTANT, reply)
                onState("برد بصوتك المختار")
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
                if (asked.startsWith("en")) "سمعتك عربي، بجرّب أسمعك تاني بالإنجليزي"
                else "سمعتك إنجليزي، بجرّب أسمعك تاني بالعربي"
            )
            relisten(400)
            return
        }
        onState(
            if (asked.startsWith("en")) "التعرف سمعك عربي وأنت مختار إنجليزي، بدّل اللغة من فوق لو ده مش اللي قلته"
            else "التعرف سمعك إنجليزي وأنت مختار عربي، بدّل اللغة من فوق لو ده مش اللي قلته"
        )
    }

    /** The one-word cover for a slow local model: spoken once, never chained, never resumable. */
    private val filler = Runnable {
        if (!stopped) {
            onState("بفكر… ثانية واحدة")
            runCatching { container.speech.speak("ثانية واحدة") }
        }
    }

    /** Two tries with a growing wait, then stop and say why. A tight loop is what made it spin. */
    private fun retryOrStop(reason: String) {
        retries++
        if (retries > MAX_RETRIES) {
            stopWith(reason + " وقفت المحاولة بعد $MAX_RETRIES مرات.")
            return
        }
        val wait = 1000L shl (retries - 1)
        onState(reason + " بحاول تاني بعد ${wait / 1000} ثانية ($retries/$MAX_RETRIES)")
        relisten(wait)
    }

    /** Try the next language down; only a refusal at every step is a real failure. */
    private fun stepDownLanguage() {
        if (languageAttempt < 2) {
            languageAttempt++
            onState(
                when (languageAttempt) {
                    1 -> "خدمة الكلام مش بتعرف عربي، بجرّب لغة الموبايل"
                    else -> "بجرّب من غير تحديد لغة"
                }
            )
            relisten(400)
        } else {
            retryOrStop("خدمة التعرف على الكلام رفضت اللغة اللي طلبتها.")
        }
    }

    private fun stopWith(reason: String) {
        val reason = reason + diagnostic()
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
        fun systemVoiceIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "اتكلم وأنا هسمعك")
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
