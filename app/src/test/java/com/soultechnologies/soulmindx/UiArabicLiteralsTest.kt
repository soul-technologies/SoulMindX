package com.soultechnologies.soulmindx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The check that stops the interface drifting back into Arabic.
 *
 * He set the app to English and the call screen still said "مكالمة مباشرة مع سول مايند" while the
 * reminders tab said "التذكيرات": the text was written straight into the composables, so no
 * language setting could reach it. The translation map in ui/i18n/Strings.kt is the only place
 * Arabic belongs in the interface.
 *
 * A literal that is Arabic on purpose is wrapped in ar(), which says so in the code. Three files
 * are exempt and named here with the reason, so the exemption is a decision rather than an
 * oversight.
 */
class UiArabicLiteralsTest {

    private val moduleDir = File("src/main/java/com/soultechnologies/soulmindx")

    /** Arabic data, not interface text. Each one is named so adding a fourth is deliberate. */
    private val dataFiles = mapOf(
        "tools/ReminderParser.kt" to "the Arabic words a reminder sentence is parsed from",
        "ai/LocalToolSelection.kt" to "the Arabic keywords a spoken tool request is matched against",
        "tools/DeviceFastPath.kt" to "Arabic app names, and the Arabic reply to an Arabic device command",
        "core/Models.kt" to "a language's own name, which reads the same in every interface",
    )

    private val arabic = Regex("[\\u0600-\\u06FF]")

    /** Comment spans, so a quoted Arabic word inside a comment is not counted as interface text. */
    private fun commentSpans(source: String): List<IntRange> {
        val spans = mutableListOf<IntRange>()
        var i = 0
        val n = source.length
        while (i < n) {
            if (source.startsWith("//", i)) {
                val end = source.indexOf('\n', i).let { if (it < 0) n else it }
                spans += i until end
                i = end
                continue
            }
            if (source.startsWith("/*", i)) {
                val end = source.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                spans += i until end
                i = end
                continue
            }
            when (source[i]) {
                '"' -> {
                    i++
                    while (i < n) {
                        when {
                            source[i] == '\\' -> i += 2
                            source[i] == '"' -> { i++; break }
                            source[i] == '$' && i + 1 < n && source[i + 1] == '{' -> {
                                var depth = 1
                                i += 2
                                while (i < n && depth > 0) {
                                    if (source[i] == '{') depth++
                                    if (source[i] == '}') depth--
                                    i++
                                }
                            }
                            else -> i++
                        }
                    }
                }
                '\'' -> {
                    i++
                    while (i < n) {
                        if (source[i] == '\\') i += 2
                        else if (source[i] == '\'') { i++; break }
                        else i++
                    }
                }
                else -> i++
            }
        }
        return spans
    }

    @Test
    fun noInterfaceTextIsWrittenInArabic() {
        val offenders = sortedMapOf<String, String>()
        moduleDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val relative = file.path.substringAfter("soulmindx/")
            if (file.name == "Strings.kt" || relative in dataFiles) return@forEach
            val source = file.readText()
            val spans = commentSpans(source)
            Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(source).forEach { match ->
                val value = match.groupValues[1]
                if (!arabic.containsMatchIn(value)) return@forEach
                if (spans.any { match.range.first in it }) return@forEach
                // Wrapped in ar(): Arabic on purpose, and the code says so.
                val before = source.substring(maxOf(0, match.range.first - 4), match.range.first)
                if (before.endsWith("ar(")) return@forEach
                val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                offenders["$relative:$line"] = value.take(70)
            }
        }
        assertTrue(
            "these interface strings are written in Arabic, so they ignore the app language. " +
                "Put the English text through t() with an Arabic line in ui/i18n/Strings.kt, or " +
                "wrap real Arabic data in ar():\n" +
                offenders.entries.joinToString("\n") { "  ${it.key}: ${it.value}" },
            offenders.isEmpty()
        )
    }
}
