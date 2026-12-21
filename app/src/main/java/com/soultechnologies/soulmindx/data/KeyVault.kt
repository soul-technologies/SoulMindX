package com.soultechnologies.soulmindx.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.core.ProviderKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Stores provider API keys in EncryptedSharedPreferences backed by Android Keystore
 * (excluded from cloud backup and device transfer rules). Never logs key values.
 */
class KeyVault(context: Context) {

    /** True when the Keystore was unavailable and keys are sitting in plain preferences. */
    @Volatile
    var unencryptedFallback: Boolean = false
        private set

    private val prefs: SharedPreferences = createEncryptedPrefs(context)
    private val _configuredProviders = MutableStateFlow(computeConfigured())
    val configuredProviders: StateFlow<Set<ProviderKind>> = _configuredProviders.asStateFlow()

    fun getApiKey(kind: ProviderKind): String =
        prefs.getString(keyName(kind), "")?.trim().orEmpty()

    fun setApiKey(kind: ProviderKind, value: String) {
        val trimmed = value.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(keyName(kind)) else putString(keyName(kind), trimmed)
        }.apply()
        _configuredProviders.value = computeConfigured()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        _configuredProviders.value = emptySet()
    }

    fun getBaseUrlOverride(kind: ProviderKind): String =
        prefs.getString("url_${kind.name}", "")?.trim().orEmpty()

    fun setBaseUrlOverride(kind: ProviderKind, value: String) {
        val trimmed = value.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove("url_${kind.name}") else putString("url_${kind.name}", trimmed)
        }.apply()
    }

    fun getModelOverride(kind: ProviderKind): String =
        prefs.getString("model_${kind.name}", "")?.trim().orEmpty()

    fun setModelOverride(kind: ProviderKind, value: String) {
        val trimmed = value.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove("model_${kind.name}") else putString("model_${kind.name}", trimmed)
        }.apply()
    }

    fun hasKey(kind: ProviderKind): Boolean = getApiKey(kind).isNotEmpty()

    fun getSecret(name: String): String =
        prefs.getString("sec_$name", "")?.trim().orEmpty()

    fun setSecret(name: String, value: String) {
        val trimmed = value.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove("sec_$name") else putString("sec_$name", trimmed)
        }.apply()
    }

    fun hasSecret(name: String): Boolean = getSecret(name).isNotEmpty()

    private fun computeConfigured(): Set<ProviderKind> =
        ProviderKind.entries.filter { !it.requiresApiKey || getApiKey(it).isNotEmpty() }.toSet()

    private fun keyName(kind: ProviderKind) = "api_key_${kind.name}"

    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                AppBranding.KEY_VAULT_PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (err: Exception) {
            AppLogger.warn("KeyVault", "Encrypted prefs unavailable; resetting vault", err)
            context.deleteSharedPreferences(AppBranding.KEY_VAULT_PREFS)
            try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    AppBranding.KEY_VAULT_PREFS,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (retryErr: Exception) {
                AppLogger.error("KeyVault", "Keystore unavailable on this device; using private fallback prefs", retryErr)
                unencryptedFallback = true
                context.getSharedPreferences("${AppBranding.KEY_VAULT_PREFS}_fallback", Context.MODE_PRIVATE)
            }
        }
    }
}
