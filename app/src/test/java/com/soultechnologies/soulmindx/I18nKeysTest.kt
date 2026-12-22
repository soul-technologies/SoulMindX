package com.soultechnologies.soulmindx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The check that keeps the Arabic interface honest.
 *
 * Every label is looked up by its English text, so a literal that reaches t() with no key in the
 * map prints English without any error at all. That is how a screen ends up half Arabic and
 * nobody notices until it is on his phone. This test reads the sources and fails when either
 * direction breaks: a t()/tf() literal with no key, or a key no code ever asks for.
 *
 * A key counts as asked for when its English text appears anywhere in the sources, because a
 * label is often reached through a variable (an enum's label, a tab title) rather than a literal
 * inside t(). Enum constant names count too, for the same reason.
 */
class I18nKeysTest {

    private val moduleDir = File("src/main/java/com/soultechnologies/soulmindx")

    /** Adjacent literals written as "one " + "two" are one string to the compiler and to a reader. */
    private fun joinConcatenatedLiterals(text: String): String =
        text.replace(Regex("\"\\s*\\+\\s*\\n?\\s*\""), "")

    private fun sources(): Map<File, String> {
        assertTrue("source folder not found: ${moduleDir.absolutePath}", moduleDir.isDirectory)
        return moduleDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associateWith { joinConcatenatedLiterals(it.readText()) }
    }

    @Test
    fun everyTranslatedLiteralHasArabic() {
        val all = sources()
        val strings = all.entries.firstOrNull { it.key.name == "Strings.kt" }?.value
            ?: error("ui/i18n/Strings.kt not found under $moduleDir")

        val keys = Regex("^\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s+to\\s+\"", RegexOption.MULTILINE)
            .findAll(strings)
            .map { it.groupValues[1] }
            .toSet()

        val missing = sortedMapOf<String, String>()
        all.forEach { (file, text) ->
            if (file.name == "Strings.kt") return@forEach
            Regex("\\b(?:t|tf)\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(text).forEach { match ->
                val literal = match.groupValues[1]
                if (literal.isNotBlank() && literal !in keys) {
                    missing[literal] = file.path.substringAfter("soulmindx/")
                }
            }
        }

        assertTrue(
            "these t()/tf() literals have no Arabic key, so they print English:\n" +
                missing.entries.joinToString("\n") { "  ${it.value}: ${it.key}" },
            missing.isEmpty()
        )
    }

    @Test
    fun everyArabicKeyIsUsed() {
        val all = sources()
        val strings = all.entries.firstOrNull { it.key.name == "Strings.kt" }?.value
            ?: error("ui/i18n/Strings.kt not found under $moduleDir")
        val keys = Regex("^\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s+to\\s+\"", RegexOption.MULTILINE)
            .findAll(strings)
            .map { it.groupValues[1] }
            .toList()

        val body = all.filterKeys { it.name != "Strings.kt" }.values.joinToString("\n")
        val enumNames = Regex("enum class \\w+[^{]*\\{([^}]*)}", RegexOption.DOT_MATCHES_ALL)
            .findAll(body)
            .flatMap { decl ->
                Regex("\\b([A-Z][A-Z0-9_]{1,})\\b").findAll(decl.groupValues[1]).map { it.groupValues[1] }
            }
            .toSet()

        val orphans = keys.filter { key ->
            "\"$key\"" !in body && key !in enumNames
        }

        assertTrue(
            "these Arabic keys are never asked for, so the English is dead weight:\n" +
                orphans.joinToString("\n") { "  $it" },
            orphans.isEmpty()
        )
    }
}
