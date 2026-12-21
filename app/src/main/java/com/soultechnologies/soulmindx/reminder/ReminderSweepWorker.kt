package com.soultechnologies.soulmindx.reminder

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.soultechnologies.soulmindx.core.AppLogger
import java.util.concurrent.TimeUnit

/**
 * The safety net under the alarm.
 *
 * A reminder is supposed to arrive because Android's alarm fires at the exact minute. If that
 * alarm never fires - the system dropped it, the app was force-stopped, the phone was in a state
 * that swallowed it - this sweep notices the reminder is overdue and delivers it late instead of
 * losing it, and says so in the diagnostics so the failure is visible rather than silent.
 */
class ReminderSweepWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = ReminderStore(applicationContext)
        val now = System.currentTimeMillis()
        val overdue = store.all().filter { reminder ->
            !reminder.delivered &&
                reminder.triggerAt <= now - GRACE_MS &&
                // Already on screen: the alarm did fire and the notification is waiting for him.
                !ReminderNotifier.isShowing(applicationContext, reminder.id)
        }
        overdue.forEach { reminder ->
            val lateSeconds = (now - reminder.triggerAt) / 1000
            AppLogger.warn(
                "ReminderSweep",
                "the alarm did not fire for '${reminder.title}' (due ${lateSeconds}s ago, " +
                    "mode ${reminder.mode.key}); delivering it from the sweep"
            )
            ReminderNotifier.show(applicationContext, reminder)
            // Marked delivered so the sweep cannot post the same reminder every quarter hour.
            store.markDelivered(reminder.id)
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE = "reminder_sweep"

        /** How late a reminder has to be before the sweep takes over from the alarm. */
        private const val GRACE_MS = 60_000L

        /** Safe to call on every start: WorkManager keeps the existing schedule. */
        fun ensureScheduled(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<ReminderSweepWorker>(15, TimeUnit.MINUTES).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    UNIQUE,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }.onFailure { AppLogger.warn("ReminderSweep", "could not schedule the sweep", it) }
        }
    }
}
