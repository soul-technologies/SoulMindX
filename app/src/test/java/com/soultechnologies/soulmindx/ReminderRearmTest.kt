package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.reminder.Reminder
import com.soultechnologies.soulmindx.reminder.ReminderMode
import com.soultechnologies.soulmindx.reminder.ReminderRearm
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * After a reboot the alarms are gone and the list is not: these hold the rule that decides which
 * reminders get their alarm back, so a restart cannot quietly lose one.
 */
class ReminderRearmTest {

    private fun reminder(id: String, at: Long, delivered: Boolean = false) =
        Reminder(id = id, title = id, triggerAt = at, mode = ReminderMode.CALL, delivered = delivered)

    @Test
    fun aFutureReminderGetsItsAlarmBack() {
        val now = 1_000_000L
        val due = ReminderRearm.dueForAlarm(
            listOf(reminder("future", now + 60_000), reminder("past", now - 60_000)),
            now
        )
        assertEquals(listOf("future"), due.map { it.id })
    }

    @Test
    fun aDeliveredReminderIsNotReArmed() {
        val now = 1_000_000L
        val due = ReminderRearm.dueForAlarm(
            listOf(reminder("done", now + 60_000, delivered = true), reminder("open", now + 1)),
            now
        )
        assertEquals(listOf("open"), due.map { it.id })
    }

    @Test
    fun aReminderDueNowIsLeftToTheSweep() {
        val now = 1_000_000L
        assertEquals(emptyList<String>(), ReminderRearm.dueForAlarm(listOf(reminder("now", now)), now).map { it.id })
    }
}
