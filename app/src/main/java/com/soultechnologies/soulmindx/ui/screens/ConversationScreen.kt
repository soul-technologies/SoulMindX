package com.soultechnologies.soulmindx.ui.screens
import com.soultechnologies.soulmindx.ui.i18n.iso
import com.soultechnologies.soulmindx.ui.i18n.tf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.R
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.ui.components.MessageBubble
import com.soultechnologies.soulmindx.ui.components.ThinkingAccordion
import com.soultechnologies.soulmindx.ui.viewmodel.ConversationViewModel
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.core.displayModelName
import com.soultechnologies.soulmindx.core.ProviderKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    viewModel: ConversationViewModel,
    onOpenSettingsProviders: () -> Unit,
    onHandoffToCode: (String) -> Unit,
    onNotify: (String) -> Unit,
    onSpeak: (String) -> Unit = {},
    onOpenLive: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val configured by viewModel.configuredProviders.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val selectedSessionId by viewModel.selectedSessionId.collectAsStateWithLifecycle()
    val selectedAgentId by viewModel.selectedAgentId.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val showArchived by viewModel.showArchived.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()

    var showHistorySheet by remember { mutableStateOf(false) }
    var showPermissionMenu by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val isCode = viewModel.kind == ConversationKind.CODE
    val activeProvider = settings.activeProviderKind
    val needsKey = activeProvider.requiresApiKey && !configured.contains(activeProvider)
    val activeProject = projects.firstOrNull { it.id == settings.activeProjectId }
    val activeSession = sessions.firstOrNull { it.id == selectedSessionId }

    // Keyed on the number of messages, not on the text length: keying it on every delta restarted
    // the scroll animation once per token, which is what made a long answer crawl.
    LaunchedEffect(messages.size, streamState.isStreaming) {
        if (messages.isNotEmpty() || streamState.isStreaming) {
            val target = (messages.size - 1 + if (streamState.isStreaming) 1 else 0).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Top Header Bar
        Surface(tonalElevation = 1.dp, color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isCode) Icons.Default.Terminal else Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeSession?.title ?: if (isCode) "${AppBranding.APP_NAME} Code" else "${AppBranding.APP_NAME} Chat",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(headerModelName(settings.activeModel))
                            if (isCode && activeProject != null) {
                                append(" • ")
                                append(activeProject.name)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isCode) {
                    Box {
                        IconButton(
                            onClick = { showPermissionMenu = true },
                            modifier = Modifier.testTag("permission_mode_button")
                        ) {
                            Icon(
                                Icons.Default.Security,
                                contentDescription = tf("Permission mode: %s", settings.permissionMode.displayLabel),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        DropdownMenu(
                            expanded = showPermissionMenu,
                            onDismissRequest = { showPermissionMenu = false }
                        ) {
                            PermissionMode.entries.forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                if (mode == settings.permissionMode) "✓ ${mode.displayLabel}" else mode.displayLabel,
                                                style = MaterialTheme.typography.labelLarge
                                            )
                                            Text(
                                                mode.displaySummary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.setPermissionMode(mode)
                                        showPermissionMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onOpenLive,
                    modifier = Modifier.testTag("open_live_button")
                ) {
                    Icon(Icons.Default.Call, contentDescription = t("Live call"))
                }
                IconButton(
                    onClick = { showHistorySheet = true },
                    modifier = Modifier.testTag("history_button")
                ) {
                    Icon(Icons.Default.History, contentDescription = t("Conversation history"))
                }
                IconButton(
                    onClick = { viewModel.startNewSession() },
                    modifier = Modifier.testTag("new_chat_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = t("New conversation"))
                }
            }
        }

        // Provider API key banner (never mocks AI responses)
        if (needsKey) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            tf("Connect %s", activeProvider.displayName),
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            t("Add an API key or switch to a local endpoint to stream live replies."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onOpenSettingsProviders,
                        modifier = Modifier.testTag("setup_provider_button")
                    ) {
                        Text(t("Setup"))
                    }
                }
            }
        }

        // Agent picker strip
        if (agents.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(agents, key = { it.id }) { agent ->
                    // On the phone's own model a long mode is minutes of waiting, so the chip
                    // says so before he taps it instead of after.
                    val heavyOnPhone = settings.activeProviderKind == ProviderKind.ON_DEVICE &&
                        agent.instructions.length > 600
                    FilterChip(
                        selected = agent.id == selectedAgentId,
                        onClick = { viewModel.selectAgent(agent.id) },
                        label = {
                            // The chip reads in his language; the English mode name stays visible
                            // in Settings, where the same agent is listed with its description.
                            Text(
                                if (heavyOnPhone) tf("%s · heavy on the phone", t(agent.name)) else t(agent.name),
                                maxLines = 1
                            )
                        },
                        modifier = Modifier.testTag("agent_chip_${agent.id}")
                    )
                }
            }
        }

        // Main transcript or Hero Empty State
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty() && !streamState.isStreaming) {
                ConversationEmptyState(
                    isCode = isCode,
                    activeProjectName = activeProject?.name ?: t("Starter Workspace"),
                    onPickPrompt = { viewModel.updateDraft(it) }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp * settings.chatDensity.spacingMultiplier),
                    modifier = Modifier.fillMaxSize()
                ) {
                    val lastAssistantId = messages.lastOrNull { it.role == MessageRole.ASSISTANT.name }?.id
                    items(messages, key = { it.id }) { msg ->
                        MessageBubble(
                            message = msg,
                            collapseThinkingByDefault = settings.collapseThinkingByDefault,
                            showHandoffToCode = !isCode && msg.role == MessageRole.ASSISTANT.name,
                            isLastAssistant = msg.id == lastAssistantId,
                            onToggleSave = { viewModel.toggleSaveMessage(msg) },
                            onRegenerate = { viewModel.regenerateLast() },
                            onHandoffToCode = { onHandoffToCode(msg.text.take(1600)) },
                            onCopied = { onNotify(t("Copied to clipboard")) },
                            onSpeak = { onSpeak(msg.text) }
                        )
                    }

                    if (streamState.isStreaming && streamState.sessionId == selectedSessionId) {
                        item(key = "streaming_bubble") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.Start
                            ) {
                                // What the on-device engine is doing, instead of a blank wait.
                                if (streamState.status.isNotBlank() && streamState.thinking.isBlank()) {
                                    Text(
                                        text = t(streamState.status),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("engine_stage")
                                    )
                                    Spacer(Modifier.height(6.dp))
                                }
                                if (streamState.thinking.isNotBlank()) {
                                    ThinkingAccordion(
                                        thinking = streamState.thinking,
                                        durationMs = streamState.elapsedMs,
                                        initiallyCollapsed = false
                                    )
                                    Spacer(Modifier.height(6.dp))
                                }
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                                    ),
                                    shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp),
                                    modifier = Modifier.widthIn(max = 560.dp)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            text = streamState.text.ifBlank {
                                                t(streamState.status).ifBlank { t("Generating response…") }
                                            },
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Composer
        val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
        if (suggestions.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(suggestions, key = { it }) { name ->
                    FilterChip(
                        selected = false,
                        onClick = { viewModel.pickSuggestion(name) },
                        label = { Text(name, maxLines = 1) },
                        modifier = Modifier.testTag("suggestion_chip")
                    )
                }
            }
        }
        Surface(
            tonalElevation = 3.dp,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = viewModel::updateDraft,
                    placeholder = {
                        Text(
                            if (isCode) t("Ask about your workspace or paste code…")
                            else t("Ask anything…")
                        )
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("message_composer_input")
                )
                Spacer(Modifier.width(8.dp))
                if (streamState.isStreaming) {
                    IconButton(
                        onClick = { viewModel.stopStreaming() },
                        modifier = Modifier.testTag("stop_stream_button")
                    ) {
                        Icon(
                            Icons.Default.StopCircle,
                            contentDescription = t("Stop generation"),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                } else {
                    IconButton(
                        onClick = { viewModel.sendMessage() },
                        enabled = draft.isNotBlank(),
                        modifier = Modifier.testTag("send_message_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = t("Send message"),
                            tint = if (draft.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        }
    }

    if (showHistorySheet) {
        ModalBottomSheet(onDismissRequest = { showHistorySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (showArchived) t("Archived Conversations") else t("Recent Conversations"),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.toggleShowArchived() }) {
                        Text(if (showArchived) t("Show active") else t("Show archived"))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = viewModel::updateSearch,
                    placeholder = { Text(t("Filter conversations…")) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))

                val filtered = sessions.filter {
                    searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true)
                }
                if (filtered.isEmpty()) {
                    Text(
                        text = if (showArchived) t("No archived conversations.") else t("No saved conversations yet."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.id }) { session ->
                            Surface(
                                color = if (session.id == selectedSessionId)
                                    MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable {
                                        viewModel.selectSession(session.id)
                                        showHistorySheet = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = session.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { viewModel.togglePin(session) }) {
                                        Icon(
                                            if (session.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                            contentDescription = t("Pin"),
                                            tint = if (session.isPinned) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { viewModel.archiveSession(session.id, !session.isArchived) }) {
                                        Icon(
                                            if (session.isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                            contentDescription = if (session.isArchived) t("Restore") else t("Archive"),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { viewModel.deleteSession(session.id) }) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = t("Delete"),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The chat header shows the model by its file name, never by the reference it is stored as. */
private fun headerModelName(raw: String): String = displayModelName(raw).ifBlank { t("No model") }

@Composable
private fun ConversationEmptyState(
    isCode: Boolean,
    activeProjectName: String,
    onPickPrompt: (String) -> Unit
) {
    val suggestions = if (isCode) {
        listOf(
            t("Audit my workspace structure for improvements"),
            t("Write a clean Kotlin coroutine retry helper"),
            t("Explain how Main.kt is structured"),
            t("Suggest unit tests for a Repository class")
        )
    } else {
        listOf(
            t("Summarise this in a few lines"),
            t("Write a short message for me"),
            t("Draft a concise release changelog for v1.0"),
            t("Compare SSE streaming vs WebSockets on Android")
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(MaterialTheme.shapes.large)
            ) {
                Image(
                    painter = painterResource(R.drawable.soulmindx_hero_banner),
                    contentDescription = t("SoulMindX banner"),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            // In Arabic the column sits on the right, so the dark end has to be
                            // there too; a fixed left-to-right gradient put the text on the
                            // transparent side and it disappeared into the picture.
                            Brush.horizontalGradient(
                                if (com.soultechnologies.soulmindx.ui.i18n.Lang.isArabic) {
                                    listOf(Color.Transparent, Color(0x99121215), Color(0xE6121215))
                                } else {
                                    listOf(Color(0xE6121215), Color(0x99121215), Color.Transparent)
                                }
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(20.dp)
                ) {
                    Text(
                        text = AppBranding.APP_NAME,
                        style = MaterialTheme.typography.displaySmall,
                        color = Color(0xFFF2F4F7)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isCode) t("Coding inside ") + iso(activeProjectName)
                        else t("Everyday research, writing & architecture"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFCBD2DF)
                    )
                    // The credit he asked for, under the mark, the way his other app shows it.
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "AHMED ADEL",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFCBD2DF)
                    )
                    Text(
                        text = "Soul Technologies",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xBF9AA3B2)
                    )
                }
            }
        }

        item {
            Text(
                text = t("Quick starts"),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        items(suggestions) { prompt ->
            OutlinedButton(
                onClick = { onPickPrompt(prompt) },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                )
            }
        }

    }
}
