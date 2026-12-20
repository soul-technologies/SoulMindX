package com.soultechnologies.soulmindx.security

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Carries the result of the device-credential confirmation (the API 26/27 fallback path)
 * back from the activity to the lock screen.
 */
object UnlockBus {
    val result = MutableStateFlow<Boolean?>(null)
}
