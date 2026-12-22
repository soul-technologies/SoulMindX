package com.soultechnologies.soulmindx.ui.screens
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.voice.LiveAudio
import com.soultechnologies.soulmindx.voice.LiveSession
import com.soultechnologies.soulmindx.voice.VoiceFallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import android.content.Intent

/**
 * The live call: he talks, the model answers in his chosen voice, and everything about the call
 * is on screen - the connection state, what was heard, what is being said, how long it has been
 * running, what it costs per minute, and what Google does with the audio on a free key.
 *
 * The call is one WebSocket to the Gemini Live API. If Google ends the session it says so first
 * and the session reconnects with the resumption handle it was given, so the conversation
 * carries on instead of stopping mid-sentence.
 */
@Composable
fun LiveCallScreen(container: AppContainer, onClose: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { LiveCallController(container, context) }
    // The persona he made active, handed to the call before it starts: the screen already has
    // the list, so the controller does not read the database from inside start().
    val personas by container.repository.observeAgents()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activePersonaId = container.settings.settings.collectAsStateWithLifecycle().value.activeProfileId
    LaunchedEffect(personas, activePersonaId) {
        val active = personas.firstOrNull { it.id == activePersonaId }
            ?: personas.firstOrNull { it.id == "agent-general" }
        controller.personaPrompt = active?.let { "${it.name}: ${it.instructions}" }.orEmpty()
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val detail by controller.detail.collectAsStateWithLifecycle()
    val heard by controller.heard.collectAsStateWithLifecycle()
    val said by controller.said.collectAsStateWithLifecycle()
    val level by controller.level.collectAsStateWithLifecycle()
    val muted by controller.muted.collectAsStateWithLifecycle()
    val seconds by controller.seconds.collectAsStateWithLifecycle()
    val mode by controller.mode.collectAsStateWithLifecycle()
    val stopped by controller.stopped.collectAsStateWithLifecycle()
    val activity = context as? android.app.Activity
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Listening must own the focused window: the screen drops the keyboard and the caret the
    // moment the recogniser starts, before the service is asked to listen.
    controller.beforeListen = {
        runCatching { focusManager.clearFocus() }
        runCatching { keyboard?.hide() }
    }
    // Android's own voice input, for a phone whose in-app recogniser refuses to listen.
    val systemVoice = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data
            ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            .orEmpty()
        if (text.isNotBlank()) controller.sendTyped(text)
    }
    var permanentDenial by remember { mutableStateOf(false) }
    val hasKey = remember { container.keyVault.getApiKey(ProviderKind.GEMINI).isNotBlank() }

    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        if (granted) {
            permanentDenial = false
            controller.start()
        } else {
            // No rationale left means Android will not show the dialog again: the only way
            // forward is the app's settings page, so the screen offers exactly that.
            permanentDenial = activity?.let {
                !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                    it,
                    Manifest.permission.RECORD_AUDIO
                )
            } ?: false
        }
    }

    LaunchedEffect(hasKey, permissionGranted, mode) {
        // start() decides between the live socket and the recogniser path, so the call begins
        // with whichever one his setup can actually run - no dead screen waiting for a tap.
        if (mode == "live" && permissionGranted) controller.start()
    }
    DisposableEffect(Unit) {
        onDispose { controller.stop() }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "مكالمة مباشرة مع سول مايند",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("live_title")
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when (state) {
                    LiveSession.State.CONNECTING -> "بفتح الاتصال…"
                    LiveSession.State.READY -> "متصل · اتكلم عادي"
                    LiveSession.State.RECONNECTING -> "جوجل هتقفل الاتصال، بعدّ الاتصال…"
                    LiveSession.State.CLOSED -> "المكالمة اتقفلت"
                    LiveSession.State.FAILED -> "الاتصال فشل"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            if (detail.isNotBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                String.format(java.util.Locale.US, "%02d:%02d", seconds / 60, seconds % 60),
                style = MaterialTheme.typography.headlineMedium
            )

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == "live",
                    onClick = { controller.useLive() },
                    label = { Text("Gemini Live") },
                    modifier = Modifier.testTag("live_mode_live")
                )
                FilterChip(
                    selected = mode == "fallback",
                    onClick = { controller.useFallback() },
                    label = { Text("صوت الموبايل") },
                    modifier = Modifier.testTag("live_mode_fallback")
                )
                FilterChip(
                    selected = mode == "offline",
                    // On-device recognition arrived with Android 12; below that the chip would
                    // promise an offline call the phone cannot make.
                    enabled = android.os.Build.VERSION.SDK_INT >= 31,
                    onClick = { controller.useFallback(offlineOnly = true) },
                    label = { Text("أوفلاين") },
                    modifier = Modifier.testTag("live_mode_offline")
                )
            }
            // Which language the recogniser listens for. It is a choice he makes, not something
            // guessed from the audio: a service that mis-hears English as Arabic otherwise hands
            // the model the wrong language, and the reply follows the wrong language.
            Spacer(Modifier.height(8.dp))
            val callSettings by container.settings.settings.collectAsStateWithLifecycle()
            val listenLanguage = runCatching {
                com.soultechnologies.soulmindx.core.AppLanguage.valueOf(callSettings.recognitionLanguage)
            }.getOrNull() ?: callSettings.language
            val languageScope = androidx.compose.runtime.rememberCoroutineScope()
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("لغة السماع", style = MaterialTheme.typography.labelMedium)
                FilterChip(
                    selected = listenLanguage == com.soultechnologies.soulmindx.core.AppLanguage.ARABIC,
                    onClick = {
                        languageScope.launch {
                            container.settings.updateRecognitionLanguage(
                                com.soultechnologies.soulmindx.core.AppLanguage.ARABIC
                            )
                        }
                        controller.reloadLanguage()
                    },
                    label = { Text("عربي") },
                    modifier = Modifier.testTag("live_lang_ar")
                )
                FilterChip(
                    selected = listenLanguage == com.soultechnologies.soulmindx.core.AppLanguage.ENGLISH,
                    onClick = {
                        languageScope.launch {
                            container.settings.updateRecognitionLanguage(
                                com.soultechnologies.soulmindx.core.AppLanguage.ENGLISH
                            )
                        }
                        controller.reloadLanguage()
                    },
                    label = { Text("إنجليزي") },
                    modifier = Modifier.testTag("live_lang_en")
                )
            }
            // The typing field sits above every notice, not below them: on a phone whose speech
            // service refuses, a field he has to scroll to find is a dead end, and he went
            // looking for the keyboard and could not find it.
            Spacer(Modifier.height(10.dp))
            var typed by remember { mutableStateOf("") }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("اكتب بدل ما تتكلم", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = typed,
                            onValueChange = { typed = it },
                            modifier = Modifier.weight(1f).testTag("live_typed"),
                            placeholder = { Text("رسالتك هنا") },
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    controller.sendTyped(typed)
                                    typed = ""
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                }
                            )
                        )
                        Button(
                            onClick = {
                                controller.sendTyped(typed)
                                typed = ""
                                focusManager.clearFocus()
                                keyboard?.hide()
                            },
                            modifier = Modifier.testTag("live_typed_send")
                        ) { Text("ابعت") }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching { systemVoice.launch(VoiceFallback.systemVoiceIntent()) }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("live_system_voice")
                    ) { Text("اتكلم بإدخال الصوت في أندرويد") }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (android.os.Build.VERSION.SDK_INT < 31 && mode != "offline") {
                NoticeCard(
                    title = "التعرف أوفلاين مش متاح على أندرويد ${android.os.Build.VERSION.RELEASE}",
                    body = "التعرف على الكلام أوفلاين محتاج أندرويد 12 أو أحدث، فالخيار ده مقفول على " +
                        "الموبايل ده. مسار صوت الموبايل والمكالمة المباشرة شغالين."
                )
                Spacer(Modifier.height(8.dp))
            }
            NoticeCard(
                title = "المكالمة بتقف لو خرجت من التطبيق",
                body = "المكالمة شغالة جوه التطبيق بس. لو رجعت للشاشة الرئيسية أو قفلت الشاشة، " +
                    "الصوت بيقف والاتصال بيتقفل."
            )
            Spacer(Modifier.height(8.dp))
            if (mode == "offline") {
                NoticeCard(
                    title = "التعرف على الكلام أوفلاين",
                    body = "بيستخدم نموذج التعرف على الكلام اللي على الموبايل، من غير نت. " +
                        "لو الموبايل مفيهوش عربي أوفلاين متحمّل، أو مش بيدعمه، الكلام مش هيتفهم " +
                        "وهتلاقي رسالة خطأ هنا بدل ما يفضل ساكت. جرّب مسار صوت الموبايل في الحالة دي."
                )
                Spacer(Modifier.height(8.dp))
            }
            if (mode == "fallback") {
                NoticeCard(
                    title = "المسار البديل شغال",
                    body = "الموبايل بيسمعك بالتعرف على الكلام، والموديل العادي بيرد، والرد بيتقرا بصوتك " +
                        "المختار. مش محتاج اتصال مباشر بجوجل، بس مش زي المكالمة: بتتكلم وهو بيرد بعدها."
                )
                Spacer(Modifier.height(8.dp))
            }
            if (state == LiveSession.State.FAILED && mode == "live") {
                NoticeCard(
                    title = "المكالمة المباشرة مش شغالة",
                    body = detail.ifBlank { "الاتصال بجوجل فشل." } +
                        " تقدر تكمل بالمسار البديل: الموبايل يسمعك والموديل يرد بصوت."
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { controller.useFallback() },
                    modifier = Modifier.testTag("live_use_fallback")
                ) { Text("كمّل بصوت الموبايل") }
                Spacer(Modifier.height(8.dp))
            }
            if (!hasKey && mode == "live") {
                NoticeCard(
                    title = "المكالمة شغالة على موديلك",
                    body = "المكالمة المباشرة (الصوت الحي) محتاجة مفتاح Gemini. من غيره المكالمة " +
                        "بتشتغل بالتعرف على الكلام والصوت المختار على الموديل اللي انت مختاره، " +
                        "فلو الموديل المحلي متحمّل هترد عليك من الموبايل."
                )
            } else if (!permissionGranted) {
                NoticeCard(
                    title = "محتاج إذن الميكروفون",
                    body = if (permanentDenial) {
                        "الإذن مرفوض نهائي، فأندرويد مش هيسأل تاني. افتح إعدادات التطبيق واسمح " +
                            "بالميكروفون من هناك، وبعدها ارجع واضغط جرّب تاني."
                    } else {
                        "من غير إذن الميكروفون مفيش صوت داخل. لما تسمح، المكالمة هتبدأ لوحدها."
                    }
                )
                Spacer(Modifier.height(8.dp))
                if (permanentDenial) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.fromParts("package", context.packageName, null)
                                    )
                                )
                            }
                        },
                        modifier = Modifier.testTag("live_open_settings")
                    ) { Text("افتح إعدادات التطبيق") }
                } else {
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }) {
                        Text("اسمح بالميكروفون")
                    }
                }
            }
            if (stopped.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                NoticeCard(title = "السماع واقف", body = stopped)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { controller.retry() },
                    modifier = Modifier.testTag("live_retry")
                ) { Text("جرّب تاني") }
            }

            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { if (muted) 0f else level },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
            )
            Spacer(Modifier.height(14.dp))

            TranscriptCard(
                heard = heard,
                said = said,
                state = state
            )

            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { controller.toggleMute() },
                    modifier = Modifier.testTag("live_mute")
                ) {
                    Icon(
                        if (muted) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(if (muted) "شغّل الميك" else "اكتم")
                }
                Button(
                    onClick = { controller.stop(); onClose() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.testTag("live_end")
                ) {
                    Icon(Icons.Default.CallEnd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("اقفل")
                }
            }

            Spacer(Modifier.height(18.dp))
            PriceCard()
        }
    }
}

@Composable
private fun TranscriptCard(heard: String, said: String, state: LiveSession.State) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text("سمعت", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                heard.ifBlank { "لسه مسمعتش حاجة" },
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            Text("بيرد", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                said.ifBlank {
                    if (state == LiveSession.State.READY) "مستني رد" else "مفيش رد لسه"
                },
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun PriceCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text("التكلفة والخصوصية", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            Text(
                "الصوت بيتبعت لجوجل، والرد بيرجع صوت في نفس اللحظة.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "السعر من جوجل: 0.005 دولار لكل دقيقة صوت داخل + 0.018 دولار لكل دقيقة صوت خارج، " +
                    "يعني حوالي 1.40 دولار في الساعة لو الكلام متبادل. بيتحسب على مفتاح Gemini بتاعك.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "لو مفتاحك على الطبقة المجانية، جوجل بتستخدم الصوت عشان تحسّن منتجاتها. " +
                    "الطبقة المدفوعة مش بتستخدمه كده.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "جوجل بتقفل الجلسة بعد حوالي 15 دقيقة لو الذاكرة مش مضغوطة؛ التطبيق بيوصّل تاني " +
                    "بنفس المحادثة بدل ما يقفل.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun NoticeCard(title: String, body: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

/**
 * Holds the socket and the audio, and pushes every change onto flows the screen watches, so a
 * callback on the network thread never touches Compose state directly.
 */
class LiveCallController(
    private val container: AppContainer,
    /** The Activity the call screen lives in: the recogniser needs an Activity context. */
    private val activityContext: android.content.Context
) : LiveSession.Listener {

    /** The active persona's own prompt, filled in by the screen before the call starts. */
    @Volatile
    var personaPrompt: String = ""

    val state = MutableStateFlow(LiveSession.State.CONNECTING)
    val detail = MutableStateFlow("")
    val heard = MutableStateFlow("")
    val said = MutableStateFlow("")
    val level = MutableStateFlow(0f)
    val muted = MutableStateFlow(false)
    val seconds = MutableStateFlow(0)
    val mode = MutableStateFlow("live")
    /** Why listening stopped for good, so the screen can say it and offer a retry. */
    val stopped = MutableStateFlow("")
    /** The screen sets this: drop the keyboard and the caret before the microphone opens. */
    var beforeListen: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var session: LiveSession? = null
    private var audio: LiveAudio? = null
    private var fallback: VoiceFallback? = null
    private var started = false
    private var captureStarted = false

    /** Bumped for every session, so callbacks from a session that is gone are ignored. */
    @Volatile
    private var generation = 0
    private var ticker: Thread? = null

    @Volatile
    private var running = false

    /** Set when the speaker could not open, so the next state update does not wipe the reason. */
    private var audioUnavailableNote = ""

    /** Switch to the recogniser plus phone voice path, which needs no live socket. */
    /** His tap after the recogniser or the socket gave up. */
    fun retry() {
        stopped.value = ""
        if (mode.value == "live") {
            started = false
            start()
        } else {
            state.value = LiveSession.State.READY
            detail.value = "بحاول أسمع تاني…"
            fallback?.retry()
        }
    }

    fun useFallback(offlineOnly: Boolean = false) {
        generation++
        runCatching { session?.close() }
        session = null
        runCatching { audio?.stop() }
        audio = null
        mode.value = if (offlineOnly) "offline" else "fallback"
        stopped.value = ""
        state.value = LiveSession.State.READY
        detail.value = "المسار البديل: تعرف على الكلام + الصوت المختار"
        said.value = ""
        val layer = VoiceFallback(
            // The Activity's context, not the application's: a recogniser created with the
            // application context binds the service and then answers every start with
            // ERROR_CLIENT, which is exactly the failure he hit while Google's own voice input
            // works on the same phone.
            context = activityContext,
            container = container,
            offlineOnly = offlineOnly,
            onHeard = { text -> heard.value = text },
            onReply = { text -> said.value = text },
            onState = { text -> detail.value = text },
            onError = { text -> detail.value = text },
            onStopped = { reason ->
                stopped.value = reason
                state.value = LiveSession.State.FAILED
                detail.value = reason
            },
            onBeforeListen = { beforeListen?.invoke() }
        )
        fallback = layer
        // The timer belongs to the call, not to the socket: on his phone the call runs on the
        // fallback path, and the counter sat at 00:00 for the whole conversation.
        running = true
        startTicker()
        layer.start()
    }

    /** The listening language changed on screen: the next listen asks for the new one. */
    fun reloadLanguage() {
        fallback?.reloadLanguage()
    }

    /** A typed turn, for a phone whose speech service will not listen. */
    fun sendTyped(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        stopped.value = ""
        val layer = fallback
        if (layer != null) {
            layer.submitTyped(clean)
        } else {
            // The live socket has no typed turn, so this uses the recogniser-free path instead:
            // same model, same voice, just no microphone.
            useFallback(offlineOnly = false)
            fallback?.submitTyped(clean)
        }
    }

    /** Back to the live path. */
    fun useLive() {
        fallback?.stop()
        fallback = null
        mode.value = "live"
        said.value = ""
        state.value = LiveSession.State.CONNECTING
        detail.value = ""
        started = false
        start()
    }

    /**
     * What the call is told to be: his language, his active persona, then the short-reply rule.
     * It used to be one fixed Arabic sentence, which made the language control a lie on the call
     * screen and ignored the persona he made active.
     */
    private fun callInstructions(): String {
        val settings = container.settings.settings.value
        val language = if (settings.languageMode == com.soultechnologies.soulmindx.core.LanguageMode.AUTO &&
            settings.detectedLanguage.isNotBlank()
        ) {
            runCatching {
                com.soultechnologies.soulmindx.core.AppLanguage.valueOf(settings.detectedLanguage)
            }.getOrDefault(settings.language)
        } else {
            settings.language
        }
        val persona = personaPrompt
        val languageRule = when (language) {
            com.soultechnologies.soulmindx.core.AppLanguage.ARABIC ->
                "اتكلم بالعامية المصرية بس وممنوع الفصحى خالص."
            com.soultechnologies.soulmindx.core.AppLanguage.ENGLISH ->
                "Speak English only. Do not answer in Arabic."
        }
        return buildString {
            appendLine("انت سول مايند، مساعد أحمد عادل من Soul Technologies.")
            appendLine(languageRule)
            appendLine("ردودك قصيرة، ولو مش متأكد من حاجة قول إنك مش متأكد.")
            if (persona.isNotBlank()) appendLine("الشخصية: $persona")
        }.trim()
    }

    fun start() {
        if (started) return
        started = true
        val key = container.keyVault.getApiKey(ProviderKind.GEMINI)
        if (key.isBlank()) {
            // The live socket is a Gemini feature, but the call is not. Without a Gemini key the
            // call runs on the provider he actually selected - his on-device model included -
            // through the recogniser and voice path, instead of dead-ending on a key he does not use.
            started = false
            useFallback(offlineOnly = false)
            detail.value = "مفيش مفتاح Gemini، فالمكالمة شغالة على ${container.settings.settings.value.activeProviderKind.displayName} " +
                "بالتعرف على الكلام والصوت المختار"
            return
        }
        val audioLayer = LiveAudio(
            onChunk = { chunk -> if (!muted.value) session?.sendAudio(chunk) },
            onLevel = { value -> level.value = value }
        )
        audio = audioLayer
        if (!audioLayer.startPlayback()) {
            audioUnavailableNote = "السماعة مش متاحة، الرد مش هيبان مسموع"
            detail.value = audioUnavailableNote
        } else {
            audioUnavailableNote = ""
        }
        // Capture opens when Google has accepted the session, not before: audio sent into a
        // socket that is not ready is dropped, and the first words of the call went missing.
        captureStarted = false
        val myGeneration = ++generation
        val live = LiveSession(
            apiKey = key,
            voiceName = "Aoede",
            instructions = callInstructions(),
            // A closed session reports CLOSED through its listener; without this the phone-voice
            // path would be told the call closed the moment he switched to it.
            listener = object : LiveSession.Listener by this {
                override fun onState(state: LiveSession.State, detail: String) {
                    if (myGeneration != generation) return
                    this@LiveCallController.onState(state, detail)
                }
            }
        )
        session = live
        running = true
        live.connect()
        startTicker()
    }

    fun stop() {
        running = false
        fallback?.stop()
        fallback = null
        runCatching { session?.close() }
        session = null
        runCatching { audio?.stop() }
        audio = null
        started = false
        state.value = LiveSession.State.CLOSED
        audioUnavailableNote = ""
        detail.value = "المكالمة اتقفلت"
        level.value = 0f
    }

    fun toggleMute() {
        muted.value = !muted.value
        if (muted.value) level.value = 0f
    }

    private fun startTicker() {
        // A second "try again" used to leave two tickers running, so the timer ran at double speed.
        ticker?.interrupt()
        ticker = Thread {
            while (running) {
                try {
                    Thread.sleep(1000)
                } catch (stopped: InterruptedException) {
                    return@Thread
                }
                if (running) main.post { seconds.value = seconds.value + 1 }
            }
        }.also { it.start() }
    }

    override fun onState(state: LiveSession.State, detail: String) {
        main.post {
            this.state.value = state
            if (audioUnavailableNote.isEmpty()) this.detail.value = detail
            if (state != LiveSession.State.READY && captureStarted) {
                // The socket is gone or failed: close the microphone instead of leaving it open.
                captureStarted = false
                runCatching { audio?.stopCapture() }
            }
            if (state == LiveSession.State.READY && !captureStarted) {
                captureStarted = true
                val layer = audio
                if (layer != null && !layer.startCapture()) {
                    this.state.value = LiveSession.State.FAILED
                    this.detail.value =
                        "الميكروفون مش راضي يفتح. اقفل أي تطبيق تاني بيستخدمه، واتأكد إن إذن " +
                            "الميكروفون ممنوح، وجرّب تاني."
                    stopped.value = this.detail.value
                }
            }
        }
    }

    override fun onInputTranscript(text: String) {
        main.post { heard.value = (heard.value + text).takeLast(600) }
    }

    override fun onOutputTranscript(text: String) {
        main.post { said.value = (said.value + text).takeLast(600) }
    }

    override fun onAudio(pcm16: ByteArray) {
        audio?.play(pcm16)
    }

    override fun onTurnComplete() = Unit

    override fun onInterrupted() {
        audio?.flushPlayback()
        main.post { said.value = "" }
    }
}
