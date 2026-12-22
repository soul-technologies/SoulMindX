package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.components.LtrText
import com.soultechnologies.soulmindx.ui.i18n.tf

import com.soultechnologies.soulmindx.ui.i18n.t
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.integrations.ssh.SshAuthType
import com.soultechnologies.soulmindx.integrations.ssh.SshProfile
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

@Composable
fun SshSftpTab(viewModel: IntegrationsViewModel) {
    val profiles by viewModel.sshProfiles.collectAsStateWithLifecycle()
    val output by viewModel.sshOutput.collectAsStateWithLifecycle()
    val sftp by viewModel.sftpState.collectAsStateWithLifecycle()
    val hostKeyPrompt by viewModel.hostKeyPrompt.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showAdd by remember { mutableStateOf(false) }
    var execTarget by remember { mutableStateOf<SshProfile?>(null) }
    var uploadProfile by remember { mutableStateOf<SshProfile?>(null) }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val profile = uploadProfile ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            var name = "upload.bin"
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !c.isNull(idx)) name = c.getString(idx)
                }
            }
            viewModel.uploadSftpFromUri(profile, sftp.currentPath, name, uri, context.contentResolver)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(t("SSH & SFTP Client (JSch)"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        t("Password or Ed25519/RSA private key auth stored encrypted in KeyVault with SHA-256 host key pinning."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { showAdd = true },
                        modifier = Modifier.fillMaxWidth().testTag("add_ssh_profile_button")
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Add SSH / SFTP host"))
                    }
                }
            }
        }

        items(profiles, key = { it.id }) { profile ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                tf("%s@%s:%s • %s", profile.username, profile.host, profile.port, profile.authType.displayLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                if (profile.pinnedHostFingerprintSha256.isNotBlank()) t("Host key pinned (SHA-256)")
                                else t("Host key not pinned yet"),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (profile.pinnedHostFingerprintSha256.isNotBlank()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.tertiary
                            )
                        }
                        IconButton(onClick = { viewModel.deleteSshProfile(profile.id) }) {
                            Icon(Icons.Default.DeleteOutline, t("Delete SSH profile"), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.testSshProfile(profile) }) {
                            Icon(Icons.Default.VerifiedUser, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("Test"))
                        }
                        OutlinedButton(onClick = { execTarget = profile }) {
                            Icon(Icons.Default.Terminal, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("SSH"))
                        }
                        OutlinedButton(onClick = { viewModel.openSftpDirectory(profile) }) {
                            Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("SFTP"))
                        }
                    }
                }
            }
        }

        val activeSftpProfile = profiles.firstOrNull { it.id == sftp.activeProfileId }
        if (activeSftpProfile != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t("SFTP") + ": ${activeSftpProfile.name}", style = MaterialTheme.typography.titleSmall)
                                Text(sftp.currentPath, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            TextButton(onClick = {
                                val parent = sftp.currentPath.substringBeforeLast('/', "/").ifBlank { "/" }
                                viewModel.openSftpDirectory(activeSftpProfile, parent)
                            }) { Text(t("Up")) }
                            IconButton(onClick = {
                                uploadProfile = activeSftpProfile
                                uploadPicker.launch(arrayOf("*/*"))
                            }) {
                                Icon(Icons.Default.CloudUpload, contentDescription = t("Upload file via SFTP"))
                            }
                        }
                        if (sftp.isBusy) {
                            Text(t("Loading directory…"), style = MaterialTheme.typography.bodySmall)
                        } else if (sftp.entries.isEmpty()) {
                            Text(t("(empty folder)"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            items(sftp.entries, key = { it.fullPath }) { entry ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (entry.isDirectory) viewModel.openSftpDirectory(activeSftpProfile, entry.fullPath)
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (entry.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${entry.permissions} • ${if (entry.isDirectory) t("folder") else "${entry.sizeBytes} B"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!entry.isDirectory) {
                            IconButton(onClick = { viewModel.downloadSftpFile(activeSftpProfile, entry) }) {
                                Icon(Icons.Default.Download, contentDescription = t("Download to workspace"))
                            }
                        }
                        IconButton(onClick = { viewModel.deleteSftpEntry(activeSftpProfile, entry) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = t("Delete remote entry"), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        output?.let { out ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(t("Last SSH Output"), style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(4.dp))
                        LtrText(text = out, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var host by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("22") }
        var username by remember { mutableStateOf("") }
        var authType by remember { mutableStateOf(SshAuthType.PASSWORD) }
        var remoteBase by remember { mutableStateOf(".") }
        var password by remember { mutableStateOf("") }
        var privateKey by remember { mutableStateOf("") }
        var passphrase by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(t("Add SSH / SFTP Host")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(t("Profile name")) }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(host, { host = it }, label = { Text(t("Host / IP")) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(port, { port = it }, label = { Text(t("Port")) }, singleLine = true, modifier = Modifier.width(84.dp))
                    }
                    OutlinedTextField(username, { username = it }, label = { Text(t("Username")) }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SshAuthType.entries.forEach { t ->
                            FilterChip(selected = authType == t, onClick = { authType = t }, label = { Text(t.label) })
                        }
                    }
                    if (authType == SshAuthType.PASSWORD) {
                        OutlinedTextField(
                            password,
                            { password = it },
                            label = { Text(t("Password (encrypted)")) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true
                        )
                    } else {
                        OutlinedTextField(
                            privateKey,
                            { privateKey = it },
                            label = { Text(t("Private key PEM (encrypted)")) },
                            minLines = 3
                        )
                        OutlinedTextField(
                            passphrase,
                            { passphrase = it },
                            label = { Text(t("Key passphrase (optional)")) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true
                        )
                    }
                    OutlinedTextField(remoteBase, { remoteBase = it }, label = { Text(t("Initial SFTP path")) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveSshProfile(null, name, host, port, username, authType, remoteBase, password, privateKey, passphrase)
                        showAdd = false
                    },
                    enabled = name.isNotBlank() && host.isNotBlank() && username.isNotBlank()
                ) { Text(t("Save")) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(t("Cancel")) } }
        )
    }

    execTarget?.let { profile ->
        var cmd by remember(profile) { mutableStateOf("uname -a && ls -la") }
        AlertDialog(
            onDismissRequest = { execTarget = null },
            title = { Text(t("Run SSH on") + " " + profile.name) },
            text = {
                OutlinedTextField(
                    value = cmd,
                    onValueChange = { cmd = it },
                    label = { Text(t("Remote command")) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.runSshCommand(profile, cmd)
                    execTarget = null
                }) { Text(t("Run")) }
            },
            dismissButton = { TextButton(onClick = { execTarget = null }) { Text(t("Cancel")) } }
        )
    }

    hostKeyPrompt?.let { prompt ->
        val changed = prompt.previousFingerprint != null
        AlertDialog(
            onDismissRequest = viewModel::dismissHostKeyPrompt,
            title = { Text(if (changed) t("WARNING: Host Key Changed!") else t("Trust SSH Host Key?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (changed) tf("%s:%s presented a DIFFERENT host key. Only pin if you rebuilt or rotated the server.", prompt.host, prompt.port)
                        else tf("First connection to %s:%s. Confirm and pin its SHA-256 fingerprint:", prompt.host, prompt.port),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (changed) {
                        Text(tf("Expected:\n%s", prompt.previousFingerprint), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    }
                    Text(tf("Received:\n%s", prompt.fingerprintSha256), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                Button(onClick = viewModel::trustHostKeyAndClose) {
                    Text(if (changed) t("Replace Pin") else t("Trust & Pin"))
                }
            },
            dismissButton = { TextButton(onClick = viewModel::dismissHostKeyPrompt) { Text(t("Reject")) } }
        )
    }
}
