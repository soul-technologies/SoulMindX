package com.soultechnologies.soulmindx.integrations.device
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.integrations.adb.WirelessAdb
import com.soultechnologies.soulmindx.integrations.adb.WirelessAdbState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

enum class ShellBackend(val label: String, val description: String) {
    APP_SHELL("App Shell", "Unprivileged sandbox shell inside your active workspace."),
    SHIZUKU("Shizuku", "ADB/System-level shell via Shizuku UserService binder."),
    ADB("Wireless ADB", "The device's own adbd over wireless debugging: pair with the six-digit code, then run as the shell user (uid 2000)."),
    ROOT("Root (su)", "Superuser shell via device su binary (if rooted).");

    /** What the screen shows. The English [label] stays as it is: logs and the proofs read it. */
    val displayLabel: String get() = t(label)

    /** The one-line explanation, in the language the interface is drawn in. */
    val displayDescription: String get() = t(description)
}

data class ShellCommandRecord(
    val id: Long,
    val backend: ShellBackend,
    val command: String,
    val exitCode: Int,
    val output: String,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis()
)

data class DeviceEnvironmentStatus(
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val shizukuServiceBound: Boolean = false,
    val shizukuUid: Int? = null,
    val rootBinaryPath: String? = null,
    val usbDebuggingEnabled: Boolean = false,
    val wirelessDebuggingEnabled: Boolean = false,
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val deviceAbi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
)

/**
 * Unified local shell, Shizuku UserService, Root (su), and Wireless ADB endpoint probe manager.
 */
class DeviceShellManager(private val context: Context) {
    private val shizukuPackage = "moe.shizuku.privileged.api"

    /** Null below Android 11, where wireless debugging pairing does not exist. */
    private val wirelessAdbInstance: WirelessAdb? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WirelessAdb(context) else null

    /** What the Wireless ADB card shows: pairing state, connection state and the shell identity. */
    val wirelessAdbState: StateFlow<WirelessAdbState> =
        wirelessAdbInstance?.state ?: MutableStateFlow(WirelessAdbState(message = "Wireless debugging needs Android 11 or newer.")).asStateFlow()

    suspend fun pairWirelessAdb(code: String, pairingPort: Int?): Result<String> =
        wirelessAdbInstance?.pair(code, pairingPort)
            ?: Result.failure(IllegalStateException("Wireless debugging needs Android 11 or newer."))

    suspend fun connectWirelessAdb(connectPort: Int?): Result<String> =
        wirelessAdbInstance?.connect(connectPort)
            ?: Result.failure(IllegalStateException("Wireless debugging needs Android 11 or newer."))

    fun forgetWirelessAdb() {
        wirelessAdbInstance?.forget()
    }
    private val requestCode = 4410
    private var historySeq = 1L
    private var boundService: IShizukuShellService? = null
    private var serviceConnection: ServiceConnection? = null

    private val _status = MutableStateFlow(DeviceEnvironmentStatus())
    val status: StateFlow<DeviceEnvironmentStatus> = _status.asStateFlow()

    private val _history = MutableStateFlow<List<ShellCommandRecord>>(emptyList())
    val history: StateFlow<List<ShellCommandRecord>> = _history.asStateFlow()

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == requestCode) {
            refreshStatus()
            if (result == PackageManager.PERMISSION_GRANTED) {
                bindShizukuService()
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        boundService = null
        refreshStatus()
    }

    init {
        runCatching {
            Shizuku.addRequestPermissionResultListener(permissionListener)
            Shizuku.addBinderReceivedListener(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        }.onFailure { err ->
            AppLogger.warn("DeviceShell", "Shizuku listener init failed", err)
        }
        refreshStatus()
    }

    fun refreshStatus() {
        val installed = runCatching {
            context.packageManager.getPackageInfo(shizukuPackage, 0)
            true
        }.getOrDefault(false)

        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = if (running) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)
        } else {
            false
        }
        val uid = if (running) runCatching { Shizuku.getUid() }.getOrNull() else null
        val suPath = detectSuBinary()
        val usbAdb = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        }.getOrDefault(false)
        val wifiAdb = runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)

        _status.value = _status.value.copy(
            shizukuInstalled = installed,
            shizukuRunning = running,
            shizukuPermissionGranted = granted,
            shizukuServiceBound = boundService != null,
            shizukuUid = uid,
            rootBinaryPath = suPath,
            usbDebuggingEnabled = usbAdb,
            wirelessDebuggingEnabled = wifiAdb
        )
    }

    fun requestShizukuPermission() {
        runCatching {
            if (!Shizuku.pingBinder()) {
                AppLogger.warn("DeviceShell", "Shizuku binder not running")
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindShizukuService()
            } else {
                Shizuku.requestPermission(requestCode)
            }
        }.onFailure { err ->
            AppLogger.warn("DeviceShell", "Failed requesting Shizuku permission", err)
        }
    }

    fun bindShizukuService() {
        if (!runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)) {
            return
        }
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(false)
            .version(1)

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                boundService = IShizukuShellService.Stub.asInterface(service)
                refreshStatus()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
                refreshStatus()
            }
        }
        serviceConnection = conn
        runCatching {
            Shizuku.bindUserService(args, conn)
        }.onFailure { err ->
            AppLogger.warn("DeviceShell", "Shizuku bindUserService failed", err)
        }
    }

    suspend fun execute(
        backend: ShellBackend,
        command: String,
        workingDir: File,
        timeoutSeconds: Int = 25
    ): ShellCommandRecord = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val trimmed = command.trim()
        val (exitCode, output) = when (backend) {
            ShellBackend.APP_SHELL -> runProcess(listOf("sh", "-c", trimmed), workingDir, timeoutSeconds)
            ShellBackend.ROOT -> {
                val su = detectSuBinary()
                if (su == null) {
                    127 to "Root binary (su) not found on this device."
                } else {
                    runProcess(listOf(su, "-c", trimmed), workingDir, timeoutSeconds)
                }
            }
            ShellBackend.SHIZUKU -> executeViaShizuku(trimmed, timeoutSeconds)
            ShellBackend.ADB -> wirelessAdbInstance?.let { adb -> adb.shell(trimmed) }
                ?: (1 to "Wireless debugging needs Android 11 or newer.")
        }
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val record = ShellCommandRecord(
            id = historySeq++,
            backend = backend,
            command = trimmed,
            exitCode = exitCode,
            output = output.trimEnd().ifBlank { "(no output)" },
            durationMs = elapsed
        )
        _history.value = (listOf(record) + _history.value).take(40)
        record
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    private fun executeViaShizuku(command: String, timeoutSeconds: Int): Pair<Int, String> {
        val svc = boundService
        if (svc != null) {
            return runCatching {
                val raw = svc.executeCommand(command, timeoutSeconds)
                val firstLine = raw.lineSequence().firstOrNull().orEmpty()
                val exit = firstLine.removePrefix("EXIT:").toIntOrNull() ?: 0
                val body = raw.substringAfter('\n', "")
                exit to body
            }.getOrElse { err ->
                AppLogger.warn("DeviceShell", "Shizuku UserService exec error", err)
                1 to "Shizuku service error: ${err.message}"
            }
        }
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return 1 to "Shizuku is not running. Start Shizuku (via Wireless Debugging or Root), grant permission, then tap Bind."
        }
        if (runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED }.getOrDefault(true)) {
            return 1 to "Shizuku permission not granted yet. Tap Request Permission first."
        }
        bindShizukuService()
        return 1 to "Binding Shizuku UserService… try running the command again in a moment."
    }

    private fun runProcess(cmd: List<String>, workDir: File, timeoutSeconds: Int): Pair<Int, String> {
        return try {
            val pb = ProcessBuilder(cmd)
                .directory(workDir)
                .redirectErrorStream(true)
            val process = pb.start()
            val out = ByteArrayOutputStream()
            val reader = Thread {
                runCatching {
                    val buf = ByteArray(4096)
                    val stream = process.inputStream
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        if (out.size() < 196_608) out.write(buf, 0, n)
                    }
                }
            }
            reader.start()
            val ok = process.waitFor(timeoutSeconds.coerceIn(3, 120).toLong(), TimeUnit.SECONDS)
            if (!ok) {
                process.destroyForcibly()
                reader.join(400)
                return 124 to "Timed out after ${timeoutSeconds}s\n${out.toString(StandardCharsets.UTF_8.name())}"
            }
            reader.join(1000)
            process.exitValue() to out.toString(StandardCharsets.UTF_8.name())
        } catch (err: Exception) {
            AppLogger.warn("DeviceShell", "Shell exec failed", err)
            1 to (err.message ?: "Execution failed")
        }
    }

    private fun detectSuBinary(): String? {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/local/su",
            "/data/local/bin/su",
            "/data/local/xbin/su"
        )
        return candidates.firstOrNull { path ->
            runCatching { File(path).let { it.exists() && it.canExecute() } }.getOrDefault(false)
        }
    }
}
