package com.soultechnologies.soulmindx.ui.screens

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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.SoulMindXApp
import com.soultechnologies.soulmindx.core.AppLanguage
import com.soultechnologies.soulmindx.core.LanguageMode
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * One place for the three things that decide how the app talks to him.
 *
 * They used to be scattered - the interface language in Appearance, the engines in a voice card
 * beside it, the personas in a tab of their own - which is exactly what made the language feel
 * like it changed by itself. Here the order is the order he thinks in: the language he sets,
 * then who is speaking (the persona), then the voice for each language, then the recogniser.
 * Every block ends with one line saying what will actually happen, and the reason when the
 * phone cannot do what he picked.
 */
@Composable
fun VoicePersonaTab(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val container = (context.applicationContext as? SoulMindXApp)?.container
    val speech = container?.speech
    val settingsRepo = container?.settings
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // Engine and voice lists are read once per screen: they come from the phone, not from a state
    // that changes while he is looking at it.
    val engines = remember(speech) { speech?.installedEngines().orEmpty() }
    val recognisers = remember(speech) { speech?.recogniserServices().orEmpty() }
    var arabicVoices by remember(speech, settings.language) {
        mutableStateOf(speech?.voicesFor(speech.engineForArabic, true).orEmpty())
    }
    var englishVoices by remember(speech, settings.language) {
        mutableStateOf(speech?.voicesFor(speech.engineForEnglish, false).orEmpty())
    }

    var editing by remember { mutableStateOf<com.soultechnologies.soulmindx.data.db.ChatAgentEntity?>(null) }
    var creating by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // ---------- 1. the language he sets ----------
        item {
            Text(t("The language"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.language == AppLanguage.ARABIC,
                    onClick = { scope.launch { settingsRepo?.updateLanguage(AppLanguage.ARABIC) } },
                    label = { Text(t("Arabic")) }
                )
                FilterChip(
                    selected = settings.language == AppLanguage.ENGLISH,
                    onClick = { scope.launch { settingsRepo?.updateLanguage(AppLanguage.ENGLISH) } },
                    label = { Text(t("English")) }
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(t("Follow what I speak"), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        t("Off by default. When it is on, the line under it says what it picked."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = settings.languageMode == LanguageMode.AUTO,
                    onCheckedChange = { on ->
                        scope.launch {
                            settingsRepo?.updateLanguageMode(
                                if (on) LanguageMode.AUTO else LanguageMode.MANUAL
                            )
                            if (!on) settingsRepo?.updateDetectedLanguage(null)
                        }
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                languageStatus(settings.language, settings.languageMode, settings.detectedLanguage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // ---------- 2. the persona ----------
        item {
            Text(t("Who is speaking"), style = MaterialTheme.typography.titleMedium)
            Text(
                t("The active persona is what the model is told to be, and what the call uses."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(t("New persona"))
            }
        }
        items(agents, key = { it.id }) { agent ->
            val active = settings.activeProfileId.ifBlank { agents.firstOrNull()?.id } == agent.id
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (active) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(t(agent.name), style = MaterialTheme.typography.titleMedium)
                        Text(
                            agent.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (active) {
                            Text(
                                t("Active now"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    if (!active) {
                        TextButton(onClick = {
                            scope.launch { settingsRepo?.updateActiveProfile(agent.id) }
                        }) { Text(t("Use")) }
                    }
                    IconButton(onClick = { editing = agent }) {
                        Icon(Icons.Default.Edit, t("Edit"), modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { viewModel.duplicateAgent(agent) }) {
                        Icon(Icons.Default.ContentCopy, t("Duplicate"), modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { viewModel.deleteAgent(agent.id) }) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            t("Delete"),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // ---------- 3. the voice, per language ----------
        item {
            Text(t("The voice"), style = MaterialTheme.typography.titleMedium)
            Text(
                t("One engine and one voice for each language, and how fast it speaks."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            VoiceBlock(
                title = t("Arabic"),
                engines = engines,
                currentEngine = speech?.engineForArabic.orEmpty(),
                voices = arabicVoices,
                currentVoice = speech?.voiceNameForArabic.orEmpty(),
                rate = speech?.rateForArabic ?: 1.0f,
                status = speech?.speakingLine(true).orEmpty(),
                onEngine = { pkg ->
                    speech?.engineForArabic = pkg
                    arabicVoices = speech?.voicesFor(pkg, true).orEmpty()
                    speech?.voiceNameForArabic = ""
                },
                onVoice = { speech?.voiceNameForArabic = it },
                onRate = { speech?.rateForArabic = it }
            )
        }
        item {
            VoiceBlock(
                title = t("English"),
                engines = engines,
                currentEngine = speech?.engineForEnglish.orEmpty(),
                voices = englishVoices,
                currentVoice = speech?.voiceNameForEnglish.orEmpty(),
                rate = speech?.rateForEnglish ?: 1.0f,
                status = speech?.speakingLine(false).orEmpty(),
                onEngine = { pkg ->
                    speech?.engineForEnglish = pkg
                    englishVoices = speech?.voicesFor(pkg, false).orEmpty()
                    speech?.voiceNameForEnglish = ""
                },
                onVoice = { speech?.voiceNameForEnglish = it },
                onRate = { speech?.rateForEnglish = it }
            )
        }

        // ---------- 4. the recogniser ----------
        item {
            Text(t("The recogniser"), style = MaterialTheme.typography.titleMedium)
            Text(
                t("Which service listens on the call, and the language it is asked for."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = speech?.recogniserComponent.isNullOrBlank(),
                    onClick = { speech?.recogniserComponent = "" },
                    label = { Text(t("The phone's default")) }
                )
                recognisers.forEach { (label, component) ->
                    FilterChip(
                        selected = speech?.recogniserComponent == component,
                        onClick = { speech?.recogniserComponent = component },
                        label = { Text(label) }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = settings.recognitionLanguage == AppLanguage.ARABIC.name,
                    onClick = { scope.launch { settingsRepo?.updateRecognitionLanguage(AppLanguage.ARABIC) } },
                    label = { Text(t("Hears Arabic")) }
                )
                FilterChip(
                    selected = settings.recognitionLanguage == AppLanguage.ENGLISH.name,
                    onClick = { scope.launch { settingsRepo?.updateRecognitionLanguage(AppLanguage.ENGLISH) } },
                    label = { Text(t("Hears English")) }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                tf(
                    "Listening with %s",
                    speech?.recogniserComponent?.takeIf { it.isNotBlank() }
                        ?.let { component -> recognisers.firstOrNull { it.second == component }?.first ?: component }
                        ?: t("the phone's default service")
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            if (recognisers.isEmpty()) {
                Text(
                    t("No recognition service is installed, so the call cannot listen on this phone."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    if (creating || editing != null) {
        val existing = editing
        var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
        var persona by remember(existing) { mutableStateOf(existing?.description.orEmpty()) }
        var prompt by remember(existing) { mutableStateOf(existing?.instructions.orEmpty()) }
        AlertDialog(
            onDismissRequest = { creating = false; editing = null },
            title = { Text(if (existing == null) t("New persona") else t("Edit persona")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(t("Name")) }, singleLine = true)
                    OutlinedTextField(persona, { persona = it }, label = { Text(t("Persona")) }, singleLine = true)
                    OutlinedTextField(
                        prompt, { prompt = it },
                        label = { Text(t("The prompt it is given")) },
                        minLines = 4
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (existing == null) {
                            viewModel.createAgent(name, persona, prompt, t("Balanced"), true)
                        } else {
                            viewModel.updateAgent(existing, name, persona, prompt)
                        }
                        creating = false
                        editing = null
                    },
                    enabled = name.isNotBlank()
                ) { Text(t("Save")) }
            },
            dismissButton = {
                TextButton(onClick = { creating = false; editing = null }) { Text(t("Cancel")) }
            }
        )
    }
}

/** One line saying what the language control is doing right now, and why. */
@Composable
private fun languageStatus(language: AppLanguage, mode: LanguageMode, detected: String): String {
    val current = when (language) {
        AppLanguage.ARABIC -> t("Arabic")
        AppLanguage.ENGLISH -> t("English")
    }
    if (mode == LanguageMode.MANUAL) {
        return tf("Everything follows your choice: %s.", current)
    }
    val picked = runCatching { AppLanguage.valueOf(detected) }.getOrNull()
    return if (picked == null) {
        tf("Following what you speak. Everything follows your choice (%s) until it hears otherwise.", current)
    } else {
        val name = when (picked) {
            AppLanguage.ARABIC -> t("Arabic")
            AppLanguage.ENGLISH -> t("English")
        }
        tf("Following what you speak: it last picked %s.", name)
    }
}

/** The engine, the voice inside it, and the pace, for one language. */
@Composable
private fun VoiceBlock(
    title: String,
    engines: List<Pair<String, String>>,
    currentEngine: String,
    voices: List<Pair<String, String>>,
    currentVoice: String,
    rate: Float,
    status: String,
    onEngine: (String) -> Unit,
    onVoice: (String) -> Unit,
    onRate: (Float) -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                t("Engine"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = currentEngine.isBlank(),
                    onClick = { onEngine("") },
                    label = { Text(t("The phone's default")) }
                )
                engines.forEach { (label, pkg) ->
                    FilterChip(
                        selected = currentEngine == pkg,
                        onClick = { onEngine(pkg) },
                        label = { Text(label) }
                    )
                }
            }
            if (voices.isNotEmpty()) {
                Text(
                    t("Voice"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = currentVoice.isBlank(),
                        onClick = { onVoice("") },
                        label = { Text(t("The engine's pick")) }
                    )
                    voices.take(6).forEach { (label, name) ->
                        FilterChip(
                            selected = currentVoice == name,
                            onClick = { onVoice(name) },
                            label = { Text(label) }
                        )
                    }
                }
            }
            Text(
                tf("Speed %s", String.format(Locale.US, "%.1f", rate)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = rate,
                onValueChange = onRate,
                valueRange = 0.5f..2.0f,
                steps = 5
            )
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
