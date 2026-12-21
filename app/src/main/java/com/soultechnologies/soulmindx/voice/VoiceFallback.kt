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
    private val onError: (String) -> Unit
) {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val history = mutableListOf<AiPromptMessage>()

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var job: Job? = null

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("الموبايل ده مفيهوش خدمة تعرف على الكلام، فمفيش مسار بديل.")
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
        if (recognizer == null) recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer?.setRecognitionListener(listener)
        listen()
    }

    fun stop() {
        listening = false
        job?.cancel()
        job = null
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun listen() {
        if (!listening) return
        onState("بسمع… اتكلم")
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (offlineOnly) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        runCatching { recognizer?.startListening(intent) }
            .onFailure { onError("مش قادر أشغّل الميكروفون: ${it.message}") }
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
            if (text.isBlank()) {
                listen()
            } else {
                onHeard(text)
                answer(text)
            }
        }

        override fun onError(error: Int) {
            if (!listening) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    onState("مسمعتش حاجة، بسمع تاني")
                    listen()
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    onError("محتاج إذن الميكروفون عشان أسمعك.")
                else -> {
                    onState("حصلت مشكلة في السماع ($error)، بحاول تاني")
                    main.postDelayed({ listen() }, 800)
                }
            }
        }
    }

    private fun answer(text: String) {
        listening = false
        onState("بفكر…")
        history += AiPromptMessage(MessageRole.USER, text)
        val settings = container.settings.settings.value
        val provider = settings.activeProviderKind
        val config = AiRequestConfig(
            kind = provider,
            baseUrl = settings.customBaseUrl,
            model = settings.activeModel,
            apiKey = container.keyVault.getApiKey(provider),
            systemPrompt = "انت سول مايند، مساعد أحمد عادل من Soul Technologies. " +
                "رد بالعامية المصرية وبجمل قصيرة، لأن الرد بيتقرا بصوت مسموع.",
            messages = history.takeLast(20)
        )
        job = scope.launch {
            val builder = StringBuilder()
            var failure: String? = null
            container.chatEngine.run(config, ToolRegistry()).collect { event ->
                when (event) {
                    is ChatEvent.Text -> {
                        builder.append(event.delta)
                        onReply(builder.toString())
                    }
                    is ChatEvent.Failed -> failure = event.message
                    else -> Unit
                }
            }
            val reply = builder.toString().trim()
            if (reply.isBlank()) {
                onError(failure ?: "مفيش رد من الموديل")
                resumeListening()
                return@launch
            }
            history += AiPromptMessage(MessageRole.ASSISTANT, reply)
            onState("برد بصوتك المختار")
            container.speech.speak(reply) { ok ->
                main.post {
                    if (!ok) onError(container.speech.lastNote.ifBlank { "الصوت مشتغلش" })
                    resumeListening()
                }
            }
        }
    }

    private fun resumeListening() {
        if (!listening) {
            listening = true
        }
        listen()
    }
}
