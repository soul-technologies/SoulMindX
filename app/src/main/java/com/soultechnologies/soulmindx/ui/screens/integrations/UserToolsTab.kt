package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.i18n.iso

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

/**
 * His own tools: a name, what it does, the JSON schema of its arguments, and the shell
 * command it runs. Saving one makes it available to the model on the next message, and it
 * still goes through the approval card before anything runs.
 */
@Composable
fun UserToolsTab(viewModel: IntegrationsViewModel) {
    val tools by viewModel.userTools.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<com.soultechnologies.soulmindx.tools.UserTool?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("Add a tool without rebuilding the app"), style = MaterialTheme.typography.titleSmall)
                    Text(
                        t("Write the command the tool runs and use {name} for an argument, for example: echo {text}. ") +
                            t("Every call still waits for your tap before it runs."),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Add, null)
                        Text(t("  Add tool"))
                    }
                }
            }
        }

        if (tools.isEmpty()) {
            item {
                Text(
                    t("No tools of your own yet. The built-in ones are always there."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(tools, key = { it.id }) { tool ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tool.name, style = MaterialTheme.typography.titleSmall)
                        if (tool.description.isNotBlank()) {
                            Text(tool.description, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            tool.commandTemplate,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    TextButton(onClick = { editing = tool }) { Text(t("Edit")) }
                    Switch(
                        checked = tool.enabled,
                        onCheckedChange = { viewModel.setUserToolEnabled(tool.id, it) }
                    )
                    IconButton(onClick = { viewModel.removeUserTool(tool.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = t("Delete") + " " + iso(tool.name))
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddToolDialog(
            existing = null,
            onDismiss = { showAdd = false },
            onSave = { name, description, schema, command ->
                viewModel.saveUserTool(name, description, schema, command)
                showAdd = false
            }
        )
    }

    editing?.let { tool ->
        AddToolDialog(
            existing = tool,
            onDismiss = { editing = null },
            onSave = { name, description, schema, command ->
                viewModel.saveUserTool(name, description, schema, command, existingId = tool.id)
                editing = null
            }
        )
    }
}

@Composable
private fun AddToolDialog(
    existing: com.soultechnologies.soulmindx.tools.UserTool?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var description by remember { mutableStateOf(existing?.description ?: "") }
    var schema by remember {
        mutableStateOf(existing?.parametersJson ?: """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}""")
    }
    var command by remember { mutableStateOf(existing?.commandTemplate ?: "echo {text}") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) t("New tool") else t("Edit") + " " + existing.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(t("Name (lowercase_with_underscores)")) }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text(t("What it does")) }, minLines = 2)
                OutlinedTextField(
                    schema, { schema = it },
                    label = { Text(t("Arguments schema (JSON)")) },
                    minLines = 2,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                OutlinedTextField(
                    command, { command = it },
                    label = { Text(t("Command ({argument} placeholders)")) },
                    minLines = 2,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, description, schema, command) }) { Text(t("Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("Cancel")) } }
    )
}
