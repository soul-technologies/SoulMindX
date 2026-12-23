package com.soultechnologies.soulmindx.ui.screens
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.ui.i18n.minutesLabel
import com.soultechnologies.soulmindx.ui.i18n.ar

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.SoulMindXApp
import com.soultechnologies.soulmindx.reminder.Reminder
import com.soultechnologies.soulmindx.reminder.ReminderMode
import com.soultechnologies.soulmindx.reminder.ReminderNotifier

/**
 * Reminders, and the two permissions they depend on.
 *
 * Everything shown here is live: the list is what is actually scheduled, the two state lines
 * are read from Android each time the tab opens, and the buttons open the exact settings page
 * that changes them. A reminder that cannot arrive says why instead of going quiet.
 */
@Composable
fun RemindersTab() {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as SoulMindXApp).container }
    val reminders by container.reminders.reminders.collectAsStateWithLifecycle()

    var defaultMode by remember { mutableStateOf(container.reminders.defaultMode()) }
    var exactAllowed by remember { mutableStateOf(container.reminderScheduler.canScheduleExact()) }
    var fullScreenAllowed by remember { mutableStateOf(ReminderNotifier.canUseFullScreen(context)) }
    var notificationsAllowed by remember { mutableStateOf(notificationsGranted(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notificationsAllowed = granted }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(t("Reminders"), style = MaterialTheme.typography.titleLarge)
                Text(
                    t("A reminder arrives as a normal notification or as a call that covers the screen, and if you tap answer it reads the reminder in your voice."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = {
                exactAllowed = container.reminderScheduler.canScheduleExact()
                fullScreenAllowed = ReminderNotifier.canUseFullScreen(context)
                notificationsAllowed = notificationsGranted(context)
            }) { Text(t("Refresh")) }
        }

        Spacer(Modifier.height(10.dp))

        if (!notificationsAllowed) {
            StateCard(
                title = t("Notifications are off"),
                body = t("Without the notification permission no reminder reaches you at all."),
                action = t("Allow notifications"),
                onAction = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        )
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
        }

        if (!fullScreenAllowed) {
            StateCard(
                title = t("The call will not cover the screen"),
                body = t("Android is blocking the app from opening on the screen. The reminder still rings and arrives, but it may only show as a notification."),
                action = t("Open the setting"),
                onAction = {
                    ReminderNotifier.fullScreenSettingsIntent(context)?.let { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
        }

        if (!exactAllowed) {
            StateCard(
                title = t("Exact alarms are off"),
                body = t("The reminder arrives, but it may be minutes late because Android batches alarms."),
                action = t("Allow exact alarms"),
                onAction = {
                    container.reminderScheduler.exactAlarmSettingsIntent()?.let { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
        }

        Text(t("The default shape of every new reminder"), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReminderMode.entries.forEach { mode ->
                FilterChip(
                    selected = defaultMode == mode,
                    onClick = {
                        defaultMode = mode
                        container.reminders.setDefaultMode(mode)
                    },
                    label = { Text(t(mode.label)) },
                    modifier = Modifier.testTag("reminder_default_" + mode.key)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        val upcoming = reminders.filterNot { it.delivered }.sortedBy { it.triggerAt }
        if (upcoming.isEmpty()) {
            Text(
                // Only sentences the parser is actually tested on: an example it cannot read
                // would be the app promising something it does not do. The parser understands
                // Arabic today, so the English screen says that instead of printing Arabic
                // examples with no explanation.
                (if (com.soultechnologies.soulmindx.ui.i18n.Lang.isArabic) {
                    t("No reminders right now. Say in the chat:")
                } else {
                    t("No reminders right now. Reminders are understood in Arabic today, so say one of these in the chat:")
                }) + "\n" +
                    ar("فكرني بعد ١٠ دقايق بإن أتصل بأمي\n") +
                    ar("فكرني الساعة ٧ بالليل إن أتصل بأمي\n") +
                    ar("ذكرني بكرة الساعة ٥ بالليل إن أروح الجيم"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(upcoming, key = { it.id }) { reminder ->
                    ReminderRow(
                        reminder = reminder,
                        onDelete = {
                            container.reminderScheduler.cancel(reminder.id)
                            container.reminders.remove(reminder.id)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(reminder: Reminder, onDelete: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(reminder.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    reminder.timeLabel() + " · " + t(reminder.mode.label) + t(" · remaining ") +
                        minutesLabel(reminder.minutesLeft()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = t("Delete the reminder"),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun StateCard(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.height(6.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}

private fun notificationsGranted(context: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
