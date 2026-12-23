package com.soultechnologies.soulmindx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rule that keeps the Arabic map honest: every literal the app asks to translate has an
 * Arabic answer.
 *
 * A t() or tf() call whose literal is missing from the map does not fail, it prints English, so
 * a single edited sentence is enough to put English back in front of him and nobody notices.
 * This test reads the sources the way the app reads them and fails on the first miss.
 *
 * Keys that are never referenced are not checked: several are reached through a variable
 * (t(destination.label)), so an unused-key check would be wrong far more often than right.
 */
class I18nCoverageTest {

    private val root = File("src/main/java")
    private val strings = File(root, "com/soultechnologies/soulmindx/ui/i18n/Strings.kt")

    private fun keys(): Set<String> {
        val pattern = Regex("""^\s*"((?:[^"\\]|\\.)*)"\s+to\s+"""")
        return strings.readLines().mapNotNull { pattern.find(it)?.groupValues?.get(1) }.toSet()
    }

    private fun references(): Map<String, String> {
        val pattern = Regex("""\btf?\("((?:[^"\\]|\\.)*)"""")
        val out = LinkedHashMap<String, String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "Strings.kt" }.forEach { file ->
            file.readText().let { text ->
                pattern.findAll(text).forEach { match ->
                    out.putIfAbsent(match.groupValues[1], file.name)
                }
            }
        }
        return out
    }

    @Test
    fun everyTranslatedLiteralHasArabic() {
        val keys = keys()
        // A literal split over two lines ("A " + "B") is one key at runtime, so a reference that
        // is the opening half of a real key counts as covered.
        val missing = references().filterKeys { literal ->
            literal !in keys && keys.none { it.startsWith(literal) }
        }
        assertTrue(
            "These literals are wrapped in t()/tf() but have no key, so they print English: " +
                missing.entries.joinToString("; ") { "${it.key} (${it.value})" },
            missing.isEmpty()
        )
    }

    @Test
    fun noEnglishKeyIsArabic() {
        // The map is keyed by the English sentence. A key written in Arabic would make the
        // English interface print Arabic, which is the failure this check exists to stop.
        val arabic = Regex("[\\u0600-\\u06FF]")
        val bad = keys().filter { arabic.containsMatchIn(it) }
        assertTrue("these keys are Arabic, so English prints Arabic: $bad", bad.isEmpty())
    }

    @Test
    fun noKeyIsTranslatedToNothing() {
        // A key mapped to a blank string leaves a hole on the Arabic screen instead of text.
        val pattern = Regex("""^\s*"((?:[^"\\]|\\.)*)"\s+to\s+""")
        val blankQuote = 34.toChar().toString() + 34.toChar()
        val blank = strings.readLines().mapNotNull { line ->
            val m = pattern.find(line) ?: return@mapNotNull null
            if (line.substringAfter(" to ", "").trim().removeSuffix(",") == blankQuote) m.groupValues[1] else null
        }
        assertTrue("these keys have an empty Arabic value: $blank", blank.isEmpty())
    }

    @Test
    fun theMapIsNotSilentlyEmpty() {
        // A refactor that broke the map would otherwise make the test above pass by finding
        // nothing to compare.
        assertTrue("the Arabic map should hold hundreds of keys, found ${keys().size}", keys().size > 300)
    }
                            }
