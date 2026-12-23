package com.soultechnologies.soulmindx
import com.soultechnologies.soulmindx.ui.i18n.tf

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.ui.screens.AppLockScreen
import com.soultechnologies.soulmindx.ui.screens.ConversationScreen
import com.soultechnologies.soulmindx.ui.screens.LiveCallScreen
import com.soultechnologies.soulmindx.ui.screens.SettingsScreen
import com.soultechnologies.soulmindx.ui.screens.WorkspaceScreen
import com.soultechnologies.soulmindx.ui.screens.integrations.ToolsHubScreen
import com.soultechnologies.soulmindx.ui.theme.SoulMindXTheme
import com.soultechnologies.soulmindx.ui.viewmodel.ConversationViewModel
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel
import com.soultechnologies.soulmindx.ui.viewmodel.SettingsViewModel
import com.soultechnologies.soulmindx.ui.viewmodel.WorkspaceViewModel
import kotlinx.coroutines.launch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.soultechnologies.soulmindx.core.AppLanguage
import com.soultechnologies.soulmindx.ui.i18n.Lang
import com.soultechnologies.soulmindx.ui.i18n.t

private enum class AppDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    CODE("Code", Icons.Filled.Terminal, Icons.Outlined.Terminal, "nav_code"),
    CHAT("Chat", Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "nav_chat"),
    FILES("Files", Icons.Filled.FolderOpen, Icons.Outlined.FolderOpen, "nav_files"),
    TOOLS("Tools", Icons.Filled.Build, Icons.Outlined.Build, "nav_tools"),
    SETTINGS("Settings", Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
}

class MainActivity : ComponentActivity() {
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == com.soultechnologies.soulmindx.security.AppLockGate.REQUEST_UNLOCK) {
            com.soultechnologies.soulmindx.security.UnlockBus.result.value = resultCode == RESULT_OK
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Deliberately NOT edge to edge: with the window drawing under the system bars Android
        // stops resizing it for the keyboard, and the ime inset that Compose would use to
        // compensate does not exist before Android 11. That is why the message box was hidden
        // behind the keyboard on Android 10. The theme's transparent bars still look the same.
        val container = (application as SoulMindXApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            // The proof run photographs the Arabic interface without changing his saved setting.
            val proofLanguage = intent.getStringExtra("app_language")
                ?.let { name -> runCatching { AppLanguage.valueOf(name) }.getOrNull() }
            val language = proofLanguage ?: settings.language
            SoulMindXTheme(themeMode = settings.themeMode, palette = settings.palette) {
                // Arabic is a right to left language, so the whole tree flips with it.
                Lang.current = language
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (language == AppLanguage.ARABIC) {
                        LayoutDirection.Rtl
                    } else {
                        LayoutDirection.Ltr
                    }
                ) {
                    SoulMindXRoot(
                        container = container,
                        // A caller can open straight on a Settings tab (used by the proof run to
                        // photograph About); without it the app opens where it always did.
                        initialSettingsTab = intent.getIntExtra("settings_tab", -1),
                        // The proof run opens the Tools hub on the GGUF tab to photograph the
                        // on-device self-test card.
                        initialToolsTab = intent.getIntExtra("integrations_tab", -1),
                        // The proof run photographs each top level screen on its own, so a
                        // picture of Chat, Files, Tools or Settings is that screen and not
                        // whatever the app happened to open on.
                        initialDestination = intent.getIntExtra("start_tab", -1),
                        // The proof run opens the call screen directly, and can seed the
                        // step-down note so the banner can be photographed without waiting for a
                        // recogniser on the emulator to refuse a language.
                        initialCallOpen = intent.getBooleanExtra("open_call", false),
                        initialCallNote = intent.getStringExtra("call_note").orEmpty(),
                        initialProviderDialog = intent.getStringExtra("provider_dialog")
                            ?.let { name ->
                                runCatching {
                                    com.soultechnologies.soulmindx.core.ProviderKind.valueOf(name)
                                }.getOrNull()
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun SoulMindXRoot(
    container: AppContainer,
    initialSettingsTab: Int = -1,
    initialToolsTab: Int = -1,
    initialDestination: Int = -1,
    initialProviderDialog: com.soultechnologies.soulmindx.core.ProviderKind? = null,
    initialCallOpen: Boolean = false,
    initialCallNote: String = ""
) {
    val lockSettings by container.settings.settings.collectAsStateWithLifecycle()
    val settingsLoaded by container.settings.loaded.collectAsStateWithLifecycle()
    // The lock is decided from the settings that are actually stored, once they have been read.
    // Taking the answer from the cached default opened a locked app on a cold start: the default
    // says "no lock", the stored settings say otherwise, and the gate had already been passed.
    var unlocked by remember { mutableStateOf(false) }
    var lockDecided by remember { mutableStateOf(false) }
    LaunchedEffect(settingsLoaded, lockSettings.appLockEnabled) {
        if (settingsLoaded && !lockDecided) {
            lockDecided = true
            unlocked = !lockSettings.appLockEnabled
        }
    }
    // Leaving the app re-arms the lock, so the prompt is not only a cold-start gate. The answer is
    // read from the stored settings at that moment, not from the flow: a lock switched on a
    // moment before the app went to the background has been written to DataStore but the cached
    // flow has not caught up, and deciding from the stale value left a locked app open.
    val lifecycleOwner = LocalLifecycleOwner.current
    val lockScope = rememberCoroutineScope()
    // True while Android's own credential prompt is on screen. Its return is an unlock, not a
    // fresh start, so it must not arm the gate again.
    var unlocking by remember { mutableStateOf(false) }
    val credentialResult by com.soultechnologies.soulmindx.security.UnlockBus.result
        .collectAsStateWithLifecycle()
    LaunchedEffect(credentialResult) {
        if (credentialResult == true) {
            unlocked = true
            unlocking = false
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // Arm on the way out AND on the way in. The lock can be switched on while the app is
            // already in the background - a setting, an automation, the proof run - and then the
            // only moment that matters is the return to the foreground.
            if ((event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_START) && !unlocking) {
                lockScope.launch {
                    if (container.settings.current().appLockEnabled) {
                        unlocked = false
                    } else if (event == Lifecycle.Event.ON_STOP) {
                        // One more read shortly after: the write may still have been in flight.
                        kotlinx.coroutines.delay(400)
                        if (container.settings.current().appLockEnabled) unlocked = false
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Every tool action waits here until he taps. Nothing runs from a model while this is open.
    val approval by container.toolApproval.pending.collectAsStateWithLifecycle()
    val approvalScope = rememberCoroutineScope()
    approval?.let { request ->
        AlertDialog(
            onDismissRequest = { container.toolApproval.refuse() },
            title = { Text(t("SoulMindX wants to do something")) },
            text = {
                Column {
                    Text(t(request.title), style = MaterialTheme.typography.titleSmall)
                    if (request.target.isNotBlank()) {
                        Text(tf("Target: %s", request.target), style = MaterialTheme.typography.bodySmall)
                    }
                    if (request.argument.isNotBlank()) {
                        Text(tf("Details: %s", request.argument), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        t("Nothing runs until you approve."),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { container.toolApproval.approve() }) { Text(t("Approve")) }
            },
            dismissButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { container.toolApproval.refuse() }) { Text(t("Refuse")) }
                    // A tool that must always ask does not get a "do not ask again" button.
                    if (request.tool !in com.soultechnologies.soulmindx.security.ToolApprovalBroker.ALWAYS_ASK) {
                        TextButton(onClick = {
                            approvalScope.launch { container.toolApproval.approveAlways(request.tool) }
                        }) { Text(t("Do not ask me again about this tool")) }
                    }
                }
            }
        )
    }
    if (!lockDecided) {
        // Nothing is drawn until the stored settings answer the lock question.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {}
        return
    }
    if (!unlocked) {
        AppLockScreen(
            onUnlocked = { unlocked = true },
            onPromptOpened = { unlocking = true }
        )
        return
    }
    val codeVm: ConversationViewModel = viewModel(
        key = "code_vm",
        factory = simpleFactory { ConversationViewModel(container, ConversationKind.CODE) }
    )
    val chatVm: ConversationViewModel = viewModel(
        key = "chat_vm",
        factory = simpleFactory { ConversationViewModel(container, ConversationKind.CHAT) }
    )
    val workspaceVm: WorkspaceViewModel = viewModel(
        factory = simpleFactory { WorkspaceViewModel(container) }
    )
    val settingsVm: SettingsViewModel = viewModel(
        factory = simpleFactory { SettingsViewModel(container) }
    )
    val integrationsVm: IntegrationsViewModel = viewModel(
        factory = simpleFactory { IntegrationsViewModel(container) }
    )

    var liveOpen by remember { mutableStateOf(initialCallOpen) }
    if (liveOpen) {
        LiveCallScreen(
            container = container,
            onClose = { liveOpen = false },
            initialLanguageNote = initialCallNote
        )
        return
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    var current by remember {
        mutableStateOf(
            when {
                initialDestination in 0 until AppDestination.entries.size ->
                    AppDestination.entries[initialDestination]
                initialSettingsTab >= 0 -> AppDestination.SETTINGS
                initialToolsTab >= 0 -> AppDestination.TOOLS
                else -> AppDestination.CHAT
            }
        )
    }
    var settingsTab by remember { mutableIntStateOf(initialSettingsTab.coerceAtLeast(0)) }

    LaunchedEffect(Unit) {
        launch { codeVm.snackbar.collect { snackbarHostState.showSnackbar(it) } }
        launch { chatVm.snackbar.collect { snackbarHostState.showSnackbar(it) } }
        launch { workspaceVm.snackbar.collect { snackbarHostState.showSnackbar(it) } }
        launch { settingsVm.snackbar.collect { snackbarHostState.showSnackbar(it) } }
        launch { integrationsVm.snackbar.collect { snackbarHostState.showSnackbar(it) } }
    }

    val notify: (String) -> Unit = { msg ->
        uiScope.launch { snackbarHostState.showSnackbar(msg) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                        AppDestination.entries.forEach { dest ->
                            val selected = current == dest
                            NavigationBarItem(
                                selected = selected,
                                onClick = { current = dest },
                                icon = {
                                    Icon(
                                        if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = t(dest.label)
                                    )
                                },
                                label = { Text(t(dest.label), maxLines = 1) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        AppDestination.entries.forEach { dest ->
                            val selected = current == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { current = dest },
                                icon = {
                                    Icon(
                                        if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = t(dest.label)
                                    )
                                },
                                label = { Text(dest.label, maxLines = 1) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (current) {
                        AppDestination.CODE -> ConversationScreen(
                            viewModel = codeVm,
                            onOpenSettingsProviders = {
                                settingsTab = 0
                                current = AppDestination.SETTINGS
                            },
                            onHandoffToCode = {},
                            onNotify = notify,
                            onSpeak = { text ->
                                container.speech.speak(text)
                                notify(t("Speaking the reply"))
                            },
                            onOpenLive = { liveOpen = true }
                        )
                        AppDestination.CHAT -> ConversationScreen(
                            viewModel = chatVm,
                            onOpenSettingsProviders = {
                                settingsTab = 0
                                current = AppDestination.SETTINGS
                            },
                            onHandoffToCode = { excerpt ->
                                codeVm.startNewSession()
                                codeVm.prefillPrompt("Continue this plan in code:\n\n$excerpt")
                                current = AppDestination.CODE
                            },
                            onNotify = notify,
                            onSpeak = { text ->
                                container.speech.speak(text)
                                notify(t("Speaking the reply"))
                            },
                            onOpenLive = { liveOpen = true }
                        )
                        AppDestination.FILES -> WorkspaceScreen(
                            viewModel = workspaceVm,
                            onAskCodeAgent = { prompt ->
                                codeVm.prefillPrompt(prompt)
                                current = AppDestination.CODE
                            }
                        )
                        AppDestination.TOOLS -> ToolsHubScreen(
                            integrationsVm = integrationsVm,
                            settingsVm = settingsVm,
                            initialTab = initialToolsTab.coerceAtLeast(0),
                            onRunPrompt = { kind, prompt ->
                                if (kind == ConversationKind.CODE) {
                                    codeVm.prefillPrompt(prompt)
                                    current = AppDestination.CODE
                                } else {
                                    chatVm.prefillPrompt(prompt)
                                    current = AppDestination.CHAT
                                }
                            }
                        )
                        AppDestination.SETTINGS -> SettingsScreen(
                            viewModel = settingsVm,
                            initialTab = settingsTab,
                            // The proof run photographs the provider dialog; nothing else sets this.
                            initialProviderDialog = initialProviderDialog
                        )
                    }
                }
            }
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun <T : ViewModel> simpleFactory(creator: () -> T): ViewModelProvider.Factory =
    object : ViewModelProvider.Factory {
        override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
    }
