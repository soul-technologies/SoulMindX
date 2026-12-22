package com.soultechnologies.soulmindx.reminder
import com.soultechnologies.soulmindx.ui.i18n.t

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.SoulMindXApp
import com.soultechnologies.soulmindx.ui.theme.SoulMindXTheme

/**
 * A reminder that arrives like a call.
 *
 * It shows over the lock screen and turns the screen on, so a reminder he set for 6am is in
 * front of him without unlocking. "رد" speaks the reminder through the voice he picked; "اقفل"
 * ends it. Either way the notification goes away, because this screen has his attention.
 */
class ReminderCallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val container = (application as SoulMindXApp).container
        val reminderId = intent.getStringExtra(ReminderReceiver.EXTRA_ID).orEmpty()
        val answerOnOpen = intent.getBooleanExtra(EXTRA_ANSWER, false)
        val reminder = container.reminders.find(reminderId)
        if (reminder == null) {
            finish()
            return
        }
        // The screen is in front of him now, so the ringtone has done its job.
        ReminderNotifier.dismiss(this, reminder.id)
        container.reminders.markDelivered(reminder.id)

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            // Set here as well as in the Application: a call opened by the alarm can draw before
            // the app-level collector has read the stored language, and the screen flashed Arabic.
            com.soultechnologies.soulmindx.ui.i18n.Lang.current = settings.language
            SoulMindXTheme(themeMode = settings.themeMode, palette = settings.palette) {
                var answered by remember { mutableStateOf(false) }
                var note by remember { mutableStateOf("") }
                val answer: () -> Unit = {
                    if (!answered) {
                        answered = true
                        container.speech.speak(reminder.title)
                        val why = container.speech.lastNote
                        note = why.ifBlank { t("SoulMindX is reading the reminder now") }
                    }
                }
                LaunchedEffect(Unit) {
                    if (answerOnOpen) answer()
                }
                ReminderCallScreen(
                    title = reminder.title,
                    timeLabel = reminder.timeLabel(),
                    answered = answered,
                    note = note,
                    onAnswer = answer,
                    onSnooze = {
                        // Hanging up must not lose it: the same reminder comes back in ten
                        // minutes, with the shape he chose, and the alarm is re-armed.
                        val again = container.reminders.add(
                            reminder.title,
                            System.currentTimeMillis() + 10 * 60_000L,
                            reminder.mode
                        )
                        container.reminderScheduler.schedule(again)
                        finish()
                    },
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onDestroy() {
        runCatching { (application as SoulMindXApp).container.speech.stop() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ANSWER = "answer"
    }
}

@Composable
private fun ReminderCallScreen(
    title: String,
    timeLabel: String,
    answered: Boolean,
    note: String,
    onAnswer: () -> Unit,
    onSnooze: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 28.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = t("SoulMindX · reminder call"),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.Call,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
            Spacer(Modifier.height(18.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (answered) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            if (!answered) {
                Button(
                    onClick = onAnswer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                ) {
                    Icon(Icons.Default.Call, contentDescription = null)
                    Spacer(Modifier.size(10.dp))
                    Text(t("Answer"), style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(12.dp))
            }
            OutlinedButton(
                onClick = onSnooze,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text(t("Remind me again in 10 minutes"), style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Icon(Icons.Default.CallEnd, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text(t("End"), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
