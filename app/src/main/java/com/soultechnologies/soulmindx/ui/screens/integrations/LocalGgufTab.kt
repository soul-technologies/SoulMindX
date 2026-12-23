package com.soultechnologies.soulmindx.ui.screens.integrations
import com.soultechnologies.soulmindx.ui.components.LtrText
import com.soultechnologies.soulmindx.ui.i18n.tf

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.integrations.local.LocalGgufModel
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel
import com.soultechnologies.soulmindx.ui.i18n.t

@Composable
fun LocalGgufTab(viewModel: IntegrationsViewModel) {
    val models by viewModel.localModels.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val availRam = remember { viewModel.availableRamMb() }
    val totalRam = remember { viewModel.totalRamMb() }
    var editing by remember { mutableStateOf<LocalGgufModel?>(null) }
    // Open on arrival: downloading a model is the reason this screen is opened.
    var showCatalog by remember { mutableStateOf(true) }
    val catalog by viewModel.catalogModels.collectAsStateWithLifecycle()
    val catalogInstalled by viewModel.catalogInstalled.collectAsStateWithLifecycle()
    val catalogProgress by viewModel.catalogProgress.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            viewModel.importGguf(uri)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Memory, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(t("GGUF model inspector"), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        tf("Device RAM: %s MB free / %s MB total", availRam, totalRam),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        t("Import a .gguf file to read its real header: architecture, quantization, context length, tensor count, RAM fit and SHA-256. Tap Run on this phone to make it the engine that answers: llama.cpp runs it here, with no server and no key. A model that does not fit this phone is refused before it loads. The command below is only for running it on a computer instead."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = t(
                            "A model is a .gguf file you put on the phone yourself. The app does not download one for you, so the storage and the data stay yours."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = t(
                            "Which models can call tools: Qwen2.5-1.5B-Instruct (Q4_K_M) does. " +
                                "Qwen3 reasoning models such as qwen3-1.7b usually answer in words " +
                                "instead of calling a tool, so pick a Qwen2.5-Instruct file when the " +
                                "app has to act."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("tool_capable_models_note")
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth().testTag("import_gguf_button")
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Import .gguf model"))
                    }
                }
            }
        }

        item {
            // Downloading a model belongs on this screen: he asked for the app to fetch one
            // instead of being told to bring a .gguf file himself.
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Memory, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(t("Download a model"), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        t("Pick a model here and the app downloads it, checks the file against its published checksum, and runs it on the phone. You do not need to bring a .gguf file yourself."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { showCatalog = !showCatalog },
                        modifier = Modifier.testTag("toggle_model_catalog")
                    ) {
                        Text(if (showCatalog) t("Hide the list") else tf("Show %s models", catalog.size))
                    }
                    if (showCatalog) {
                        catalog.forEach { spec ->
                            val sizeMb = spec.downloadBytes / (1024L * 1024L)
                            val fitsRam = availRam <= 0 || spec.minimumRamGiB * 1024L <= availRam
                            val isInstalled = spec.id in catalogInstalled
                            val running = catalogProgress[spec.id]
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                            ) {
                                Text(spec.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    tf("%s MB · needs %s GB of RAM", sizeMb, spec.minimumRamGiB) +
                                        if (fitsRam) "" else " · " + t("more than this phone has free"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (fitsRam) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    spec.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                when {
                                    running != null && running.second > 0 -> {
                                        val fraction = (running.first.toFloat() / running.second.toFloat()).coerceIn(0f, 1f)
                                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                "${(fraction * 100).toInt()}% " + tf("of %s MB", running.second / (1024L * 1024L)),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            TextButton(onClick = { viewModel.cancelCatalogDownload(spec.id) }) {
                                                Text(t("Stop"))
                                            }
                                        }
                                    }
                                    isInstalled -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(onClick = { viewModel.runCatalogModel(spec.id) }) {
                                            Icon(Icons.Default.Memory, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(t("Run on this phone"))
                                        }
                                        OutlinedButton(onClick = { viewModel.removeCatalogModel(spec.id) }) {
                                            Text(t("Remove"))
                                        }
                                    }
                                    else -> Button(onClick = { viewModel.downloadCatalogModel(spec.id) }) {
                                        Text(t("Download"))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { LocalSelfTestCard(viewModel, hasModels = models.isNotEmpty()) }

        if (models.isEmpty()) {
            item {
                Text(
                    t("No GGUF models imported yet."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        } else {
            items(models, key = { it.id }) { model ->
                val estRam = model.estimatedRamMb()
                val fitsRam = availRam <= 0 || estRam <= availRam
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${model.architecture} • ${model.quantizationLabel} • GGUF v${model.ggufVersion} • ${model.fileSizeBytes / (1024 * 1024)} MB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = { viewModel.deleteGgufModel(model.id) }) {
                                Icon(Icons.Default.DeleteOutline, t("Remove GGUF model"), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        Text(
                            t("Tensors") + ": ${model.tensorCount} • " + t("Ctx") + ": ${model.contextLength} • " +
                                t("Est. RAM") + ": ~$estRam MB (${if (fitsRam) t("fits") else t("tight")})",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (fitsRam) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                        )
                        if (model.sha256Hex.isNotBlank()) {
                            LtrText(
                                text = "SHA-256: ${model.sha256Hex.take(24)}…",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                            Text(
                                model.buildLlamaServerCommand(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { viewModel.runModelOnDevice(model) }) {
                                Icon(Icons.Default.Memory, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(t("Run on this phone"))
                            }
                            Button(onClick = { viewModel.activateLocalServerForModel(model) }) {
                                Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(t("Use"))
                            }
                            OutlinedButton(onClick = { viewModel.probeLocalServer(model.serverPort) }) {
                                Text(t("Probe"))
                            }
                            OutlinedButton(onClick = {
                                clipboard.setText(AnnotatedString(model.buildLlamaServerCommand()))
                            }) {
                                Text(t("Copy cmd"))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { editing = model }) { Text(t("Tune Params")) }
                            TextButton(onClick = { viewModel.verifyGgufSha256(model) }) {
                                Icon(Icons.Default.VerifiedUser, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(t("Compute SHA-256"))
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { model ->
        var ctx by remember(model) { mutableStateOf(model.contextLength.toString()) }
        var threads by remember(model) { mutableStateOf(model.threads.toString()) }
        var gpuLayers by remember(model) { mutableStateOf(model.gpuLayers.toString()) }
        var port by remember(model) { mutableStateOf(model.serverPort.toString()) }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(t("Tune") + " " + model.displayName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(ctx, { ctx = it }, label = { Text(t("Context length")) }, singleLine = true)
                    OutlinedTextField(threads, { threads = it }, label = { Text(t("CPU threads")) }, singleLine = true)
                    OutlinedTextField(gpuLayers, { gpuLayers = it }, label = { Text(t("GPU layers (-ngl)")) }, singleLine = true)
                    OutlinedTextField(port, { port = it }, label = { Text(t("Loopback server port")) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateGgufParams(
                        model.copy(
                            contextLength = (ctx.toIntOrNull() ?: model.contextLength).coerceIn(256, 131072),
                            threads = (threads.toIntOrNull() ?: model.threads).coerceIn(1, 32),
                            gpuLayers = (gpuLayers.toIntOrNull() ?: model.gpuLayers).coerceIn(0, 200),
                            serverPort = (port.toIntOrNull() ?: model.serverPort).coerceIn(1024, 65535)
                        )
                    )
                    editing = null
                }) { Text(t("Save")) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(t("Cancel")) } }
        )
    }
}
