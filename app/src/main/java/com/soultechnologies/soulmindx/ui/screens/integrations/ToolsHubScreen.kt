package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.ui.screens.AutomateScreen
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel
import com.soultechnologies.soulmindx.ui.viewmodel.SettingsViewModel

@Composable
fun ToolsHubScreen(
    integrationsVm: IntegrationsViewModel,
    settingsVm: SettingsViewModel,
    onRunPrompt: (ConversationKind, String) -> Unit,
    modifier: Modifier = Modifier,
    // A caller can open straight on a tab. The proof run uses it to photograph the on-device
    // self-test card, which otherwise needs three taps to reach.
    initialTab: Int = 0
) {
    val tabs = listOf("MCP", "My tools", "Telegram", "SSH/SFTP", "Device", "GGUF", "Automate")
    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, tabs.lastIndex)) }
    val busyLabel by integrationsVm.busyLabel.collectAsStateWithLifecycle()

    Column(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("SoulMindX Tools"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                busyLabel?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                }
            }
            Text(
                t("MCP, Telegram bridge, SSH/SFTP, Shizuku/Root/ADB, local GGUF & automations."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AnimatedVisibility(visible = busyLabel != null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(t(title), maxLines = 1) },
                    icon = {
                        Icon(
                            when (idx) {
                                0 -> Icons.Default.Hub
                                1 -> Icons.Default.Build
                                2 -> Icons.AutoMirrored.Filled.Send
                                3 -> Icons.Default.Cloud
                                4 -> Icons.Default.Security
                                5 -> Icons.Default.Memory
                                else -> Icons.Default.Schedule
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tools_tab_${title.lowercase().replace("/", "_")}")
                )
            }
        }

        when (selectedTab) {
            0 -> McpTab(integrationsVm)
            1 -> UserToolsTab(integrationsVm)
            2 -> TelegramTab(integrationsVm)
            3 -> SshSftpTab(integrationsVm)
            4 -> DeviceShellTab(integrationsVm)
            5 -> LocalGgufTab(integrationsVm)
            else -> AutomateScreen(viewModel = settingsVm, onRunPrompt = onRunPrompt)
        }
    }
}
