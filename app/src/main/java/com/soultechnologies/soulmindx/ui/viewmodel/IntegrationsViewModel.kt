package com.soultechnologies.soulmindx.ui.viewmodel
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.integrations.device.ShellBackend
import com.soultechnologies.soulmindx.integrations.local.LocalGgufModel
import com.soultechnologies.soulmindx.integrations.mcp.McpServerConfig
import com.soultechnologies.soulmindx.integrations.mcp.McpTool
import com.soultechnologies.soulmindx.integrations.ssh.SftpEntry
import com.soultechnologies.soulmindx.integrations.ssh.SshAuthType
import com.soultechnologies.soulmindx.integrations.ssh.SshConnectOutcome
import com.soultechnologies.soulmindx.integrations.ssh.SshProfile
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class HostKeyPrompt(
    val profileId: String,
    val host: String,
    val port: Int,
    val fingerprintSha256: String,
    val previousFingerprint: String? = null
)

data class SftpBrowserState(
    val activeProfileId: String? = null,
    val currentPath: String = ".",
    val entries: List<SftpEntry> = emptyList(),
    val isBusy: Boolean = false
)

class IntegrationsViewModel(private val container: AppContainer) : ViewModel() {
    val mcpServers = container.mcpRepository.servers
    val mcpTools = container.mcpRepository.tools
    val mcpOutput = container.mcpRepository.lastOutput

    val telegramConfig = container.telegramBridge.config
    val telegramState = container.telegramBridge.state

    val sshProfiles = container.sshRepository.profiles
    val sshOutput = container.sshRepository.lastOutput

    val deviceStatus = container.deviceShell.status
    val shellHistory = container.deviceShell.history

    val localModels = container.localModels.models

    /** The model the app would answer with right now: the one the self-test is run against. */
    val activeModel: StateFlow<String> = container.settings.settings
        .map { it.activeModel }
        .stateIn(viewModelScope, SharingStarted.Eagerly, container.settings.settings.value.activeModel)

    private val _selfTest = MutableStateFlow<com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.Result?>(null)
    val selfTest: StateFlow<com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.Result?> = _selfTest.asStateFlow()

    private val _selfTestRunning = MutableStateFlow(false)
    val selfTestRunning: StateFlow<Boolean> = _selfTestRunning.asStateFlow()

    /**
     * One tap: send a real tool-using prompt to the loaded model and say what came back.
     *
     * The tool is the test tool, so nothing runs and nothing needs approval. The point is the
     * answer to "can this model call a tool on this phone", which is otherwise only visible in
     * the logs, and the decode rate that comes with it.
     */
    fun runLocalSelfTest() {
        if (_selfTestRunning.value) return
        val model = activeModel.value
        _selfTestRunning.value = true
        _selfTest.value = null
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val text = StringBuilder()
            var calls = emptyList<com.soultechnologies.soulmindx.ai.ToolCall>()
            var failure: String? = null
            runCatching {
                container.localTransport.stream(
                    com.soultechnologies.soulmindx.ai.AiRequestConfig(
                        kind = ProviderKind.ON_DEVICE,
                        baseUrl = "",
                        model = model,
                        apiKey = "",
                        systemPrompt = com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.INSTRUCTION,
                        messages = listOf(
                            com.soultechnologies.soulmindx.ai.AiPromptMessage(
                                role = com.soultechnologies.soulmindx.core.MessageRole.USER,
                                content = com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.PROMPT,
                            )
                        ),
                        tools = com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.tools,
                    )
                ).collect { event ->
                    when (event) {
                        is com.soultechnologies.soulmindx.ai.AiStreamEvent.Delta -> text.append(event.text)
                        is com.soultechnologies.soulmindx.ai.AiStreamEvent.ToolCallsRequested -> calls = event.calls
                        is com.soultechnologies.soulmindx.ai.AiStreamEvent.Completed -> {
                            if (event.toolCalls.isNotEmpty()) calls = event.toolCalls
                            if (text.isEmpty() && event.fullText.isNotEmpty()) text.append(event.fullText)
                        }
                        is com.soultechnologies.soulmindx.ai.AiStreamEvent.Failed -> failure = event.message
                        else -> Unit
                    }
                }
            }.onFailure { failure = it.message ?: "unknown error" }
            val run = container.localTransport.lastRun
            _selfTest.value = com.soultechnologies.soulmindx.integrations.local.LocalSelfTest.read(
                calls = calls,
                text = text.toString(),
                seconds = (System.currentTimeMillis() - started) / 1000.0,
                decodePerSecond = run?.tokensPerSecond ?: 0.0,
                failure = failure,
            )
            _selfTestRunning.value = false
        }
    }

    private val _busyLabel = MutableStateFlow<String?>(null)
    val busyLabel: StateFlow<String?> = _busyLabel.asStateFlow()

    private val _hostKeyPrompt = MutableStateFlow<HostKeyPrompt?>(null)
    val hostKeyPrompt: StateFlow<HostKeyPrompt?> = _hostKeyPrompt.asStateFlow()

    private val _sftpState = MutableStateFlow(SftpBrowserState())
    val sftpState: StateFlow<SftpBrowserState> = _sftpState.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 6)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    // ---------- MCP ----------
    fun getMcpToken(serverId: String): String = container.mcpRepository.getToken(serverId)

    fun saveMcpServer(name: String, endpointUrl: String, authHeader: String, useBearer: Boolean, token: String, existingId: String? = null) {
        if (name.isBlank() || endpointUrl.isBlank()) return
        viewModelScope.launch {
            val cfg = McpServerConfig(
                id = existingId ?: java.util.UUID.randomUUID().toString(),
                name = name.trim(),
                endpointUrl = endpointUrl.trim(),
                authHeaderName = authHeader.trim().ifBlank { "Authorization" },
                useBearerPrefix = useBearer
            )
            container.mcpRepository.saveServer(cfg, token)
                .onSuccess { _snackbar.tryEmit(tf("Saved MCP server %s", cfg.name)) }
                .onFailure { _snackbar.tryEmit(tf("Invalid MCP URL: %s", it.message)) }
        }
    }

    fun deleteMcpServer(id: String) = viewModelScope.launch {
        container.mcpRepository.deleteServer(id)
        _snackbar.tryEmit(t("Removed MCP server"))
    }

    fun connectMcp(server: McpServerConfig) = viewModelScope.launch {
        _busyLabel.value = tf("Connecting %s…", server.name)
        container.mcpRepository.connectServer(server)
            .onSuccess { _snackbar.tryEmit(tf("Connected %s: %s tools", server.name, it.tools.size)) }
            .onFailure { _snackbar.tryEmit(tf("MCP error: %s", it.message)) }
        _busyLabel.value = null
    }

    fun callMcpTool(tool: McpTool, argsJson: String) = viewModelScope.launch {
        _busyLabel.value = tf("Running %s…", tool.name)
        container.mcpRepository.runTool(tool, argsJson)
            .onSuccess { _snackbar.tryEmit(tf("Ran %s", tool.name)) }
            .onFailure { _snackbar.tryEmit(tf("Tool failed: %s", it.message)) }
        _busyLabel.value = null
    }

    fun clearMcpOutput() = container.mcpRepository.clearOutput()

    // ---------- Telegram ----------
    fun getTelegramToken(): String = container.telegramBridge.getToken()
    fun hasTelegramToken(): Boolean = container.telegramBridge.hasToken()

    fun saveTelegramConfig(token: String, allowedChatsCsv: String, systemPrompt: String, autoReply: Boolean) {
        viewModelScope.launch {
            container.telegramBridge.saveConfig(token, allowedChatsCsv, systemPrompt, autoReply)
            _snackbar.tryEmit(t("Telegram settings saved"))
        }
    }

    fun verifyTelegramBot(tokenOverride: String? = null) = viewModelScope.launch {
        _busyLabel.value = t("Verifying Telegram bot…")
        container.telegramBridge.verifyBot(tokenOverride)
            .onSuccess { _snackbar.tryEmit(tf("Verified @%s", it.username)) }
            .onFailure { _snackbar.tryEmit(tf("Telegram error: %s", it.message)) }
        _busyLabel.value = null
    }

    fun startTelegramBridge() = container.telegramBridge.startBridge()
    fun stopTelegramBridge() = container.telegramBridge.stopBridge()

    fun sendTelegramTest(chatIdRaw: String, text: String) = viewModelScope.launch {
        val chatId = chatIdRaw.trim().toLongOrNull()
        if (chatId == null) {
            _snackbar.tryEmit(t("Enter a numeric Telegram Chat ID"))
            return@launch
        }
        container.telegramBridge.sendTestMessage(chatId, text.ifBlank { "Hello from SoulMindX!" })
            .onSuccess { _snackbar.tryEmit(tf("Sent message to %s", chatId)) }
            .onFailure { _snackbar.tryEmit(tf("Send failed: %s", it.message)) }
    }

    // ---------- SSH / SFTP ----------
    fun getSshPassword(id: String): String = container.sshRepository.getPassword(id)
    fun getSshKey(id: String): String = container.sshRepository.getPrivateKey(id)
    fun getSshPassphrase(id: String): String = container.sshRepository.getPassphrase(id)

    fun saveSshProfile(
        existingId: String? = null,
        name: String,
        host: String,
        portRaw: String,
        username: String,
        authType: SshAuthType,
        remoteBase: String,
        password: String,
        privateKeyPem: String,
        passphrase: String
    ) {
        val port = portRaw.trim().toIntOrNull() ?: 22
        if (name.isBlank() || host.isBlank() || username.isBlank()) return
        viewModelScope.launch {
            val existingFp = existingId?.let { id -> sshProfiles.value.firstOrNull { it.id == id }?.pinnedHostFingerprintSha256 }.orEmpty()
            val profile = SshProfile(
                id = existingId ?: java.util.UUID.randomUUID().toString(),
                name = name.trim(),
                host = host.trim(),
                port = port.coerceIn(1, 65535),
                username = username.trim(),
                authType = authType,
                remoteBasePath = remoteBase.trim().ifBlank { "." },
                pinnedHostFingerprintSha256 = existingFp
            )
            container.sshRepository.saveProfile(profile, password, privateKeyPem, passphrase)
            _snackbar.tryEmit(tf("Saved SSH profile %s", profile.name))
        }
    }

    fun deleteSshProfile(id: String) = viewModelScope.launch {
        container.sshRepository.deleteProfile(id)
        if (_sftpState.value.activeProfileId == id) _sftpState.value = SftpBrowserState()
        _snackbar.tryEmit(t("Removed SSH profile"))
    }

    fun testSshProfile(profile: SshProfile) = viewModelScope.launch {
        _busyLabel.value = tf("Probing %s…", profile.host)
        when (val res = container.sshClient.probeHostKey(
            profile,
            getSshPassword(profile.id),
            getSshKey(profile.id),
            getSshPassphrase(profile.id)
        )) {
            is SshConnectOutcome.Success -> {
                container.sshRepository.setLastOutput("${res.value}\nPinned: ${res.fingerprintSha256}")
                _snackbar.tryEmit(res.value)
            }
            is SshConnectOutcome.HostKeyUntrusted -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.fingerprintSha256)
            }
            is SshConnectOutcome.HostKeyChanged -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.actual, res.expected)
            }
            is SshConnectOutcome.Failure -> {
                container.sshRepository.setLastOutput("SSH Error: ${res.message}")
                _snackbar.tryEmit(tf("SSH failed: %s", res.message))
            }
        }
        _busyLabel.value = null
    }

    fun trustHostKeyAndClose() = viewModelScope.launch {
        val prompt = _hostKeyPrompt.value ?: return@launch
        container.sshRepository.pinHostKey(prompt.profileId, prompt.fingerprintSha256)
        _hostKeyPrompt.value = null
        _snackbar.tryEmit(tf("Host key pinned for %s", prompt.host))
    }

    fun dismissHostKeyPrompt() {
        _hostKeyPrompt.value = null
    }

    fun runSshCommand(profile: SshProfile, command: String) = viewModelScope.launch {
        if (command.isBlank()) return@launch
        _busyLabel.value = t("Running SSH command…")
        when (val res = container.sshClient.execCommand(
            profile,
            getSshPassword(profile.id),
            getSshKey(profile.id),
            getSshPassphrase(profile.id),
            command.trim()
        )) {
            is SshConnectOutcome.Success -> {
                val r = res.value
                val text = buildString {
                    appendLine("$ ${r.command}  [exit ${r.exitCode} • ${r.durationMs}ms]")
                    if (r.stdout.isNotBlank()) appendLine(r.stdout.trimEnd())
                    if (r.stderr.isNotBlank()) appendLine("[stderr]\n${r.stderr.trimEnd()}")
                }.trimEnd()
                container.sshRepository.setLastOutput(text)
            }
            is SshConnectOutcome.HostKeyUntrusted -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.fingerprintSha256)
            }
            is SshConnectOutcome.HostKeyChanged -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.actual, res.expected)
            }
            is SshConnectOutcome.Failure -> {
                container.sshRepository.setLastOutput("SSH Error: ${res.message}")
                _snackbar.tryEmit(tf("SSH error: %s", res.message))
            }
        }
        _busyLabel.value = null
    }

    fun openSftpDirectory(profile: SshProfile, path: String = profile.remoteBasePath) = viewModelScope.launch {
        _sftpState.value = _sftpState.value.copy(activeProfileId = profile.id, isBusy = true)
        when (val res = container.sshClient.listDirectory(
            profile,
            getSshPassword(profile.id),
            getSshKey(profile.id),
            getSshPassphrase(profile.id),
            path
        )) {
            is SshConnectOutcome.Success -> {
                val (pwd, entries) = res.value
                _sftpState.value = SftpBrowserState(profile.id, pwd, entries, isBusy = false)
            }
            is SshConnectOutcome.HostKeyUntrusted -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.fingerprintSha256)
                _sftpState.value = _sftpState.value.copy(isBusy = false)
            }
            is SshConnectOutcome.HostKeyChanged -> {
                _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.actual, res.expected)
                _sftpState.value = _sftpState.value.copy(isBusy = false)
            }
            is SshConnectOutcome.Failure -> {
                _sftpState.value = _sftpState.value.copy(isBusy = false)
                _snackbar.tryEmit(tf("SFTP error: %s", res.message))
            }
        }
    }

    fun downloadSftpFile(profile: SshProfile, entry: SftpEntry) = viewModelScope.launch {
        val activeProject = container.settings.settings.value.activeProjectId
        val workspaceDir = container.workspaceManager.ensureProjectFolder(activeProject)
        val safeName = entry.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dest = File(workspaceDir, "sftp_downloads/$safeName")
        _busyLabel.value = tf("Downloading %s…", entry.name)
        when (val res = container.sshClient.downloadFileToLocal(
            profile,
            getSshPassword(profile.id),
            getSshKey(profile.id),
            getSshPassphrase(profile.id),
            entry.fullPath,
            dest
        )) {
            is SshConnectOutcome.Success -> _snackbar.tryEmit(tf("Saved to workspace: %s (%s B)", "sftp_downloads/$safeName", res.value))
            is SshConnectOutcome.Failure -> _snackbar.tryEmit(tf("Download failed: %s", res.message))
            is SshConnectOutcome.HostKeyUntrusted -> _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.fingerprintSha256)
            is SshConnectOutcome.HostKeyChanged -> _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.actual, res.expected)
        }
        _busyLabel.value = null
    }

    fun uploadSftpFromUri(profile: SshProfile, remoteDir: String, fileName: String, uri: Uri, resolver: ContentResolver) =
        viewModelScope.launch {
            val stream = resolver.openInputStream(uri)
            if (stream == null) {
                _snackbar.tryEmit(t("Cannot read selected file"))
                return@launch
            }
            val remotePath = if (remoteDir.endsWith("/")) "$remoteDir$fileName" else "$remoteDir/$fileName"
            _busyLabel.value = tf("Uploading %s…", fileName)
            when (val res = container.sshClient.uploadStream(
                profile,
                getSshPassword(profile.id),
                getSshKey(profile.id),
                getSshPassphrase(profile.id),
                remotePath,
                stream
            )) {
                is SshConnectOutcome.Success -> {
                    _snackbar.tryEmit(tf("Uploaded %s", fileName))
                    openSftpDirectory(profile, remoteDir)
                }
                is SshConnectOutcome.Failure -> _snackbar.tryEmit(tf("Upload failed: %s", res.message))
                is SshConnectOutcome.HostKeyUntrusted -> _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.fingerprintSha256)
                is SshConnectOutcome.HostKeyChanged -> _hostKeyPrompt.value = HostKeyPrompt(profile.id, res.host, res.port, res.actual, res.expected)
            }
            _busyLabel.value = null
        }

    fun deleteSftpEntry(profile: SshProfile, entry: SftpEntry) = viewModelScope.launch {
        when (val res = container.sshClient.deleteEntry(
            profile,
            getSshPassword(profile.id),
            getSshKey(profile.id),
            getSshPassphrase(profile.id),
            entry
        )) {
            is SshConnectOutcome.Success -> {
                _snackbar.tryEmit(tf("Deleted %s", entry.name))
                openSftpDirectory(profile, _sftpState.value.currentPath)
            }
            is SshConnectOutcome.Failure -> _snackbar.tryEmit(tf("Delete failed: %s", res.message))
            else -> Unit
        }
    }

    // ---------- Device Shell / Shizuku / Root / ADB ----------
    fun refreshDeviceStatus() = container.deviceShell.refreshStatus()
    fun requestShizukuPermission() = container.deviceShell.requestShizukuPermission()
    fun bindShizukuService() = container.deviceShell.bindShizukuService()

    val wirelessAdbState = container.deviceShell.wirelessAdbState
    val userTools = container.userTools.tools

    fun saveUserTool(
        name: String,
        description: String,
        parametersJson: String,
        command: String,
        existingId: String? = null,
    ) =
        viewModelScope.launch {
            container.userTools.save(
                com.soultechnologies.soulmindx.tools.UserTool(
                    id = existingId ?: java.util.UUID.randomUUID().toString(),
                    name = name.trim(),
                    description = description.trim(),
                    parametersJson = parametersJson.trim().ifBlank { """{"type":"object","properties":{}}""" },
                    commandTemplate = command.trim()
                )
            ).onSuccess { _snackbar.tryEmit(tf("Added %s: it is offered to the model from the next message.", name.trim())) }
                .onFailure { _snackbar.tryEmit(it.message ?: "Could not save the tool") }
        }

    fun removeUserTool(id: String) = viewModelScope.launch { container.userTools.remove(id) }

    fun setUserToolEnabled(id: String, enabled: Boolean) =
        viewModelScope.launch { container.userTools.setEnabled(id, enabled) }

    fun pairWirelessAdb(code: String, pairingPortRaw: String) = viewModelScope.launch {
        _busyLabel.value = t("Pairing with wireless debugging…")
        container.deviceShell.pairWirelessAdb(code, pairingPortRaw.trim().toIntOrNull())
            .onSuccess { _snackbar.tryEmit(it) }
            .onFailure { _snackbar.tryEmit(it.message ?: "Pairing failed") }
        _busyLabel.value = null
    }

    fun connectWirelessAdb(connectPortRaw: String) = viewModelScope.launch {
        _busyLabel.value = t("Connecting to adbd…")
        container.deviceShell.connectWirelessAdb(connectPortRaw.trim().toIntOrNull())
            .onSuccess { _snackbar.tryEmit(it) }
            .onFailure { _snackbar.tryEmit(it.message ?: "Connect failed") }
        _busyLabel.value = null
    }

    fun forgetWirelessAdb() = container.deviceShell.forgetWirelessAdb()

    fun executeShellCommand(backend: ShellBackend, command: String) = viewModelScope.launch {
        if (command.isBlank()) return@launch
        val activeProject = container.settings.settings.value.activeProjectId
        val workDir = container.workspaceManager.ensureProjectFolder(activeProject)
        _busyLabel.value = tf("Running via %s…", backend.displayLabel)
        container.deviceShell.execute(backend, command, workDir)
        _busyLabel.value = null
    }

    fun clearShellHistory() = container.deviceShell.clearHistory()

    // ---------- Local GGUF ----------
    fun availableRamMb(): Long = container.localModels.availableDeviceRamMb()
    fun totalRamMb(): Long = container.localModels.totalDeviceRamMb()

    fun importGguf(uri: Uri) = viewModelScope.launch {
        _busyLabel.value = t("Inspecting GGUF header…")
        container.localModels.importFromUri(uri)
            .onSuccess { _snackbar.tryEmit(tf("Imported %s (%s)", it.displayName, it.quantizationLabel)) }
            .onFailure { _snackbar.tryEmit(tf("GGUF error: %s", it.message)) }
        _busyLabel.value = null
    }

    fun verifyGgufSha256(model: LocalGgufModel) = viewModelScope.launch {
        _busyLabel.value = t("Computing SHA-256…")
        container.localModels.computeSha256(model)
            .onSuccess { _snackbar.tryEmit(t("SHA-256 verified and stored")) }
            .onFailure { _snackbar.tryEmit(tf("Hash error: %s", it.message)) }
        _busyLabel.value = null
    }

    fun updateGgufParams(model: LocalGgufModel) = viewModelScope.launch {
        container.localModels.updateModelParams(model)
        _snackbar.tryEmit(tf("Updated parameters for %s", model.displayName))
    }

    /** Make a model the app runs itself: the on-device engine, chosen here and nowhere else. */
    fun runModelOnDevice(model: LocalGgufModel) = viewModelScope.launch {
        container.settings.updateProvider(ProviderKind.ON_DEVICE, model.uriString, "")
        _snackbar.tryEmit(tf("On-device engine: %s. Chat and code now run on this phone.", model.displayName))
    }

    fun deleteGgufModel(id: String) = viewModelScope.launch {
        container.localModels.deleteModel(id)
        _snackbar.tryEmit(t("Removed GGUF entry"))
    }

    fun activateLocalServerForModel(model: LocalGgufModel) = viewModelScope.launch {
        val url = "http://127.0.0.1:${model.serverPort}/v1"
        container.keyVault.setBaseUrlOverride(ProviderKind.LOCAL_OLLAMA, url)
        container.keyVault.setModelOverride(ProviderKind.LOCAL_OLLAMA, model.displayName)
        container.settings.updateProvider(ProviderKind.LOCAL_OLLAMA, model.displayName, url)
        _snackbar.tryEmit(tf("Active provider switched to local server (%s)", url))
    }

    fun probeLocalServer(port: Int) = viewModelScope.launch {
        val url = "http://127.0.0.1:$port/v1"
        _busyLabel.value = tf("Checking %s…", url)
        container.aiClient.testConnection(ProviderKind.LOCAL_OLLAMA, url, "")
            .onSuccess { _snackbar.tryEmit(tf("Local server online: %s", it)) }
            .onFailure { _snackbar.tryEmit(tf("Server not reachable on port %s", port)) }
        _busyLabel.value = null
    }

    // ---------- Downloadable models ----------
    // The catalogue and the downloader were built and then left with no screen: the app told him
    // to bring a .gguf himself while the code to fetch one sat unused.
    val catalogModels = container.localModelManager.models
    val catalogInstalled = container.localModelManager.installed
    val catalogProgress = container.localModelManager.progress

    fun downloadCatalogModel(id: String) {
        runCatching { container.localModelManager.download(id) }
            .onFailure { _snackbar.tryEmit(tf("Could not start the download: %s", it.message ?: id)) }
    }

    fun cancelCatalogDownload(id: String) {
        container.localModelManager.cancelDownload(id)
        _snackbar.tryEmit(t("Download stopped. What already arrived is kept."))
    }

    fun removeCatalogModel(id: String) = viewModelScope.launch {
        container.localModelManager.remove(id)
        _snackbar.tryEmit(t("Model removed from this phone"))
    }

    fun runCatalogModel(id: String) = viewModelScope.launch {
        val file = container.localModelManager.installedFile(id)
        if (file == null) {
            _snackbar.tryEmit(t("Download the model first"))
            return@launch
        }
        container.settings.updateProvider(ProviderKind.ON_DEVICE, file.absolutePath, "")
        _snackbar.tryEmit(tf("On-device engine: %s. Chat and code now run on this phone.", file.name))
    }
}
