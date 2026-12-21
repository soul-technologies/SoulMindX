package com.soultechnologies.soulmindx.tools

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence the Reminders screen tells him to type, read without a model.
 * Fixed clock and fixed zone so the arithmetic is the same on every machine.
 */
class ReminderParserTest {

    private val zone: ZoneId = ZoneId.of("Africa/Cairo")
    private val now: Long =
        LocalDateTime.of(2025, 6, 10, 15, 0).atZone(zone).toInstant().toEpochMilli()

    private fun parse(text: String) = ReminderParser.parse(text, now, zone)

    private fun minutesFromNow(at: Long) = (at - now) / 60_000L

    @Test
    fun theSentenceFromTheEmptyStateWorks() {
        val parsed = parse("فكرني بعد ١٠ دقايق إن أتصل بأمي")
        assertNotNull("the sentence the app itself suggests was not understood", parsed)
        assertTrue("it should be unambiguous", parsed!!.resolved)
        val reading = parsed.readings.first()
        assertEquals(10L, minutesFromNow(reading.at))
        assertEquals("أتصل بأمي", reading.title)
    }

    @Test
    fun theCommonTimeFormsAllResolve() {
        assertEquals(5L, minutesFromNow(parse("فكرني بعد ٥ دقائق إن أشرب مياه")!!.readings.first().at))
        assertEquals(30L, minutesFromNow(parse("ذكرني بعد نص ساعة إن أكلم محمد")!!.readings.first().at))
        assertEquals(120L, minutesFromNow(parse("فكرني بعد ساعتين إن أخرج")!!.readings.first().at))
        assertEquals(24L * 60, minutesFromNow(parse("افتكرني بعد يوم إن أدفع الفاتورة")!!.readings.first().at))
        assertEquals(3L * 24 * 60, minutesFromNow(parse("فكرني بعد ٣ أيام إن أجدد الاشتراك")!!.readings.first().at))
    }

    @Test
    fun anEveningClockTimeIsNotAskedAbout() {
        val parsed = parse("فكرني الساعة ٧ بالليل إن أتصل بأمي")
        assertNotNull(parsed)
        assertTrue(parsed!!.resolved)
        val at = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(parsed.readings.first().at), zone
        )
        assertEquals(19, at.hour)
        assertEquals(10, at.dayOfMonth)
        assertEquals("أتصل بأمي", parsed.readings.first().title)
    }

    @Test
    fun tomorrowMorningIsUnderstood() {
        val parsed = parse("فكرني بكرة الساعة ٥ بالليل إن أروح الجيم")
        assertNotNull(parsed)
        val at = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(parsed!!.readings.first().at), zone
        )
        assertEquals(11, at.dayOfMonth)
        assertEquals(17, at.hour)
    }

    @Test
    fun aBareHourAsksInsteadOfGuessing() {
        val parsed = parse("فكرني الساعة ٧ إن أتصل بأمي")
        assertNotNull(parsed)
        assertEquals("a bare hour has two honest readings", 2, parsed!!.readings.size)
        assertTrue(parsed.readings.all { it.title == "أتصل بأمي" })
    }

    @Test
    fun anAlarmSentenceIsNotTakenAsAReminder() {
        assertNull(
            "'نبهني الساعة ٧' belongs to the alarm branch",
            parse("نبهني الساعة ٧")
        )
    }

    @Test
    fun theExactSentenceTheEmptyStatePrintsWorks() {
        // The Reminders screen prints this sentence word for word, "بإن" included.
        val parsed = parse("فكرني بعد ١٠ دقايق بإن أتصل بأمي")
        assertNotNull("the sentence the screen prints was not understood", parsed)
        assertTrue(parsed!!.resolved)
        assertEquals(10L, minutesFromNow(parsed.readings.first().at))
        assertEquals("أتصل بأمي", parsed.readings.first().title)
    }

    @Test
    fun anOrdinaryQuestionIsNotAReminder() {
        assertNull(parse("إزاي أعمل كيكة"))
        assertNull(parse("افتح فيسبوك"))
    }
}
