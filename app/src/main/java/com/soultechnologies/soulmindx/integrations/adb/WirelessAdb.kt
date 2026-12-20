package com.soultechnologies.soulmindx.integrations.adb

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** What the Wireless ADB card shows. Everything here is measured, never assumed. */
data class WirelessAdbState(
    val paired: Boolean = false,
    val connected: Boolean = false,
    val uid: Int? = null,
    val connectPort: Int? = null,
    val message: String? = null,
)

/**
 * Wireless debugging against the device's own adbd.
 *
 * Pairing is the real SPAKE2 exchange Android shows a six-digit code for; the
 * connect step is a real ADB transport, and commands run through it as the
 * shell user (uid 2000). No Shizuku app and no PC are involved.
 */
@RequiresApi(Build.VERSION_CODES.R)
class WirelessAdb(private val context: Context) {

    private val preferences = context.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
    private val keyStore = PreferenceAdbKeyStore(preferences)
    @Volatile private var keyCache: AdbKey? = null
    @Volatile private var client: AdbClient? = null
    private val connectLock = Mutex()

    private val _state = MutableStateFlow(
        WirelessAdbState(paired = preferences.contains(KEY_PAIRED))
    )
    val state: StateFlow<WirelessAdbState> = _state.asStateFlow()

    private fun identity(): AdbKey = keyCache ?: AdbKey(keyStore, "soulmindx@device").also { keyCache = it }

    /** Android 11 and up, on a build that carries the native pairing library. */
    fun isSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AdbPairingClient.available()

    /**
     * Pairs with the code Android displays under "Pair device with pairing code".
     * A null port asks mDNS for the advertised pairing port; a typed port is the
     * fallback for devices that do not advertise it.
     */
    suspend fun pair(code: String, pairingPort: Int? = null): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(isSupported()) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    "Wireless pairing needs Android 11 or newer."
                } else {
                    "This build has no pairing library for this CPU type."
                }
            }
            val trimmed = code.trim()
            require(trimmed.length == 6 && trimmed.all { it.isDigit() }) { "The pairing code is the six digits Android shows." }
            val port = pairingPort?.takeIf { it in 1..65535 }
                ?: AdbMdns(context, AdbMdns.TLS_PAIRING).findPort(12_000)
                ?: error("The pairing service was not advertised. Keep the pairing dialog open and try again, or type the port it shows.")
            withTimeout(20_000) {
                AdbPairingClient("127.0.0.1", port, trimmed, identity()).use { pairing ->
                    if (!pairing.start()) error("The pairing code was rejected. Start pairing again on the device.")
                }
            }
            preferences.edit().putBoolean(KEY_PAIRED, true).apply()
            _state.value = _state.value.copy(paired = true, message = "Paired with adbd on pairing port $port")
            "Paired. Now tap Connect to open the shell."
        }.onFailure { err ->
            AppLogger.warn("WirelessAdb", "Pairing failed", err)
            _state.value = _state.value.copy(message = "Pairing failed: ${err.message ?: err::class.simpleName}")
        }
    }

    /** Connects to the advertised wireless debugging port and checks the shell identity. */
    suspend fun connect(connectPort: Int? = null): Result<String> = withContext(Dispatchers.IO) {
        connectLock.withLock {
            runCatching {
                require(isSupported()) { "Wireless ADB needs Android 11 or newer with the pairing library." }
                require(preferences.contains(KEY_PAIRED)) { "Pair with the code from Developer options first." }
                client?.takeIf { it.isConnected }?.let { return@runCatching "Already connected." }
                val port = connectPort?.takeIf { it in 1..65535 }
                    ?: AdbMdns(context, AdbMdns.TLS_CONNECT).findPort(12_000)
                    ?: error("Wireless debugging is off or not advertised. Turn it on and try again.")
                val adb = AdbClient("127.0.0.1", port, identity())
                try {
                    withTimeout(20_000) { adb.connect() }
                    val uidRaw = withTimeout(20_000) { adb.shellCommand("id -u") }.trim()
                    val uid = uidRaw.lineSequence().lastOrNull { it.trim().isNotEmpty() }?.trim()?.toIntOrNull()
                    client = adb
                    _state.value = WirelessAdbState(
                        paired = true,
                        connected = true,
                        uid = uid,
                        connectPort = port,
                        message = "Connected to adbd on port $port as uid ${uid ?: "?"}",
                    )
                    "Connected on port $port as uid ${uid ?: "?"}."
                } catch (err: Exception) {
                    runCatching { adb.close() }
                    throw err
                }
            }.onFailure { err ->
                client = null
                AppLogger.warn("WirelessAdb", "Connect failed", err)
                _state.value = _state.value.copy(
                    connected = false,
                    uid = null,
                    message = "Connect failed: ${err.message ?: err::class.simpleName}",
                )
            }
        }
    }

    /** Runs one command over the live ADB transport and returns its exit code and output. */
    suspend fun shell(command: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val adb = client?.takeIf { it.isConnected }
            ?: return@withContext 1 to "Wireless ADB is not connected. Pair and tap Connect first."
        val wrapped = "(${command.trim()}); echo ${EXIT_MARKER}\$?"
        val raw = runCatching { withTimeout(60_000) { adb.shellCommand(wrapped) } }.getOrElse { err ->
            runCatching { adb.close() }
            client = null
            _state.value = _state.value.copy(connected = false, uid = null, message = "Connection lost: ${err.message}")
            return@withContext 1 to "Wireless ADB connection lost: ${err.message ?: err::class.simpleName}"
        }
        val exit = Regex("$EXIT_MARKER(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        exit to raw.replace(Regex("$EXIT_MARKER\\d+\\s*$"), "").trimEnd()
    }

    fun disconnect() {
        runCatching { client?.close() }
        client = null
        _state.value = _state.value.copy(connected = false, uid = null, message = "Disconnected.")
    }

    /** Forgets the pairing: closes the transport and throws the ADB key away. */
    fun forget() {
        disconnect()
        keyCache = null
        preferences.edit().clear().apply()
        _state.value = WirelessAdbState(message = "Pairing forgotten. Pair again with a fresh key.")
    }

    private companion object {
        const val KEY_PAIRED = "paired"
        const val EXIT_MARKER = "__SOULMINDX_EXIT__:"
    }
}
