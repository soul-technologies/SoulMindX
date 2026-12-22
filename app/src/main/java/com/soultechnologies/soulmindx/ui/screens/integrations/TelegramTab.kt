package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.i18n.iso
import com.soultechnologies.soulmindx.ui.i18n.tf

import com.soultechnologies.soulmindx.ui.i18n.t
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

@Composable
fun TelegramTab(viewModel: IntegrationsViewModel) {
    val cfg by viewModel.telegramConfig.collectAsStateWithLifecycle()
    val state by viewModel.telegramState.collectAsStateWithLifecycle()

    var token by remember { mutableStateOf(viewModel.getTelegramToken()) }
    var allowedChats by remember { mutableStateOf(cfg.allowedChatIdsCsv) }
    var sysPrompt by remember { mutableStateOf(cfg.systemPrompt) }
    var autoReply by remember { mutableStateOf(cfg.autoReplyEnabled) }
    var testChatId by remember { mutableStateOf("") }
    var testText by remember { mutableStateOf("Hello from SoulMindX!") }

    LaunchedEffect(cfg.allowedChatIdsCsv, cfg.systemPrompt, cfg.autoReplyEnabled) {
        if (allowedChats.isBlank()) allowedChats = cfg.allowedChatIdsCsv
        if (sysPrompt.isBlank()) sysPrompt = cfg.systemPrompt
        autoReply = cfg.autoReplyEnabled
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (state.isRunning) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("Telegram Bot Bridge"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        t("Status") + ": " + iso("${state.statusText}${if (cfg.botUsername.isNotBlank() && state.botUsername.isBlank()) " (${cfg.botUsername})" else ""}"),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        t("Forwards authorized messages from Telegram to your active SoulMindX AI provider using encrypted bot tokens."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (state.isRunning) {
                                    viewModel.stopTelegramBridge()
                                } else {
                                    viewModel.saveTelegramConfig(token, allowedChats, sysPrompt, autoReply)
                                    viewModel.startTelegramBridge()
                                }
                            },
                            modifier = Modifier.testTag("telegram_toggle_bridge")
                        ) {
                            Icon(if (state.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.isRunning) t("Stop Bridge") else t("Start Bridge"))
                        }
                        OutlinedButton(onClick = {
                            viewModel.saveTelegramConfig(token, allowedChats, sysPrompt, autoReply)
                            viewModel.verifyTelegramBot(token)
                        }) {
                            Text(t("Verify Token"))
                        }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text(t("BotFather Token (stored encrypted)")) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = allowedChats,
                        onValueChange = { allowedChats = it },
                        label = { Text(t("Allowed Chat IDs (comma-separated, recommended)")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sysPrompt,
                        onValueChange = { sysPrompt = it },
                        label = { Text(t("Bridge System Prompt")) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Auto-reply with active AI provider"), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = autoReply, onCheckedChange = { autoReply = it })
                    }
                    Button(
                        onClick = { viewModel.saveTelegramConfig(token, allowedChats, sysPrompt, autoReply) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Save Telegram Settings")) }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("Send Test Message"), style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = testChatId,
                        onValueChange = { testChatId = it },
                        label = { Text(t("Target numeric Chat ID")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = testText,
                        onValueChange = { testText = it },
                        label = { Text(t("Message text")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { viewModel.sendTelegramTest(testChatId, testText) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Send"))
                    }
                }
            }
        }

        if (state.logs.isNotEmpty()) {
            item { Text(t("Live Activity") + " (${state.logs.size})", style = MaterialTheme.typography.titleMedium) }
            items(state.logs, key = { it.id }) { entry ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            tf("%s • chat %s", t(entry.direction), entry.chatId),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (entry.direction == "BLOCKED" || entry.direction == "ERR") MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(entry.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
                        }
