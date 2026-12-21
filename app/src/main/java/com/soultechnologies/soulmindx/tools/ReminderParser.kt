package com.soultechnologies.soulmindx.tools

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * "فكرني بعد ١٠ دقايق إن أتصل بأمي", read the way he actually writes it.
 *
 * The Reminders screen tells him to type a sentence like that, so the sentence has to work without
 * a model: this turns it into a reminder with an exact time, and keeps the rest as the words to
 * remind him about. When the time is genuinely ambiguous - "الساعة ٧" with no morning or evening -
 * it offers the two readings instead of guessing, because a reminder at the wrong hour is worse
 * than one short question.
 */
object ReminderParser {

    /** One way of reading the sentence. Two of them means the app has to ask. */
    data class Reading(
        val at: Long,
        /** The time as he would say it: "بعد 10 دقايق", "بكرة الساعة 9:00". */
        val timeWords: String,
        /** What to remind him about, with the time and the lead-in removed. */
        val title: String
    )

    data class Parsed(val readings: List<Reading>) {
        val resolved: Boolean get() = readings.size == 1
    }

    private val VERBS = listOf("فكرني", "فكرنى", "ذكرني", "ذكرنى", "افتكرني", "افتكرنى", "نبهني", "نبهنى")

    private val DIGITS = mapOf(
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4',
        '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9',
        '۰' to '0', '۱' to '1', '۲' to '2', '۳' to '3', '۴' to '4',
        '۵' to '5', '۶' to '6', '۷' to '7', '۸' to '8', '۹' to '9'
    )

    private val WORD_NUMBERS = mapOf(
        "نص" to 0.5, "نصف" to 0.5, "نصين" to 2.0,
        "واحد" to 1.0, "واحده" to 1.0, "اتنين" to 2.0, "اثنين" to 2.0,
        "تلاته" to 3.0, "تلات" to 3.0, "ثلاثه" to 3.0, "ثلاث" to 3.0,
        "اربعه" to 4.0, "اربع" to 4.0, "خمسه" to 5.0, "خمس" to 5.0,
        "سته" to 6.0, "ست" to 6.0, "سبعه" to 7.0, "سبع" to 7.0,
        "تمانيه" to 8.0, "تمنيه" to 8.0, "تسعه" to 9.0, "عشره" to 10.0,
        "عشر" to 10.0,
        // A unit on its own is also the amount: "بعد يوم", "بعد ساعتين", "بعد أسبوع".
        "يوم" to 1.0, "ساعه" to 1.0, "ساعتين" to 2.0, "دقيقه" to 1.0,
        "اسبوع" to 1.0, "شهر" to 1.0, "ليله" to 1.0
    )

    private val LEAD_INS = listOf("إن", "ان", "على", "انى", "أن", "بأن", "بان", "بإن", "انّ")

    /** Arabic-Indic digits to ASCII, so "١٠" and "10" are the same number. */
    fun normalizeDigits(input: String): String = input.map { DIGITS[it] ?: it }.joinToString("")

    private fun norm(token: String): String = DeviceFastPath.normalize(normalizeDigits(token))

    private fun minutesFor(unit: String): Long? = when {
        unit.startsWith("دقيق") || unit.startsWith("دقايق") || unit.startsWith("دق") -> 1L
        unit.startsWith("ساع") -> 60L
        unit.startsWith("يوم") || unit.startsWith("ايام") -> 24L * 60L
        unit.startsWith("اسبوع") || unit.startsWith("اسابيع") -> 7L * 24L * 60L
        unit.startsWith("شهر") -> 30L * 24L * 60L
        else -> null
    }

    private fun amount(token: String): Double? {
        val flat = norm(token)
        flat.toDoubleOrNull()?.let { return it }
        return WORD_NUMBERS[flat]
    }

    private fun unitName(amount: Double, unit: String): String {
        val whole = if (amount % 1.0 == 0.0) amount.toInt().toString() else "نص"
        return when {
            unit.startsWith("دقيق") || unit.startsWith("دقايق") -> if (amount == 1.0) "دقيقة" else "$whole دقايق"
            unit.startsWith("ساع") -> when {
                amount == 0.5 -> "نص ساعة"
                amount == 1.0 -> "ساعة"
                amount == 2.0 -> "ساعتين"
                else -> "$whole ساعات"
            }
            unit.startsWith("يوم") || unit.startsWith("ايام") -> if (amount == 1.0) "يوم" else "$whole أيام"
            unit.startsWith("اسبوع") -> "$whole أسابيع"
            else -> "$whole شهور"
        }
    }

    /** Reads the sentence; null when it is not a reminder at all. */
    fun parse(
        raw: String,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Parsed? {
        val text = normalizeDigits(raw).trim()
        if (text.isEmpty()) return null
        var tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }

        // The verb has to be the first word: "فكرني ..." and not a sentence that mentions it.
        val firstNorm = norm(tokens.firstOrNull() ?: return null)
        val verbIndex = VERBS.indexOfFirst { norm(it) == firstNorm }
        if (verbIndex < 0) return null
        tokens = tokens.drop(1)
        if (tokens.isEmpty()) return null

        // "نبهني الساعة ٧" with nothing to be reminded about is an alarm, not a reminder.
        val hasTitleWord = tokens.any { LEAD_INS.any { lead -> norm(it) == norm(lead) } }
        val isReminderVerb = firstNorm.startsWith("فكر") || firstNorm.startsWith("ذكر") || firstNorm.startsWith("افتكر")

        val relative = relativeReading(tokens, now, zone)
        if (relative != null) {
            return Parsed(listOf(relative.second.copy(title = titleOf(relative.first, tokens))))
        }
        val named = namedReading(tokens, now, zone)
        if (named != null) {
            return Parsed(listOf(named.second.copy(title = titleOf(named.first, tokens))))
        }
        val clock = clockReadings(tokens, now, zone)
        if (clock != null) {
            val consumed = clock.first
            val readings = clock.second.map { it.copy(title = titleOf(consumed, tokens)) }
            if (!isReminderVerb && !hasTitleWord) return null
            return Parsed(readings)
        }
        return null
    }

    /** Everything after the time expression, minus the "إن" that joins it. */
    private fun titleOf(consumed: Int, tokens: List<String>): String {
        var rest = tokens.drop(consumed)
        while (rest.isNotEmpty() && LEAD_INS.any { norm(it) == norm(rest.first()) }) {
            rest = rest.drop(1)
        }
        val title = rest.joinToString(" ").trim()
        return title.ifEmpty { "تذكير" }
    }

    /** "بعد ١٠ دقايق", "بعد نص ساعة", "بعد ساعتين", "بعد ٣ أيام". */
    private fun relativeReading(tokens: List<String>, now: Long, zone: ZoneId): Pair<Int, Reading>? {
        if (tokens.isEmpty() || norm(tokens[0]) != "بعد") return null
        if (tokens.size < 2) return null
        var index = 1
        val amountToken = tokens[index]
        var amountValue = amount(amountToken) ?: return null
        var unitToken: String? = null
        index++
        if (norm(tokens.getOrNull(index - 1) ?: "") == "نص" || norm(tokens.getOrNull(index - 1) ?: "") == "نصف") {
            // "نص ساعة": the half applies to the unit that follows
            unitToken = tokens.getOrNull(index) ?: "ساعه"
            index++
        } else {
            unitToken = tokens.getOrNull(index)
            if (unitToken != null) index++
        }
        // "بعد ساعتين" and "بعد ساعة" name the unit instead of counting it.
        var unit = minutesFor(norm(unitToken ?: ""))
        if (unit == null) {
            // The amount word was the unit itself: "بعد ساعتين", "بعد يوم", "بعد أسبوع".
            val asUnit = minutesFor(norm(amountToken))
            if (asUnit != null) {
                unit = asUnit
                unitToken = amountToken
                index -= 1
                if (norm(amountToken) == "ساعتين") amountValue = 2.0
            }
        }
        unit ?: return null
        if (norm(unitToken ?: "") == "ساعتين") amountValue = 2.0
        val minutes = (amountValue * unit).toLong()
        val at = now + minutes * 60_000L
        return index to Reading(at, "بعد ${unitName(amountValue, norm(unitToken ?: ""))}", "")
    }

    /** "بعد المغرب", "بعد العشا", "بعد الفجر", "بعد الظهر". */
    private fun namedReading(tokens: List<String>, now: Long, zone: ZoneId): Pair<Int, Reading>? {
        val named = mapOf(
            "المغرب" to LocalTime.of(18, 30),
            "العشا" to LocalTime.of(20, 0),
            "الفجر" to LocalTime.of(4, 30),
            "الظهر" to LocalTime.of(13, 0)
        )
        tokens.forEachIndexed { index, token ->
            val flat = norm(token)
            named[flat]?.let { time ->
                if (index == 0 || norm(tokens[index - 1]) != "بعد") return@forEachIndexed
                val at = nextOccurrence(time, now, zone, tomorrow = false)
                return index + 1 to Reading(at, "بعد ${token}", "")
            }
        }
        return null
    }

    /** "الساعة ٧", "الساعة ٧ ونص", "الساعة ٧ بالليل", "بكرة الساعة ٥", "النهاردة بالليل". */
    private fun clockReadings(tokens: List<String>, now: Long, zone: ZoneId): Pair<Int, List<Reading>>? {
        val flatTokens = tokens.map { norm(it) }
        val tomorrow = flatTokens.any { it == "بكره" || it == "بكره" || it == "غدا" }
        val today = flatTokens.any { it == "النهارده" || it == "النهاردة" }
        val evening = flatTokens.any { it == "بالليل" || it == "بالعشا" || it == "مساء" || it == "بليل" }
        val morning = flatTokens.any { it == "الصبح" || it == "الفجر" || it == "صباح" }

        val clockIndex = flatTokens.indexOfFirst { it.startsWith("الساعه") || it.startsWith("الساعة") }
        if (clockIndex >= 0) {
            val hourToken = tokens.getOrNull(clockIndex + 1) ?: return null
            var hour = norm(hourToken).toIntOrNull() ?: return null
            var minute = 0
            var consumed = clockIndex + 2
            // "٧:٣٠" typed as one token
            if (norm(hourToken).contains(":")) {
                val parts = norm(hourToken).split(":")
                hour = parts[0].toIntOrNull() ?: return null
                minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
            }
            when (norm(tokens.getOrNull(consumed) ?: "")) {
                "ونص", "والنص", "ونصف" -> { minute = 30; consumed++ }
                "وربع", "والربع" -> { minute = 15; consumed++ }
                "الا", "إلا" -> {
                    minute = 45
                    hour -= 1
                    consumed += 2 // "إلا ربع"
                }
            }
            if (hour > 23 || minute > 59) return null
            val dayWords = when {
                tomorrow -> "بكرة"
                today -> "النهاردة"
                else -> ""
            }
            // "الساعة ٧ بالليل": the day word belongs to the time, not to the reminder text.
            while (consumed < tokens.size && isDayWord(norm(tokens[consumed]))) consumed++
            val clockText = String.format(Locale.US, "%d:%02d", hour, minute)
            val spoken = listOf(dayWords, "الساعة $clockText", if (evening) "بالليل" else if (morning) "الصبح" else "")
                .filter { it.isNotEmpty() }.joinToString(" ")

            if (!evening && !morning && hour in 1..11) {
                // Morning or evening: ask with both, do not guess.
                val am = nextOccurrence(LocalTime.of(hour, minute), now, zone, tomorrow)
                val pm = nextOccurrence(LocalTime.of((hour + 12) % 24, minute), now, zone, tomorrow)
                return consumed to listOf(
                    Reading(am, "$spoken (ص)", ""),
                    Reading(pm, "$spoken (م)", "")
                )
            }
            val adjusted = if (evening && hour in 1..11) hour + 12 else hour
            val at = nextOccurrence(LocalTime.of(adjusted % 24, minute), now, zone, tomorrow)
            return consumed to listOf(Reading(at, spoken, ""))
        }

        if (tomorrow && (morning || flatTokens.size == 1)) {
            val at = nextOccurrence(LocalTime.of(9, 0), now, zone, tomorrow = true)
            return tokens.size to listOf(Reading(at, "بكرة الصبح", ""))
        }
        if (today && evening) {
            val at = nextOccurrence(LocalTime.of(21, 0), now, zone, tomorrow = false)
            return tokens.size to listOf(Reading(at, "النهاردة بالليل", ""))
        }
        return null
    }

    private fun isDayWord(flat: String): Boolean = flat in setOf(
        "بالليل", "بليل", "بالصبح", "الصبح", "بالعصر", "بالظهر", "بالفجر", "الفجر",
        "بكره", "بكره", "النهارده", "النهاردة", "مساء", "صباح", "بالعشا"
    )

    private fun nextOccurrence(time: LocalTime, now: Long, zone: ZoneId, tomorrow: Boolean): Long {
        val nowDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        var date: LocalDate = nowDateTime.toLocalDate()
        if (tomorrow) {
            date = date.plusDays(1)
        } else if (!nowDateTime.toLocalTime().isBefore(time)) {
            date = date.plusDays(1)
        }
        return LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
    }

    /** "السبت 21 ديسمبر - 9:30 م", for the approval card and the log. */
    fun describe(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone)
            .format(DateTimeFormatter.ofPattern("EEEE d MMMM - h:mm a", Locale("ar")))
}
