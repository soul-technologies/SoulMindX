package com.soultechnologies.soulmindx.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.security.AppLockGate
import com.soultechnologies.soulmindx.security.UnlockBus
import com.soultechnologies.soulmindx.ui.i18n.t

/**
 * The screen in front of the app while the app lock is on. It asks Android for the
 * device's own biometric or credential check; there is no in-app password that could be
 * guessed or forgotten.
 */
@Composable
fun AppLockScreen(onUnlocked: () -> Unit, onPromptOpened: () -> Unit = {}) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val gate = remember(activity) { activity?.let { AppLockGate(it) } }
    var message by remember { mutableStateOf<String?>(null) }
    val credentialResult by UnlockBus.result.collectAsStateWithLifecycle()

    LaunchedEffect(credentialResult) {
        if (credentialResult == true) onUnlocked()
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(t("SoulMindX is locked"), style = MaterialTheme.typography.headlineSmall)
            Text(
                message ?: t("Confirm it is you to open the app."),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp, bottom = 20.dp)
            )
            Button(onClick = {
                UnlockBus.result.value = null
                // Tell the app the device prompt is about to take the foreground, so coming back
                // from it is treated as an unlock and not as a fresh start.
                onPromptOpened()
                gate?.requestUnlock(onUnlocked = onUnlocked, onUnavailable = { message = it })
            }) {
                Text(t("Unlock"))
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
