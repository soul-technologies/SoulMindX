package com.soultechnologies.soulmindx.integrations.ssh
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import com.soultechnologies.soulmindx.core.AppLogger
import com.soultechnologies.soulmindx.data.KeyVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Properties
import java.util.UUID

private val Context.sshDataStore by preferencesDataStore(name = "soulmindx_ssh_profiles")

@Serializable
enum class SshAuthType(val label: String) {
    PASSWORD("Password"),
    PRIVATE_KEY("Private Key");

    /** The English [label] stays for logs; this is what the profile row shows. */
    val displayLabel: String get() = t(label)
}

@Serializable
data class SshProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val authType: SshAuthType = SshAuthType.PASSWORD,
    val remoteBasePath: String = ".",
    val pinnedHostFingerprintSha256: String = ""
)

data class SftpEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val permissions: String
)

data class SshExecResult(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long
)

sealed class SshConnectOutcome<out T> {
    data class Success<T>(val value: T, val fingerprintSha256: String) : SshConnectOutcome<T>()
    data class HostKeyUntrusted(val host: String, val port: Int, val fingerprintSha256: String, val keyType: String) : SshConnectOutcome<Nothing>()
    data class HostKeyChanged(val host: String, val port: Int, val expected: String, val actual: String) : SshConnectOutcome<Nothing>()
    data class Failure(val message: String) : SshConnectOutcome<Nothing>()
}

/**
 * Real SSH & SFTP client powered by modern JSch (supports Ed25519, ECDSA, RSA, OpenSSH keys).
 * Enforces explicit SHA-256 host key fingerprint pinning (TOFU with user approval)
 * and keeps all passwords/keys/passphrases inside KeyVault.
 */
class SshSftpClient {
    private val connectTimeoutMs = 12_000

    suspend fun probeHostKey(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String
    ): SshConnectOutcome<String> = withContext(Dispatchers.IO) {
        var session: Session? = null
        try {
            when (val open = connectPinned(profile, password, privateKeyPem, passphrase)) {
                is SshConnectOutcome.HostKeyUntrusted -> return@withContext open
                is SshConnectOutcome.HostKeyChanged -> return@withContext open
                is SshConnectOutcome.Failure -> return@withContext open
                is SshConnectOutcome.Success -> {
                    session = open.value.first
                    val serverVer = session.serverVersion ?: "SSH server"
                    SshConnectOutcome.Success("Connected • $serverVer", open.value.second)
                }
            }
        } catch (err: Exception) {
            AppLogger.warn("SshSftpClient", "SSH probe failed for ${profile.host}:${profile.port}", err)
            SshConnectOutcome.Failure(err.message ?: "SSH connection failed")
        } finally {
            runCatching { session?.disconnect() }
        }
    }

    suspend fun execCommand(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        command: String,
        timeoutSeconds: Int = 30
    ): SshConnectOutcome<SshExecResult> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        var session: Session? = null
        var channel: ChannelExec? = null
        try {
            when (val open = connectPinned(profile, password, privateKeyPem, passphrase)) {
                is SshConnectOutcome.HostKeyUntrusted -> return@withContext open
                is SshConnectOutcome.HostKeyChanged -> return@withContext open
                is SshConnectOutcome.Failure -> return@withContext open
                is SshConnectOutcome.Success -> {
                    session = open.value.first
                    val fp = open.value.second
                    channel = (session.openChannel("exec") as ChannelExec).apply {
                        setCommand(command)
                        inputStream = null
                    }
                    val stdout = ByteArrayOutputStream()
                    val stderr = ByteArrayOutputStream()
                    channel.outputStream = null
                    channel.setErrStream(stderr)
                    val inStream = channel.inputStream
                    channel.connect(connectTimeoutMs)

                    val deadline = System.currentTimeMillis() + (timeoutSeconds.coerceIn(5, 180) * 1000L)
                    val buf = ByteArray(4096)
                    while (true) {
                        while (inStream.available() > 0) {
                            val read = inStream.read(buf)
                            if (read <= 0) break
                            if (stdout.size() < 262_144) stdout.write(buf, 0, read)
                        }
                        if (channel.isClosed) {
                            if (inStream.available() > 0) continue
                            break
                        }
                        if (System.currentTimeMillis() > deadline) {
                            channel.disconnect()
                            return@withContext SshConnectOutcome.Failure("SSH command timed out after ${timeoutSeconds}s.")
                        }
                        Thread.sleep(60)
                    }

                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    SshConnectOutcome.Success(
                        value = SshExecResult(
                            command = command,
                            exitCode = channel.exitStatus,
                            stdout = stdout.toString(StandardCharsets.UTF_8.name()),
                            stderr = stderr.toString(StandardCharsets.UTF_8.name()),
                            durationMs = elapsed
                        ),
                        fingerprintSha256 = fp
                    )
                }
            }
        } catch (err: Exception) {
            AppLogger.warn("SshSftpClient", "SSH exec failed on ${profile.host}", err)
            SshConnectOutcome.Failure(err.message ?: "SSH exec failed")
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
        }
    }

    suspend fun listDirectory(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        remotePath: String
    ): SshConnectOutcome<Pair<String, List<SftpEntry>>> = withContext(Dispatchers.IO) {
        withSftp(profile, password, privateKeyPem, passphrase) { sftp ->
            val target = remotePath.ifBlank { "." }
            val resolvedPwd = runCatching {
                sftp.cd(target)
                sftp.pwd()
            }.getOrElse { target }
            val entries = mutableListOf<SftpEntry>()
            val raw = sftp.ls(resolvedPwd)
            for (item in raw) {
                val lsEntry = item as? ChannelSftp.LsEntry ?: continue
                val name = lsEntry.filename
                if (name == "." || name == "..") continue
                val attrs = lsEntry.attrs
                val full = if (resolvedPwd.endsWith("/")) "$resolvedPwd$name" else "$resolvedPwd/$name"
                entries.add(
                    SftpEntry(
                        name = name,
                        fullPath = full,
                        isDirectory = attrs.isDir,
                        sizeBytes = attrs.size,
                        permissions = attrs.permissionsString.orEmpty()
                    )
                )
            }
            val sorted = entries.sortedWith(compareBy<SftpEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
            Pair(resolvedPwd, sorted)
        }
    }

    suspend fun makeDirectory(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        remotePath: String
    ): SshConnectOutcome<Unit> = withContext(Dispatchers.IO) {
        withSftp(profile, password, privateKeyPem, passphrase) { sftp ->
            sftp.mkdir(remotePath)
        }
    }

    suspend fun deleteEntry(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        entry: SftpEntry
    ): SshConnectOutcome<Unit> = withContext(Dispatchers.IO) {
        withSftp(profile, password, privateKeyPem, passphrase) { sftp ->
            if (entry.isDirectory) sftp.rmdir(entry.fullPath) else sftp.rm(entry.fullPath)
        }
    }

    suspend fun downloadFileToLocal(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        remoteFilePath: String,
        destinationFile: File
    ): SshConnectOutcome<Long> = withContext(Dispatchers.IO) {
        withSftp(profile, password, privateKeyPem, passphrase) { sftp ->
            destinationFile.parentFile?.mkdirs()
            val temp = File(destinationFile.parentFile, ".tmp_sftp_${System.nanoTime()}")
            temp.outputStream().use { out -> sftp.get(remoteFilePath, out) }
            if (!temp.renameTo(destinationFile)) {
                temp.copyTo(destinationFile, overwrite = true)
                temp.delete()
            }
            destinationFile.length()
        }
    }

    suspend fun uploadStream(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        remoteFilePath: String,
        inputStream: InputStream
    ): SshConnectOutcome<Unit> = withContext(Dispatchers.IO) {
        withSftp(profile, password, privateKeyPem, passphrase) { sftp ->
            inputStream.use { input ->
                sftp.put(input, remoteFilePath, ChannelSftp.OVERWRITE)
            }
        }
    }

    private fun <T> withSftp(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String,
        block: (ChannelSftp) -> T
    ): SshConnectOutcome<T> {
        var session: Session? = null
        var sftp: ChannelSftp? = null
        return try {
            when (val open = connectPinned(profile, password, privateKeyPem, passphrase)) {
                is SshConnectOutcome.HostKeyUntrusted -> open
                is SshConnectOutcome.HostKeyChanged -> open
                is SshConnectOutcome.Failure -> open
                is SshConnectOutcome.Success -> {
                    session = open.value.first
                    val fp = open.value.second
                    sftp = (session.openChannel("sftp") as ChannelSftp).apply {
                        connect(connectTimeoutMs)
                    }
                    SshConnectOutcome.Success(block(sftp), fp)
                }
            }
        } catch (err: Exception) {
            AppLogger.warn("SshSftpClient", "SFTP operation failed on ${profile.host}", err)
            SshConnectOutcome.Failure(err.message ?: "SFTP error")
        } finally {
            runCatching { sftp?.disconnect() }
            runCatching { session?.disconnect() }
        }
    }

    private fun connectPinned(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String
    ): SshConnectOutcome<Pair<Session, String>> {
        var rejectedOutcome: SshConnectOutcome<Nothing>? = null
        val jsch = JSch()
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int {
                if (key == null) return HostKeyRepository.NOT_INCLUDED
                val fp = computeSha256FingerprintBytes(key)
                if (profile.pinnedHostFingerprintSha256.isBlank()) {
                    rejectedOutcome = SshConnectOutcome.HostKeyUntrusted(
                        host = profile.host,
                        port = profile.port,
                        fingerprintSha256 = fp,
                        keyType = runCatching { HostKey(host.orEmpty(), key).type }.getOrDefault("unknown")
                    )
                    return HostKeyRepository.NOT_INCLUDED
                }
                if (profile.pinnedHostFingerprintSha256 != fp) {
                    rejectedOutcome = SshConnectOutcome.HostKeyChanged(
                        host = profile.host,
                        port = profile.port,
                        expected = profile.pinnedHostFingerprintSha256,
                        actual = fp
                    )
                    return HostKeyRepository.CHANGED
                }
                return HostKeyRepository.OK
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "soulmindx-pinned"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }

        val session = prepareSession(jsch, profile, password, privateKeyPem, passphrase)
        session.setConfig("StrictHostKeyChecking", "yes")
        return try {
            session.connect(connectTimeoutMs)
            SshConnectOutcome.Success(Pair(session, profile.pinnedHostFingerprintSha256), profile.pinnedHostFingerprintSha256)
        } catch (err: Exception) {
            runCatching { session.disconnect() }
            rejectedOutcome ?: SshConnectOutcome.Failure(err.message ?: "SSH connection failed")
        }
    }

    private fun prepareSession(
        jsch: JSch,
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String
    ): Session {
        require(profile.host.isNotBlank()) { "Host is required" }
        require(profile.username.isNotBlank()) { "Username is required" }
        require(profile.port in 1..65535) { "Port must be between 1 and 65535" }

        if (profile.authType == SshAuthType.PRIVATE_KEY && privateKeyPem.isNotBlank()) {
            val passBytes = if (passphrase.isBlank()) null else passphrase.toByteArray(StandardCharsets.UTF_8)
            jsch.addIdentity(
                "soulmindx-${profile.id}",
                privateKeyPem.toByteArray(StandardCharsets.UTF_8),
                null,
                passBytes
            )
        }
        val session = jsch.getSession(profile.username.trim(), profile.host.trim(), profile.port)
        if (profile.authType == SshAuthType.PASSWORD) {
            session.setPassword(password)
        }
        val config = Properties().apply {
            put("PreferredAuthentications", if (profile.authType == SshAuthType.PRIVATE_KEY) "publickey" else "password,keyboard-interactive")
            put("ServerAliveInterval", "15000")
            put("ServerAliveCountMax", "3")
        }
        session.setConfig(config)
        return session
    }

    private fun computeSha256FingerprintBytes(rawKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(rawKey)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }
}

class SshRepository(
    private val context: Context,
    private val keyVault: KeyVault,
    val client: SshSftpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val profilesKey = stringPreferencesKey("profiles_json")

    val profiles: StateFlow<List<SshProfile>> = context.sshDataStore.data
        .map { prefs ->
            val raw = prefs[profilesKey].orEmpty()
            if (raw.isBlank()) emptyList()
            else runCatching { json.decodeFromString<List<SshProfile>>(raw) }.getOrDefault(emptyList())
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _lastOutput = MutableStateFlow<String?>(null)
    val lastOutput: StateFlow<String?> = _lastOutput.asStateFlow()

    fun getPassword(id: String): String = keyVault.getSecret("ssh_pw_$id")
    fun getPrivateKey(id: String): String = keyVault.getSecret("ssh_key_$id")
    fun getPassphrase(id: String): String = keyVault.getSecret("ssh_pass_$id")

    suspend fun saveProfile(
        profile: SshProfile,
        password: String,
        privateKeyPem: String,
        passphrase: String
    ) {
        val updated = profiles.value.filterNot { it.id == profile.id } + profile
        persist(updated)
        keyVault.setSecret("ssh_pw_${profile.id}", password)
        keyVault.setSecret("ssh_key_${profile.id}", privateKeyPem)
        keyVault.setSecret("ssh_pass_${profile.id}", passphrase)
    }

    suspend fun pinHostKey(profileId: String, fingerprintSha256: String) {
        val updated = profiles.value.map {
            if (it.id == profileId) it.copy(pinnedHostFingerprintSha256 = fingerprintSha256) else it
        }
        persist(updated)
    }

    suspend fun deleteProfile(profileId: String) {
        persist(profiles.value.filterNot { it.id == profileId })
        keyVault.setSecret("ssh_pw_$profileId", "")
        keyVault.setSecret("ssh_key_$profileId", "")
        keyVault.setSecret("ssh_pass_$profileId", "")
    }

    fun setLastOutput(text: String) {
        _lastOutput.value = text
    }

    private suspend fun persist(list: List<SshProfile>) {
        context.sshDataStore.edit { prefs ->
            prefs[profilesKey] = json.encodeToString(list)
        }
    }
}
