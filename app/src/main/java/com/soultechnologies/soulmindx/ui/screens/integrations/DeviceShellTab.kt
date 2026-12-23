package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.i18n.iso
import com.soultechnologies.soulmindx.ui.components.LtrText
import com.soultechnologies.soulmindx.ui.i18n.tf

import com.soultechnologies.soulmindx.ui.i18n.t
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.integrations.device.ShellBackend
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

@Composable
fun DeviceShellTab(viewModel: IntegrationsViewModel) {
    val status by viewModel.deviceStatus.collectAsStateWithLifecycle()
    val adb by viewModel.wirelessAdbState.collectAsStateWithLifecycle()
    val history by viewModel.shellHistory.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedBackend by remember { mutableStateOf(ShellBackend.APP_SHELL) }
    var command by remember { mutableStateOf("id && uname -a") }
    var pairingCode by remember { mutableStateOf("") }
    var pairingPort by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    var pendingConfirm by remember { mutableStateOf<Pair<ShellBackend, String>?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(t("Device Runtime Status"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        IconButton(onClick = viewModel::refreshDeviceStatus) {
                            Icon(Icons.Default.Refresh, contentDescription = t("Refresh status"))
                        }
                    }
                    Text(tf("%s • architecture: %s", status.androidVersion, status.deviceAbi), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Shizuku: ${
                            when {
                                status.shizukuServiceBound -> tf("Bound & ready (UID %s)", status.shizukuUid ?: "?")
                                status.shizukuPermissionGranted -> t("Permission granted (tap Bind)")
                                status.shizukuRunning -> t("Running (needs permission)")
                                status.shizukuInstalled -> t("Installed, not started")
                                else -> t("Not installed")
                            }
                        }",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (status.shizukuServiceBound) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        if (status.shizukuServiceBound) {
                            t("Shizuku is bound: the Shizuku backend below runs commands through it.")
                        } else {
                            t("Shizuku needs its own app: install Shizuku from the Play Store, start it through Wireless debugging (Android 11+) or root, then tap Request permission and Bind service. Until then the Shizuku backend refuses instead of pretending.")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        t("Root (su)") + ": " + iso(status.rootBinaryPath ?: t("Not detected")),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (status.rootBinaryPath != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        tf("USB Debugging: %s • Wireless Debugging: %s", if (status.usbDebuggingEnabled) t("ON") else t("OFF"), if (status.wirelessDebuggingEnabled) t("ON") else t("OFF")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = viewModel::requestShizukuPermission) {
                            Text(t("Request Shizuku"))
                        }
                        OutlinedButton(onClick = viewModel::bindShizukuService) {
                            Text(t("Bind Service"))
                        }
                        IconButton(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                        }) {
                            Icon(Icons.Default.Settings, contentDescription = t("Open Developer Options"))
                        }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Devices, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(t("Wireless debugging (on-device ADB)"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            when {
                                adb.connected -> tf("Connected (uid %s)", adb.uid ?: "?")
                                adb.paired -> t("Paired")
                                else -> t("Not paired")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (adb.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        if (status.wirelessDebuggingEnabled) {
                            t("Wireless debugging is on. Open Developer options > Wireless debugging to read the pairing code.")
                        } else {
                            t("Turn on Developer options > Wireless debugging first. This pairs with the phone's own adbd: no PC, no root.")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            pairingCode,
                            { pairingCode = it.filter(Char::isDigit).take(6) },
                            label = { Text(t("Pairing code")) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            pairingPort,
                            { pairingPort = it.filter(Char::isDigit).take(5) },
                            label = { Text(t("Port (opt.)")) },
                            singleLine = true,
                            modifier = Modifier.width(110.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.pairWirelessAdb(pairingCode, pairingPort) },
                        enabled = pairingCode.length == 6,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(t("Pair with the code Android shows"))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            connectPort,
                            { connectPort = it.filter(Char::isDigit).take(5) },
                            label = { Text(t("Connect port (opt.)")) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { viewModel.connectWirelessAdb(connectPort) }, enabled = adb.paired) {
                            Text(t("Connect"))
                        }
                    }
                    adb.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { viewModel.forgetWirelessAdb() }, enabled = adb.paired) {
                            Text(t("Forget pairing"))
                        }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }
                        }) {
                            Text(t("Open Developer options"))
                        }
                    }
                    Text(
                        t("Once connected, the Wireless ADB backend below runs commands through the phone's own adbd as the shell user."),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("Shell Console"), style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ShellBackend.entries.forEach { backend ->
                            FilterChip(
                                selected = selectedBackend == backend,
                                onClick = { selectedBackend = backend },
                                label = { Text(backend.displayLabel) }
                            )
                        }
                    }
                    Text(selectedBackend.displayDescription, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text(t("Shell command")) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (selectedBackend == ShellBackend.APP_SHELL) {
                                viewModel.executeShellCommand(selectedBackend, command)
                            } else {
                                pendingConfirm = selectedBackend to command
                            }
                        },
                        enabled = command.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("run_shell_command_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Run via") + " " + selectedBackend.displayLabel)
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Command History") + " (${history.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::clearShellHistory) { Text(t("Clear")) }
                }
            }
            items(history, key = { it.id }) { rec ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            tf("%s • exit %s • %sms", rec.backend.displayLabel, rec.exitCode, rec.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (rec.exitCode == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        LtrText(text = "$ ${rec.command}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.height(4.dp))
                        LtrText(text = rec.output, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    pendingConfirm?.let { (backend, cmd) ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text(tf("Confirm %s Command", backend.displayLabel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        t("Privileged commands run outside the app sandbox. Only execute commands you trust:"),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(cmd, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.executeShellCommand(backend, cmd)
                    pendingConfirm = null
                }) { Text(t("Execute")) }
            },
            dismissButton = { TextButton(onClick = { pendingConfirm = null }) { Text(t("Cancel")) } }
        )
    }
}
