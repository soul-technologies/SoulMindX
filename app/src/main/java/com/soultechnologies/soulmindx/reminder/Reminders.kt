package com.soultechnologies.soulmindx.reminder
import com.soultechnologies.soulmindx.ui.i18n.t

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** How a reminder arrives: like a phone call, or as a plain notification. */
enum class ReminderMode(val key: String, val label: String) {
    // The label is English and is translated where it is shown: an enum is built once, at class
    // load, so a t() here would freeze whichever language happened to be set first.
    CALL("call", "Call"),
    NOTIFICATION("notification", "Notification"),
    ;

    companion object {
        fun from(key: String?): ReminderMode = entries.firstOrNull { it.key == key } ?: CALL
    }
}

/** One reminder he asked for. */
data class Reminder(
    val id: String,
    val title: String,
    val triggerAt: Long,
    val mode: ReminderMode,
    val delivered: Boolean = false
) {
    /**
     * The time, in one digit convention for the whole app: Latin digits.
     *
     * The default locale used to decide them, so an ar-EG phone printed Arabic-Indic hours in a
     * list where every other number was Latin, and the same screen mixed both.
     */
    fun timeLabel(): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, java.util.Locale.US)
            .format(Date(triggerAt))

    fun minutesLeft(now: Long = System.currentTimeMillis()): Long =
        ((triggerAt - now) / 60000L).coerceAtLeast(0L)
}

/**
 * The reminders he has set. Small on purpose: a JSON list in shared preferences, read on
 * demand, so the alarm receiver and the settings screen see the same records without a
 * database migration.
 */
class ReminderStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("reminders", Context.MODE_PRIVATE)

    private val state = MutableStateFlow(load())

    /** Everything still on the list, soonest first. */
    val reminders: StateFlow<List<Reminder>> = state.asStateFlow()

    fun all(): List<Reminder> = state.value

    fun find(id: String): Reminder? = state.value.firstOrNull { it.id == id }

    /** How a new reminder arrives unless he says otherwise for that one. */
    fun defaultMode(): ReminderMode =
        ReminderMode.from(preferences.getString(KEY_DEFAULT_MODE, ReminderMode.CALL.key))

    fun setDefaultMode(mode: ReminderMode) {
        preferences.edit().putString(KEY_DEFAULT_MODE, mode.key).apply()
    }

    fun add(title: String, triggerAt: Long, mode: ReminderMode): Reminder {
        val reminder = Reminder(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            triggerAt = triggerAt,
            mode = mode
        )
        save(state.value + reminder)
        return reminder
    }

    fun remove(id: String) = save(state.value.filterNot { it.id == id })

    fun markDelivered(id: String) =
        save(state.value.map { if (it.id == id) it.copy(delivered = true) else it })

    private fun save(items: List<Reminder>) {
        val array = JSONArray()
        items.forEach { reminder ->
            array.put(
                JSONObject()
                    .put("id", reminder.id)
                    .put("title", reminder.title)
                    .put("at", reminder.triggerAt)
                    .put("mode", reminder.mode.key)
                    .put("delivered", reminder.delivered)
            )
        }
        preferences.edit().putString(KEY_ITEMS, array.toString()).apply()
        state.value = items
    }

    private fun load(): List<Reminder> = runCatching {
        val raw = preferences.getString(KEY_ITEMS, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) null else Reminder(
                id = id,
                title = item.optString("title"),
                triggerAt = item.optLong("at"),
                mode = ReminderMode.from(item.optString("mode")),
                delivered = item.optBoolean("delivered")
            )
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val KEY_ITEMS = "items"
        const val KEY_DEFAULT_MODE = "default_mode"
    }
}

/**
 * The alarm that fires a reminder. Exact when the phone allows exact alarms, and a little
 * less precise (but still waking the device) when it does not, so a reminder is late rather
 * than missing. [canScheduleExact] is what the settings screen shows him.
 */
class ReminderScheduler(private val context: Context) {

    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExact(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) alarms.canScheduleExactAlarms() else true

    /** Returns false only when the alarm could not be handed to the system at all. */
    fun schedule(reminder: Reminder): Boolean = runCatching {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_FIRE)
            .putExtra(ReminderReceiver.EXTRA_ID, reminder.id)
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode(reminder.id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (canScheduleExact()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAt, pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAt, pending)
        }
        true
    }.getOrDefault(false)

    fun cancel(id: String) {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_FIRE)
            .putExtra(ReminderReceiver.EXTRA_ID, id)
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode(id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            alarms.cancel(pending)
            pending.cancel()
        }
    }

    /** Where Android asks whether this app may use exact alarms. */
    fun exactAlarmSettingsIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName))
        } else {
            null
        }

    private fun requestCode(id: String): Int = id.hashCode()
}

/**
 * Posts the reminder. A call reminder goes out on a high-importance channel that rings, and
 * carries a full-screen intent so it covers the lock screen like a call; a plain reminder uses
 * a quiet channel and no full-screen intent.
 */
object ReminderNotifier {

    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_CALLS = "reminder_calls"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Not guarded by "== null": a channel's name is frozen at creation, so a language change
        // would otherwise leave an English app with an Arabic channel name for ever. Creating an
        // existing channel again updates the name and description and keeps his importance.
        run {
            val quiet = NotificationChannel(
                CHANNEL_REMINDERS,
                t("Normal reminders"),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            quiet.description = t("A reminder that arrives as a notification, with no ring.")
            manager.createNotificationChannel(quiet)
        }
        run {
            val calls = NotificationChannel(
                CHANNEL_CALLS,
                t("Reminders as a call"),
                NotificationManager.IMPORTANCE_HIGH
            )
            calls.description = t("The reminder arrives like a call: it rings and covers the screen.")
            val ringtone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audio = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            calls.setSound(ringtone, audio)
            calls.enableVibration(true)
            calls.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            manager.createNotificationChannel(calls)
        }
    }

    /** True when the system will actually let a call reminder take over the screen. */
    fun canUseFullScreen(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 34) {
            context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() ?: true
        } else {
            true
        }

    /** Where Android asks whether this app may cover the screen with a notification. */
    fun fullScreenSettingsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 34) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + context.packageName))
        } else {
            null
        }

    fun show(context: Context, reminder: Reminder) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val isCall = reminder.mode == ReminderMode.CALL

        val open = Intent(context, ReminderCallActivity::class.java)
            .putExtra(ReminderReceiver.EXTRA_ID, reminder.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val openPending = PendingIntent.getActivity(
            context,
            notificationId(reminder.id),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val answer = Intent(context, ReminderCallActivity::class.java)
            .putExtra(ReminderReceiver.EXTRA_ID, reminder.id)
            .putExtra(ReminderCallActivity.EXTRA_ANSWER, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val answerPending = PendingIntent.getActivity(
            context,
            notificationId(reminder.id) + 1,
            answer,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismiss = Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_DISMISS)
            .putExtra(ReminderReceiver.EXTRA_ID, reminder.id)
        val dismissPending = PendingIntent.getBroadcast(
            context,
            notificationId(reminder.id) + 2,
            dismiss,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(
            context,
            if (isCall) CHANNEL_CALLS else CHANNEL_REMINDERS
        )
            .setSmallIcon(com.soultechnologies.soulmindx.R.drawable.soulmindx_icon_fg)
            .setContentTitle(reminder.title)
            .setContentText(
                if (isCall) t("Reminder call · tap answer to hear it") else t("Reminder · ") + reminder.timeLabel()
            )
            .setContentIntent(openPending)
            .setAutoCancel(!isCall)
            .setOngoing(isCall)
            .setPriority(if (isCall) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(
                if (isCall) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_REMINDER
            )
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, t("Answer"), answerPending)
            .addAction(0, t("End"), dismissPending)

        if (isCall) {
            builder.setFullScreenIntent(openPending, true)
            builder.setDeleteIntent(dismissPending)
        }
        runCatching { manager.notify(notificationId(reminder.id), builder.build()) }
    }

    fun dismiss(context: Context, id: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(notificationId(id)) }
    }

    /** True when this reminder's notification is on screen right now. */
    fun isShowing(context: Context, id: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return manager.activeNotifications.any { it.id == notificationId(id) }
    }

    fun notificationId(id: String): Int = id.hashCode()
}

/**
 * The alarm's landing point: it posts the reminder, and it handles the "اقفل" action, which
 * clears the notification and marks the reminder delivered.
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        // The app's own store when the process is already up, so the list he sees updates too.
        val store = (context.applicationContext as? com.soultechnologies.soulmindx.SoulMindXApp)
            ?.container?.reminders ?: ReminderStore(context)
        when (intent.action) {
            ACTION_DISMISS -> {
                store.markDelivered(id)
                ReminderNotifier.dismiss(context, id)
            }
            else -> {
                val reminder = store.find(id) ?: return
                ReminderNotifier.show(context, reminder)
            }
        }
    }

    companion object {
        const val EXTRA_ID = "reminder_id"
        const val ACTION_FIRE = "com.soultechnologies.soulmindx.reminder.FIRE"
        const val ACTION_DISMISS = "com.soultechnologies.soulmindx.reminder.DISMISS"
    }
}


/**
 * Puts the reminder alarms back after the system threw them away.
 *
 * An AlarmManager alarm does not survive a reboot, an app update or a force-stop, and nothing
 * re-armed one: the reminder stayed in his list and never rang. This runs at boot, after an
 * update, and on every app start. Running it when the alarms are already set is harmless, because
 * a reminder's alarm is identified by its id and is simply replaced.
 */
object ReminderRearm {

    /** The reminders whose alarm must exist right now: still in the future, not yet delivered. */
    fun dueForAlarm(reminders: List<Reminder>, now: Long): List<Reminder> =
        reminders.filter { reminder -> !reminder.delivered && reminder.triggerAt > now }

    /** Re-arms what is due and returns how many alarms were set, so a log line carries a number. */
    fun run(context: Context): Int {
        val store = ReminderStore(context)
        val scheduler = ReminderScheduler(context)
        val due = dueForAlarm(store.all(), System.currentTimeMillis())
        var armed = 0
        due.forEach { reminder -> if (scheduler.schedule(reminder)) armed++ }
        if (due.isNotEmpty()) {
            com.soultechnologies.soulmindx.core.AppLogger.info(
                "ReminderRearm",
                "re-armed " + armed + " of " + due.size + " future reminders"
            )
        }
        return armed
    }
}

/**
 * The phone came up, or the app was updated, and Android dropped every alarm this app had set.
 *
 * Without this a reminder he created before a restart sat in the list and never rang: the alarm
 * that was supposed to deliver it no longer existed and nothing put it back. MIUI force-stopping
 * the app throws the alarms away the same way, which is why the app start path re-arms too.
 */
class ReminderBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_QUICKBOOT -> Unit
            else -> return
        }
        val appContext = context.applicationContext
        // The receiver has seconds to return, and reading the store plus setting a few alarms is
        // disk work: goAsync keeps the process alive until the work is done and then lets go.
        val pending = goAsync()
        Thread {
            try {
                ReminderRearm.run(appContext)
            } catch (t: Throwable) {
                com.soultechnologies.soulmindx.core.AppLogger.error(
                    "ReminderBoot",
                    "could not re-arm reminders after " + intent.action,
                    t
                )
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }

    private companion object {
        /** Some phones, MIUI among them, send this instead of BOOT_COMPLETED. */
        const val ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
    }
}

