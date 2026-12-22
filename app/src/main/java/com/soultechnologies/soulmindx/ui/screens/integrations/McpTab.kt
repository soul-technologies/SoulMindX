package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.components.LtrText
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.integrations.mcp.McpTool
import com.soultechnologies.soulmindx.integrations.mcp.mcpStatusLabel
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

@Composable
fun McpTab(viewModel: IntegrationsViewModel) {
    val servers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val tools by viewModel.mcpTools.collectAsStateWithLifecycle()
    val lastOutput by viewModel.mcpOutput.collectAsStateWithLifecycle()

    var showAdd by remember { mutableStateOf(false) }
    var activeTool by remember { mutableStateOf<McpTool?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(t("MCP Servers (JSON-RPC 2.0 / SSE)"), style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        t("Connect Streamable HTTP MCP endpoints over HTTPS (or localhost/127.0.0.1). Auth tokens are stored encrypted in KeyVault."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { showAdd = true },
                        modifier = Modifier.fillMaxWidth().testTag("add_mcp_server_button")
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Add MCP server"))
                    }
                }
            }
        }

        if (servers.isEmpty()) {
            item {
                Text(
                    t("No MCP servers configured yet."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        } else {
            items(servers, key = { it.id }) { server ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(server.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    server.endpointUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "${mcpStatusLabel(server.lastStatus)}${if (server.lastServerInfo.isNotBlank()) " • ${server.lastServerInfo}" else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (server.lastStatus.startsWith("Connected")) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.deleteMcpServer(server.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = t("Delete MCP server"), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { viewModel.connectMcp(server) }) {
                            Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(t("Connect & discover tools"))
                        }
                    }
                }
            }
        }

        if (tools.isNotEmpty()) {
            item {
                Text(t("Discovered Tools") + " (${tools.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(tools, key = { "${it.serverId}_${it.name}" }) { tool ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tool.name, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
                            Text(
                                "${tool.serverName} • ${tool.description.ifBlank { t("No description") }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { activeTool = tool }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = t("Run MCP tool"), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        lastOutput?.let { out ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t("Last Tool Output"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = viewModel::clearMcpOutput) { Text(t("Clear")) }
                        }
                        Text(out, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("https://") }
        var header by remember { mutableStateOf("Authorization") }
        var bearer by remember { mutableStateOf(true) }
        var token by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(t("Add MCP Server")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(t("Display name")) }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text(t("Endpoint URL")) }, singleLine = true)
                    OutlinedTextField(header, { header = it }, label = { Text(t("Auth header name")) }, singleLine = true)
                    OutlinedTextField(
                        token,
                        { token = it },
                        label = { Text(t("Token / API Key (encrypted)")) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Prefix with Bearer"), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = bearer, onCheckedChange = { bearer = it })
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveMcpServer(name, url, header, bearer, token)
                        showAdd = false
                    },
                    enabled = name.isNotBlank() && url.isNotBlank()
                ) { Text(t("Save")) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(t("Cancel")) } }
        )
    }

    activeTool?.let { tool ->
        var argsJson by remember(tool) { mutableStateOf("{}") }
        AlertDialog(
            onDismissRequest = { activeTool = null },
            title = { Text(t("Run") + " " + tool.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        t("Schema"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LtrText(
                        text = tool.inputSchemaJson.take(260),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = argsJson,
                        onValueChange = { argsJson = it },
                        label = { Text(t("Arguments (JSON object)")) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.callMcpTool(tool, argsJson)
                    activeTool = null
                }) { Text(t("Run")) }
            },
            dismissButton = { TextButton(onClick = { activeTool = null }) { Text(t("Cancel")) } }
        )
    }
}
