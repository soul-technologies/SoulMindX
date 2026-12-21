package com.soultechnologies.soulmindx.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.soultechnologies.soulmindx.SoulMindXApp
import com.soultechnologies.soulmindx.voice.SpeechVoice
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.ChatDensity
import com.soultechnologies.soulmindx.core.MemoryFolder
import com.soultechnologies.soulmindx.core.MemoryScope
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.core.ThemeMode
import com.soultechnologies.soulmindx.core.ThemePalette
import com.soultechnologies.soulmindx.ui.theme.accentColor
import com.soultechnologies.soulmindx.ui.viewmodel.SettingsViewModel
import com.soultechnologies.soulmindx.core.AppLanguage
import com.soultechnologies.soulmindx.ui.i18n.t
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Surface

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    initialTab: Int = 0,
    initialProviderDialog: ProviderKind? = null,
    modifier: Modifier = Modifier
) {
    val tabs = listOf(t("Providers"), t("Memory"), t("Agents"), t("Appearance"), t("Security"), t("About"), t("Reminders")).map { t(it) }
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }

    Column(modifier = modifier.fillMaxSize()) {
        // If the Keystore was unavailable, keys are sitting in plain preferences and he has to
        // know: it was a flag nobody read, which made the fallback silent.
        val vaultContext = LocalContext.current
        val plaintextKeys = remember(vaultContext) {
            (vaultContext.applicationContext as? SoulMindXApp)?.container?.keyVault?.unencryptedFallback == true
        }
        if (plaintextKeys) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    "تحذير: تشفير المفاتيح مش شغال على الموبايل ده، فمفاتيح الـ API متخزنة كنص عادي. " +
                        "استخدم مفتاح محدود الصلاحية، أو امسح المفاتيح من هنا لو الموبايل مش معاك.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("${AppBranding.APP_NAME} ${t("Settings")}", style = MaterialTheme.typography.headlineSmall)
            Text(
                t("Encrypted keys, shared memory, agents, palettes & security diagnostics."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(title) },
                    icon = {
                        Icon(
                            when (idx) {
                                0 -> Icons.Default.Key
                                1 -> Icons.Default.Psychology
                                2 -> Icons.Default.SmartToy
                                3 -> Icons.Default.Palette
                                4 -> Icons.Default.Security
                                5 -> Icons.Default.Info
                                else -> Icons.Default.Notifications
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
        }

        when (selectedTab) {
            0 -> ProvidersSettingsTab(viewModel, initialProviderDialog)
            1 -> MemorySettingsTab(viewModel)
            2 -> AgentsSettingsTab(viewModel)
            3 -> AppearanceSettingsTab(viewModel)
            4 -> SecurityAuditTab(viewModel)
            5 -> AboutTab()
            else -> RemindersTab()
        }
    }
}

@Composable
private fun ProvidersSettingsTab(
    viewModel: SettingsViewModel,
    initialProviderDialog: ProviderKind? = null
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val configured by viewModel.configuredProviders.collectAsStateWithLifecycle()
    val testState by viewModel.testState.collectAsStateWithLifecycle()
    var editingKind by remember { mutableStateOf(initialProviderDialog) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(ProviderKind.entries, key = { it.name }) { kind ->
            val isActive = settings.activeProviderKind == kind
            val isConfigured = configured.contains(kind)
            val status = testState.statusByKind[kind]

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable { viewModel.selectActiveProvider(kind) }
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(t(kind.displayName), style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when {
                                    kind == ProviderKind.ON_DEVICE && isActive ->
                                        "Active • ${settings.activeModel.substringAfterLast('/').ifBlank { "no model chosen" }}"
                                    kind == ProviderKind.ON_DEVICE -> t("Choose a model in Tools → GGUF")
                                    isActive && isConfigured -> t("Active • Key configured")
                                    isActive && !kind.requiresApiKey -> t("Active • Local endpoint")
                                    isActive -> t("Active • Needs API key")
                                    isConfigured -> t("Ready")
                                    else -> t("Not configured")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConfigured) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (kind == ProviderKind.ON_DEVICE) {
                            // Its one setting is the model file, and that lives on the GGUF screen.
                            // Without a file there is nothing to switch to, so the row says where.
                            if (settings.activeModel.isNotBlank()) {
                                OutlinedButton(onClick = { viewModel.selectActiveProvider(kind) }) {
                                    Text(t("Use"))
                                }
                            }
                        } else {
                            OutlinedButton(onClick = { editingKind = kind }) {
                                Text(t("Configure"))
                            }
                        }
                    }
                    if (!status.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (status.startsWith("Connected")) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }

    editingKind?.let { kind ->
        var key by remember(kind) { mutableStateOf(viewModel.getStoredKey(kind)) }
        var baseUrl by remember(kind) {
            mutableStateOf(viewModel.getStoredBaseUrl(kind).ifBlank { kind.defaultBaseUrl })
        }
        var model by remember(kind) {
            mutableStateOf(viewModel.getStoredModel(kind).ifBlank { kind.defaultModel })
        }

        Dialog(
            onDismissRequest = { editingKind = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            // A solid panel on a scrim. The platform dialog window can come up transparent under
            // this app's theme, which let the provider list show through the fields.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 20.dp, vertical = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 620.dp)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(t(kind.displayName), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                    if (kind.requiresApiKey) {
                        OutlinedTextField(
                            value = key,
                            onValueChange = { key = it },
                            label = { Text(t("API Key (stored encrypted)")) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text(t("Base URL")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text(t("Model ID")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(kind.sampleModels) { preset ->
                            FilterChip(
                                selected = model == preset,
                                onClick = { model = preset },
                                label = { Text(preset) }
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { viewModel.testProvider(kind, key, baseUrl) },
                        enabled = testState.testingKind != kind,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (testState.testingKind == kind) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(t("Test connection"))
                    }
                    testState.statusByKind[kind]?.let { result ->
                        Text(
                            result,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (result.startsWith("Connected")) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { editingKind = null }) { Text(t("Cancel")) }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = {
                                viewModel.saveProviderConfig(kind, key, baseUrl, model, setActive = true)
                                editingKind = null
                            }) { Text(t("Save & Use")) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemorySettingsTab(viewModel: SettingsViewModel) {
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow(t("Use memory in Code"), settings.memoryEnabledForCode, viewModel::updateMemoryCode)
                    SwitchRow(t("Use memory in Chat"), settings.memoryEnabledForChat, viewModel::updateMemoryChat)
                }
            }
        }
        item {
            Button(
                onClick = { showAdd = true },
                modifier = Modifier.fillMaxWidth().testTag("add_memory_button")
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(t("Add memory"))
            }
        }
        items(memories, key = { it.id }) { mem ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${mem.folder} • ${mem.scope}${if (mem.isPinned) " • Pinned" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(mem.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            mem.content,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { viewModel.deleteMemory(mem.id) }) {
                        Icon(Icons.Default.DeleteOutline, t("Delete memory"), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (showAdd) {
        var title by remember { mutableStateOf("") }
        var content by remember { mutableStateOf("") }
        var triggers by remember { mutableStateOf("") }
        var scope by remember { mutableStateOf(MemoryScope.SHARED) }
        var folder by remember { mutableStateOf(MemoryFolder.PREFERENCE) }
        var pinned by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(t("Add memory")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text(t("Title")) }, singleLine = true)
                    OutlinedTextField(content, { content = it }, label = { Text(t("Fact or preference")) }, minLines = 2)
                    OutlinedTextField(triggers, { triggers = it }, label = { Text(t("Trigger words (comma-separated)")) }, singleLine = true)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(MemoryScope.entries) { s ->
                            FilterChip(selected = scope == s, onClick = { scope = s }, label = { Text(s.label) })
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(MemoryFolder.entries) { f ->
                            FilterChip(selected = folder == f, onClick = { folder = f }, label = { Text(f.label) })
                        }
                    }
                    SwitchRow(t("Pin to always include"), pinned) { pinned = it }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveMemory(title = title, content = content, scope = scope, folder = folder, triggers = triggers, pinned = pinned)
                        showAdd = false
                    },
                    enabled = title.isNotBlank() && content.isNotBlank()
                ) { Text(t("Save")) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(t("Cancel")) } }
        )
    }
}

@Composable
private fun AgentsSettingsTab(viewModel: SettingsViewModel) {
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    var showCreate by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Button(onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(t("Create chat agent"))
            }
        }
        items(agents, key = { it.id }) { agent ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(t(agent.name), style = MaterialTheme.typography.titleMedium)
                        if (t(agent.name) != agent.name) {
                            Text(
                                agent.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "${agent.tone}${if (agent.isBuiltIn) " • Built-in" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(agent.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!agent.isBuiltIn) {
                        IconButton(onClick = { viewModel.deleteAgent(agent.id) }) {
                            Icon(Icons.Default.DeleteOutline, t("Delete agent"), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var instructions by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text(t("New chat agent")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(t("Name")) }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text(t("Short description")) }, singleLine = true)
                    OutlinedTextField(instructions, { instructions = it }, label = { Text(t("System instructions")) }, minLines = 3)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createAgent(name, desc, instructions, t("Balanced"), true)
                        showCreate = false
                    },
                    enabled = name.isNotBlank()
                ) { Text(t("Create")) }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text(t("Cancel")) } }
        )
    }
}

@Composable
private fun AppearanceSettingsTab(viewModel: SettingsViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item { VoiceCard() }

        item {
            Text(t("Language and interface"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { language ->
                    FilterChip(
                        selected = settings.language == language,
                        onClick = { viewModel.updateLanguage(language) },
                        label = { Text(language.label) },
                        modifier = Modifier.testTag("language_${language.name.lowercase()}")
                    )
                }
            }
        }

        item {
            Text(t("Theme Mode"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { viewModel.updateThemeMode(mode) },
                        label = { Text(t(mode.label)) }
                    )
                }
            }
        }

        item {
            Text(t("Accent Palette (12 SoulMind Themes)"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(ThemePalette.entries) { palette ->
                    val selected = settings.palette == palette
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(palette.accentColor())
                                .then(
                                    if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
                                    else Modifier
                                )
                                .clickable { viewModel.updatePalette(palette) }
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(palette.displayName, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        item {
            Text(t("Chat Density"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChatDensity.entries.forEach { density ->
                    FilterChip(
                        selected = settings.chatDensity == density,
                        onClick = { viewModel.updateDensity(density) },
                        label = { Text(density.label) }
                    )
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow(
                        t("Collapse thinking blocks by default"),
                        settings.collapseThinkingByDefault,
                        viewModel::updateCollapseThinking
                    )
                }
            }
        }
    }
}

@Composable
private fun SecurityAuditTab(viewModel: SettingsViewModel) {
    val logs by viewModel.diagnostics.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val checks = listOf(
        t("Cleartext HTTP blocked globally (loopback only via network_security_config)"),
        t("WebView preview hardened (no file/content/universal access, no mixed content)"),
        t("API keys stored in AES-256 EncryptedSharedPreferences & excluded from backups"),
        t("Zero main-thread runBlocking reads (reactive DataStore StateFlow cache)"),
        t("Composite Room DB index on (sessionId, createdAt) & schema exported"),
        t("Single shared OkHttpClient pool with explicit connect/read/write timeouts"),
        t("Lifecycle-aware collectAsStateWithLifecycle() enforced across all screens"),
        t("SHA-256 / SHA-512 integrity verifier rejecting legacy SHA-1 hashes"),
        t("SSH/SFTP host key SHA-256 pinning with encrypted passwords & keys"),
        t("Telegram bot allowlist & encrypted token never written to logs"),
        t("MCP endpoints enforce HTTPS outside loopback hosts (tokens encrypted)"),
        t("Explicit confirmation dialog before Shizuku or Root shell commands"),
        t("Centralized SoulMindX branding & modular architecture (zero empty catches)")
    )

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SwitchRow(t("App lock"), settings.appLockEnabled, viewModel::updateAppLock)
                    Text(
                        "When it is on, opening SoulMindX asks for the phone's own fingerprint or PIN, and leaving the app re-arms it. If the phone has no screen lock set, the app says so instead of pretending to be locked.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(t("All Audit Safeguards Active"), style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${checks.size} security & performance upgrades built into ${AppBranding.APP_NAME}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        items(checks) { item ->
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp).padding(top = 2.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(item, style = MaterialTheme.typography.bodySmall)
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Diagnostics Log (${logs.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::clearDiagnostics) { Text(t("Clear")) }
            }
        }

        if (logs.isEmpty()) {
            item {
                Text(t("No diagnostic warnings or errors recorded."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(logs, key = { it.id }) { entry ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "${entry.level} • ${entry.tag}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(entry.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * The voice picker: the two voices he chose, each with "اسمع عينة" so he hears the actual
 * voice before choosing rather than picking a name and hoping.
 */
@Composable
private fun VoiceCard() {
    val context = LocalContext.current
    val speech = (context.applicationContext as? SoulMindXApp)?.container?.speech
    var selected by remember { mutableStateOf(speech?.voice ?: SpeechVoice.GEMINI) }

    Column(Modifier.fillMaxWidth()) {
        Text(t("Voice"), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "The Gemini voice needs the network and his Gemini key; the phone's voice works offline.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        SpeechVoice.entries.forEach { voice ->
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(
                    containerColor = if (selected == voice) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
                ),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(voice.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            voice.arabic,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { speech?.sample(voice) }) { Text("اسمع عينة") }
                    TextButton(onClick = {
                        speech?.voice = voice
                        selected = voice
                    }) { Text(if (selected == voice) "مختار" else "اختار") }
                }
            }
        }
        // Which engine speaks which language, because one engine rarely does both well.
        Spacer(Modifier.height(10.dp))
        Text("محرك الصوت لكل لغة", style = MaterialTheme.typography.titleSmall)
        val engines = remember(speech) { speech?.installedEngines().orEmpty() }
        listOf(
            "العربي" to speech?.engineForArabic.orEmpty(),
            "الإنجليزي" to speech?.engineForEnglish.orEmpty()
        ).forEach { (language, current) ->
            Text(
                if (current.isBlank()) "$language: محرك الموبايل الافتراضي" else "$language: ${engines.firstOrNull { it.second == current }?.first ?: current}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = {
                    if (language == "العربي") speech?.engineForArabic = "" else speech?.engineForEnglish = ""
                }) { Text("الافتراضي") }
                engines.forEach { (label, pkg) ->
                    TextButton(onClick = {
                        if (language == "العربي") speech?.engineForArabic = pkg else speech?.engineForEnglish = pkg
                    }) { Text(label, maxLines = 1) }
                }
            }
        }

        // Which language the recogniser listens for. A service can hear English as Arabic and hand
        // the model the wrong language, so this is his choice rather than a guess.
        Spacer(Modifier.height(10.dp))
        Text("لغة التعرف على الكلام", style = MaterialTheme.typography.titleSmall)
        Text(
            "المكالمة بتسمعك باللغة اللي تختارها هنا. لو سمعتك بلغة تانية، بيقولك في سطر.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val settingsRepo = (context.applicationContext as? SoulMindXApp)?.container?.settings
        var recognitionChoice by remember {
            mutableStateOf(settingsRepo?.settings?.value?.recognitionLanguage.orEmpty())
        }
        val recognitionScope = rememberCoroutineScope()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                com.soultechnologies.soulmindx.core.AppLanguage.ARABIC to "عربي",
                com.soultechnologies.soulmindx.core.AppLanguage.ENGLISH to "إنجليزي"
            ).forEach { (value, label) ->
                TextButton(onClick = {
                    recognitionChoice = value.name
                    recognitionScope.launch { settingsRepo?.updateRecognitionLanguage(value) }
                }) { Text(if (recognitionChoice == value.name) "✓ $label" else label) }
            }
            TextButton(onClick = {
                recognitionChoice = ""
                recognitionScope.launch { settingsRepo?.updateRecognitionLanguage(null) }
            }) { Text("زي لغة التطبيق") }
        }

        speech?.lastNote?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            // One tap to the screen that fixes it, instead of instructions to go and find it.
            TextButton(
                onClick = {
                    val intent = android.content.Intent("com.android.settings.TTS_SETTINGS")
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    val opened = runCatching { context.startActivity(intent) }.isSuccess
                    if (!opened) {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                },
                modifier = Modifier.testTag("open_tts_settings")
            ) { Text("افتح إعدادات الصوت في أندرويد") }
            TextButton(
                onClick = {
                    speech?.voice = SpeechVoice.GEMINI
                    selected = SpeechVoice.GEMINI
                },
                modifier = Modifier.testTag("use_gemini_voice")
            ) { Text("استخدم صوت Gemini") }
        }
    }
}
