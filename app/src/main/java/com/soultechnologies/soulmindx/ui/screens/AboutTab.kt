package com.soultechnologies.soulmindx.ui.screens
import com.soultechnologies.soulmindx.ui.i18n.tf

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.soultechnologies.soulmindx.SoulMindXApp
import com.soultechnologies.soulmindx.update.UpdateManager
import kotlinx.coroutines.launch
import com.soultechnologies.soulmindx.ui.i18n.t

private const val AUTHOR_URL = "https://github.com/soul-technologies"
private const val REPO_URL = "https://github.com/soul-technologies/SoulMindX"
private const val LICENSE_URL = "https://github.com/soul-technologies/SoulMindX/blob/main/LICENSE"

/** A project this app is built on or grew out of, named with its role and its home. */
private data class Credit(val name: String, val role: String, val url: String)

private val BUILT_WITH = listOf(
    Credit("llama.cpp", "Runs the GGUF model on the phone itself", "https://github.com/ggml-org/llama.cpp"),
    Credit("Google AI Studio", "The project this app was built out of", "https://aistudio.google.com"),
    Credit("SoulMind", "The earlier app by the same author this one grew from", "https://github.com/soul-technologies/SoulMind"),
    Credit("Kotlin & Jetpack Compose", "Language and interface", "https://kotlinlang.org"),
    Credit("Shizuku", "Elevated shell access without root", "https://github.com/RikkaApps/Shizuku"),
    Credit("OkHttp", "Model downloads", "https://square.github.io/okhttp/"),
    Credit("BoringSSL", "Wireless pairing crypto", "https://boringssl.googlesource.com/boringssl/"),
)

/**
 * About: who made the app, which version is installed, and what it stands on.
 *
 * The credits are not decoration. The local engine is llama.cpp, the project came out of
 * Google AI Studio, and the wireless pairing is BoringSSL; each one is named here with a
 * link rather than left to a licence file nobody opens.
 */
@Composable
fun AboutTab(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull().orEmpty().ifBlank { "?" }
    }
    val open: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(44.dp)
                    )
                    Text("SoulMindX", style = MaterialTheme.typography.titleLarge)
                    Text(t("An AI coding and chat workspace that can run its model on this phone."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = CircleShape) {
                        Text(
                            tf("Version %s", version),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "AHMED ADEL",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Soul Technologies",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                }
            }
        }

        item { SectionLabel(t("Updates")) }
        item { UpdateCard() }

        item { SectionLabel(t("Made by")) }
        item {
            AboutRow(
                title = "soul-technologies",
                subtitle = "github.com/soul-technologies",
                onClick = { open(AUTHOR_URL) }
            )
        }
        item {
            AboutRow(
                title = t("Source"),
                subtitle = "github.com/soul-technologies/SoulMindX",
                onClick = { open(REPO_URL) }
            )
        }
        item {
            AboutRow(
                title = t("License"),
                subtitle = t("Open source, Apache 2.0"),
                onClick = { open(LICENSE_URL) }
            )
        }

        item { SectionLabel(t("Built with")) }
        items(BUILT_WITH.size) { index ->
            val credit = BUILT_WITH[index]
            AboutRow(
                title = credit.name,
                subtitle = t(credit.role),
                onClick = { open(credit.url) }
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
    )
}

@Composable
private fun AboutRow(title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Default.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * In-app updates: check GitHub for a newer release, download it, and hand it to the
 * system installer. Every state the manager reports is shown as it happens, including
 * the one that refuses an APK signed with a different key.
 */
@Composable
private fun UpdateCard() {
    val context = LocalContext.current
    val container = (context.applicationContext as? SoulMindXApp)?.container
    val updates = container?.updates
    val idle = remember { kotlinx.coroutines.flow.MutableStateFlow<UpdateManager.State>(UpdateManager.State.Idle) }
    val state by (updates?.state ?: idle).collectAsState()
    val scope = rememberCoroutineScope()

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                tf("Installed version %s", updates?.installedVersion.orEmpty().ifBlank { "?" }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val status = when (val current = state) {
                is UpdateManager.State.Idle -> t("Check GitHub for a newer release.")
                is UpdateManager.State.Checking -> t("Checking GitHub…")
                is UpdateManager.State.UpToDate -> t("This is the newest release.")
                is UpdateManager.State.Available -> tf("%s is available. %s", current.release.tag, current.release.notes.lineSequence().firstOrNull().orEmpty())
                is UpdateManager.State.Downloading -> tf("Downloading %s: %s%%", current.release.tag, current.percent)
                is UpdateManager.State.Ready -> tf("%s downloaded and its signing key matches.", current.release.tag)
                is UpdateManager.State.Installing -> t("Android's installer is open.")
                is UpdateManager.State.Failed -> current.message
            }
            Text(status, style = MaterialTheme.typography.bodySmall)

            val busy = state is UpdateManager.State.Checking ||
                state is UpdateManager.State.Downloading ||
                state is UpdateManager.State.Installing
            when (val current = state) {
                is UpdateManager.State.Available -> Button(
                    onClick = { scope.launch { updates?.download(current.release) } },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(tf("Download %s", current.release.tag)) }
                is UpdateManager.State.Ready -> Button(
                    onClick = { updates?.install(current.release, current.file) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(tf("Install %s", current.release.tag)) }
                else -> Button(
                    onClick = { scope.launch { updates?.check() } },
                    enabled = !busy && updates != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) t("Working…") else t("Check for updates")) }
            }
        }
    }
}
