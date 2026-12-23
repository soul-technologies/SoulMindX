package com.soultechnologies.soulmindx.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import com.soultechnologies.soulmindx.ui.i18n.t
import android.util.Log

/**
 * The app lock: a real device-authentication prompt in front of the app when the user
 * switches it on. Uses the platform biometric prompt where Android has it (API 28+) and
 * falls back to the device-credential confirmation on older releases, so the switch in
 * Settings is never a no-op.
 */
class AppLockGate(private val activity: Activity) {

    private var cancellation: CancellationSignal? = null

    fun requestUnlock(onUnlocked: () -> Unit, onUnavailable: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val canAuthenticate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val manager = activity.getSystemService(Context.BIOMETRIC_SERVICE)
                    as? android.hardware.biometrics.BiometricManager
                manager?.canAuthenticate() == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
            } else {
                true
            }
            if (canAuthenticate) {
                val signal = CancellationSignal()
                cancellation = signal
                val prompt = BiometricPrompt.Builder(activity)
                    .setTitle(t("Unlock SoulMindX"))
                    .setSubtitle(t("Confirm it is you to open the app"))
                    .setNegativeButton(t("Cancel"), activity.mainExecutor) { _, _ -> }
                    .build()
                prompt.authenticate(
                    signal,
                    activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onUnlocked()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            Log.i("AppLock", "auth error $errorCode")
                        }
                    }
                )
                return
            }
        }
        // No biometrics on this device: fall back to the device credential (PIN, pattern, password).
        val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val intent: Intent? = keyguard?.createConfirmDeviceCredentialIntent(
            t("Unlock SoulMindX"),
            t("Confirm it is you to open the app")
        )
        if (intent == null) {
            onUnavailable(t("No screen lock is set on this phone, so the app lock cannot protect anything. Set a PIN or fingerprint in Android settings."))
        } else {
            activity.startActivityForResult(intent, REQUEST_UNLOCK)
        }
    }

    fun cancel() {
        cancellation?.cancel()
        cancellation = null
    }

    companion object {
        const val REQUEST_UNLOCK = 4711
    }
}
