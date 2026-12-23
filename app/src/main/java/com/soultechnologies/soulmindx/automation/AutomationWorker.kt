package com.soultechnologies.soulmindx.automation
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.ai.AiPromptMessage
import com.soultechnologies.soulmindx.ai.AiRequestConfig
import com.soultechnologies.soulmindx.ai.ChatEvent
import com.soultechnologies.soulmindx.core.AutomationFrequency
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.badge
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Runs one automation in the background, through the same chat engine the app uses.
 *
 * WorkManager owns the schedule, so a run survives the app being killed and the device
 * rebooting; nothing here depends on the UI being alive.
 */
class AutomationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = AppContainer(applicationContext)
        val automationId = inputData.getString(KEY_AUTOMATION_ID) ?: return Result.failure()
        val repo = container.repository
        val automation = repo.observeAutomations().first().firstOrNull { it.id == automationId }
            ?: return Result.failure()
        if (!automation.enabled) return Result.success()

        // Read the stored settings: a worker process starts with an empty cache, and the
        // reactive flow would otherwise hand it the default provider before DataStore loads.
        val settings = container.settings.current()
        val provider = settings.activeProviderKind
        val apiKey = container.keyVault.getApiKey(provider)
        val baseUrl = container.keyVault.getBaseUrlOverride(provider).ifBlank { settings.customBaseUrl }
        val model = container.keyVault.getModelOverride(provider).ifBlank { settings.activeModel }

        if (provider.requiresApiKey && apiKey.isBlank()) {
            repo.upsertAutomation(
                automation.copy(
                    lastRunAt = System.currentTimeMillis(),
                    lastStatus = tf("Skipped: no API key for %s", provider.displayName),
                    nextRunAt = nextRun(automation.frequency)
                )
            )
            return Result.success()
        }

        android.util.Log.i("AutomationWorker", "run ${automation.id} provider=$provider model=$model base=$baseUrl")
        val kind = runCatching { ConversationKind.valueOf(automation.targetKind) }.getOrDefault(ConversationKind.CHAT)
        val projectFolder = repo.getProject(settings.activeProjectId)?.folderName ?: "starter-app"
        // No screen is in front of him: a tool that needs approval reports the request
        // instead of acting while he is away.
        val registry = container.builtinTools.build(projectFolder, settings.permissionMode, interactive = false)
        val session = repo.createSession(
            title = automation.title,
            kind = kind,
            projectId = if (kind == ConversationKind.CODE) settings.activeProjectId else null
        )
        repo.addMessage(session.id, MessageRole.USER, automation.prompt)

        val text = StringBuilder()
        val tools = mutableListOf<com.soultechnologies.soulmindx.core.ToolActivity>()
        var failure: String? = null
        // Set when a tool needed his approval: the run did not act, and says so.
        var waiting: String? = null
        container.chatEngine.run(
            AiRequestConfig(
                kind = provider,
                baseUrl = baseUrl,
                model = model,
                apiKey = apiKey,
                systemPrompt = "You are SoulMindX running a scheduled automation. Answer the user's saved prompt directly and briefly.",
                messages = listOf(AiPromptMessage(MessageRole.USER, automation.prompt))
            ),
            registry
        ).collect { event ->
            when (event) {
                is ChatEvent.Text -> text.append(event.delta)
                is ChatEvent.ToolStarted -> tools += com.soultechnologies.soulmindx.core.ToolActivity(
                    name = event.call.name,
                    target = event.call.argumentsJson.take(120),
                    summary = "Running"
                )
                is ChatEvent.ToolFinished -> if (event.result.content.startsWith("Waiting for the user's approval")) {
                    waiting = event.result.name
                }
                is ChatEvent.Failed -> failure = event.message
                else -> Unit
            }
        }

        android.util.Log.i("AutomationWorker", "chat finished for ${automation.id}: text=${text.length} chars failure=$failure")
        val answer = text.toString().trim()
        if (answer.isNotEmpty() || failure == null) {
            repo.addMessage(
                sessionId = session.id,
                role = MessageRole.ASSISTANT,
                text = answer.ifBlank { "(Automation produced no text.)" },
                modelUsed = provider.badge(model),
                tools = tools,
                isError = failure != null
            )
        }
        val status = when {
            waiting != null -> tf("Waiting for your approval: %s", waiting)
            failure != null -> tf("Failed: %s", failure!!.take(120))
            else -> tf("Ran: %s", answer.take(80))
        }
        repo.upsertAutomation(
            automation.copy(
                lastRunAt = System.currentTimeMillis(),
                lastStatus = status,
                nextRunAt = nextRun(automation.frequency)
            )
        )
        notify(automation.title, failure ?: waiting?.let { tf("It needs your approval for a tool: %s", it) } ?: answer.ifBlank { t("Automation finished.") })
        return Result.success()
    }

    private fun nextRun(frequency: String): Long {
        val millis = when (runCatching { AutomationFrequency.valueOf(frequency) }
            .getOrDefault(AutomationFrequency.MANUAL)) {
            AutomationFrequency.HOURLY -> TimeUnit.HOURS.toMillis(1)
            AutomationFrequency.DAILY -> TimeUnit.DAYS.toMillis(1)
            AutomationFrequency.ONCE, AutomationFrequency.MANUAL -> 0L
        }
        return if (millis == 0L) 0L else System.currentTimeMillis() + millis
    }

    private fun notify(title: String, body: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, t("Automations"), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body.take(200))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .apply {
                // Tapping it opens the app on the Automations tab, where the run is, not on
                // whichever screen the app happened to be left on: a notification that drops him
                // somewhere else is a dead end with extra steps.
                val open = android.content.Intent(applicationContext, com.soultechnologies.soulmindx.MainActivity::class.java).apply {
                    putExtra("integrations_tab", 6)
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                if (open != null) {
                    val pending = android.app.PendingIntent.getActivity(
                        applicationContext,
                        title.hashCode(),
                        open,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                    setContentIntent(pending)
                }
            }
            .build()
        runCatching { manager.notify(title.hashCode(), notification) }
    }

    companion object {
        const val KEY_AUTOMATION_ID = "automation_id"
        private const val CHANNEL_ID = "soulmindx_automations"

        fun uniqueName(automationId: String) = "automation_$automationId"

        /** (Re)schedules the automation: periodic for repeating frequencies, one-shot for manual. */
        fun schedule(context: Context, automation: AutomationEntity) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(uniqueName(automation.id))
            if (!automation.enabled) return

            val data = androidx.work.Data.Builder()
                .putString(KEY_AUTOMATION_ID, automation.id)
                .build()

            when (runCatching { AutomationFrequency.valueOf(automation.frequency) }
                .getOrDefault(AutomationFrequency.MANUAL)) {
                AutomationFrequency.HOURLY -> workManager.enqueueUniquePeriodicWork(
                    uniqueName(automation.id),
                    ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<AutomationWorker>(1, TimeUnit.HOURS).setInputData(data).build()
                )
                AutomationFrequency.DAILY -> workManager.enqueueUniquePeriodicWork(
                    uniqueName(automation.id),
                    ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<AutomationWorker>(1, TimeUnit.DAYS).setInputData(data).build()
                )
                AutomationFrequency.ONCE, AutomationFrequency.MANUAL -> workManager.enqueueUniqueWork(
                    uniqueName(automation.id),
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<AutomationWorker>().setInputData(data).build()
                )
            }
        }

        /** One-off run, used by the "Run now" button. */
        fun runOnce(context: Context, automation: AutomationEntity) {
            val data = androidx.work.Data.Builder()
                .putString(KEY_AUTOMATION_ID, automation.id)
                .build()
            WorkManager.getInstance(context).enqueue(
                OneTimeWorkRequestBuilder<AutomationWorker>().setInputData(data).build()
            )
        }

        fun cancel(context: Context, automationId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName(automationId))
        }

        /** Re-applies every stored automation after a reboot or an app update. */
        fun rescheduleAll(context: Context, automations: List<AutomationEntity>) {
            automations.forEach { schedule(context, it) }
        }
    }
}
