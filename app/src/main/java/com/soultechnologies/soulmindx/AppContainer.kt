package com.soultechnologies.soulmindx

import android.content.Context
import androidx.room.Room
import com.soultechnologies.soulmindx.ai.AiProviderClient
import com.soultechnologies.soulmindx.core.AppBranding
import com.soultechnologies.soulmindx.data.KeyVault
import com.soultechnologies.soulmindx.data.SettingsRepository
import com.soultechnologies.soulmindx.data.SoulMindXRepository
import com.soultechnologies.soulmindx.data.WorkspaceManager
import com.soultechnologies.soulmindx.data.db.SoulMindXDatabase
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Lightweight manual constructor-injection container with lazy initialization
 * so cold start stays fast (addressing the eager startup audit finding).
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** Application context, for components that need to register work or services. */
    val context: Context get() = appContext

    /** Speaking: the Gemini voice online, the phone's own voice offline. */
    val speech: com.soultechnologies.soulmindx.voice.SpeechEngine by lazy {
        com.soultechnologies.soulmindx.voice.SpeechEngine(appContext, keyVault)
    }

    /** In-app updates from this app's own GitHub releases. */
    val updates: com.soultechnologies.soulmindx.update.UpdateManager by lazy {
        com.soultechnologies.soulmindx.update.UpdateManager(appContext)
    }

    /** Reminders he set, and the alarm that fires them. */
    val reminders: com.soultechnologies.soulmindx.reminder.ReminderStore by lazy {
        com.soultechnologies.soulmindx.reminder.ReminderStore(appContext)
    }

    /** Wakes the phone for a reminder: exact when Android allows it, otherwise as close as it allows. */
    val reminderScheduler: com.soultechnologies.soulmindx.reminder.ReminderScheduler by lazy {
        com.soultechnologies.soulmindx.reminder.ReminderScheduler(appContext)
    }

    val settings: SettingsRepository by lazy {
        SettingsRepository(appContext)
    }

    val keyVault: KeyVault by lazy {
        KeyVault(appContext)
    }

    /** The tools he adds himself; they are offered to the model on the next message. */
    val userTools: com.soultechnologies.soulmindx.tools.UserToolStore by lazy {
        com.soultechnologies.soulmindx.tools.UserToolStore(appContext)
    }

    /** The one gate every tool action passes through before it runs. */
    val toolApproval: com.soultechnologies.soulmindx.security.ToolApprovalBroker by lazy {
        com.soultechnologies.soulmindx.security.ToolApprovalBroker(settings)
    }

    val workspaceManager: WorkspaceManager by lazy {
        WorkspaceManager(appContext)
    }

    private val database: SoulMindXDatabase by lazy {
        Room.databaseBuilder(
            appContext,
            SoulMindXDatabase::class.java,
            AppBranding.DATABASE_NAME
        )
            // Chat history is worth less than a launchable app: if a schema change ever lands
            // without a migration, rebuild the database instead of throwing on every start.
            .fallbackToDestructiveMigration()
            .build()
    }

    val repository: SoulMindXRepository by lazy {
        SoulMindXRepository(database.dao(), workspaceManager)
    }

    // Single shared HTTP client with connection pooling and explicit timeouts.
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val aiClient: AiProviderClient by lazy {
        AiProviderClient(httpClient)
    }

    /** The on-device models: import, download, limits, loading. Carried from SoulMind v1.6. */
    val localModelManager: com.soultechnologies.soulmindx.integrations.local.LocalModelManager by lazy {
        com.soultechnologies.soulmindx.integrations.local.LocalModelManager(appContext)
    }

    /** On-device inference, carried from SoulMind v1.6 and adapted to this app's engine. */
    val localTransport: com.soultechnologies.soulmindx.integrations.local.LocalTransport by lazy {
        com.soultechnologies.soulmindx.integrations.local.LocalTransport(appContext)
    }

    val chatEngine: com.soultechnologies.soulmindx.ai.ChatEngine by lazy {
        com.soultechnologies.soulmindx.ai.ChatEngine(aiClient, localTransport)
    }

    val builtinTools: com.soultechnologies.soulmindx.tools.BuiltinToolProvider by lazy {
        com.soultechnologies.soulmindx.tools.BuiltinToolProvider(
            workspaceManager = workspaceManager,
            mcpRepository = mcpRepository,
            deviceShell = deviceShell,
            extraProviders = listOf(
                com.soultechnologies.soulmindx.tools.ScreenTools(),
                com.soultechnologies.soulmindx.tools.ReminderTools(reminders, reminderScheduler)
            ),
            toolApproval = toolApproval,
            userTools = userTools
        )
    }

    val mcpClient: com.soultechnologies.soulmindx.integrations.mcp.McpClient by lazy {
        com.soultechnologies.soulmindx.integrations.mcp.McpClient(httpClient)
    }

    val mcpRepository: com.soultechnologies.soulmindx.integrations.mcp.McpRepository by lazy {
        com.soultechnologies.soulmindx.integrations.mcp.McpRepository(appContext, keyVault, mcpClient)
    }

    val telegramBotClient: com.soultechnologies.soulmindx.integrations.telegram.TelegramBotClient by lazy {
        com.soultechnologies.soulmindx.integrations.telegram.TelegramBotClient(httpClient)
    }

    val telegramBridge: com.soultechnologies.soulmindx.integrations.telegram.TelegramBridgeManager by lazy {
        com.soultechnologies.soulmindx.integrations.telegram.TelegramBridgeManager(
            context = appContext,
            keyVault = keyVault,
            settingsRepo = settings,
            aiClient = aiClient,
            botClient = telegramBotClient
        )
    }

    val sshClient: com.soultechnologies.soulmindx.integrations.ssh.SshSftpClient by lazy {
        com.soultechnologies.soulmindx.integrations.ssh.SshSftpClient()
    }

    val sshRepository: com.soultechnologies.soulmindx.integrations.ssh.SshRepository by lazy {
        com.soultechnologies.soulmindx.integrations.ssh.SshRepository(appContext, keyVault, sshClient)
    }

    val deviceShell: com.soultechnologies.soulmindx.integrations.device.DeviceShellManager by lazy {
        com.soultechnologies.soulmindx.integrations.device.DeviceShellManager(appContext)
    }

    val localModels: com.soultechnologies.soulmindx.integrations.local.LocalModelRepository by lazy {
        com.soultechnologies.soulmindx.integrations.local.LocalModelRepository(appContext)
    }
}
