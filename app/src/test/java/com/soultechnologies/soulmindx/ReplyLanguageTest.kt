package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.core.ReplyLanguage
import com.soultechnologies.soulmindx.voice.CallPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The language of an answer is decided by the message, in one place, for chat, Code and the
 * call. He typed "open soultermx" in English and got Arabic back, because the persona is Arabic
 * and the rule sat at the top of the prompt where the persona buried it.
 */
class ReplyLanguageTest {

    private val english = "open soultermx"
    private val arabic = "\u0627\u0641\u062a\u062d \u0633\u0648\u0644 \u062a\u0631\u0645"

    @Test
    fun anEnglishMessageAsksForEnglish() {
        val rule = ReplyLanguage.rule(english)
        assertTrue(rule, rule.contains("Answer in English only"))
        assertTrue(rule, rule.contains("Do not answer in Arabic"))
    }

    @Test
    fun anArabicMessageAsksForArabic() {
        val rule = ReplyLanguage.rule(arabic)
        assertTrue(rule, rule.contains("Egyptian colloquial Arabic only"))
        assertTrue(rule, rule.contains("Never answer in Modern Standard Arabic"))
    }

    @Test
    fun aMixedMessageFollowsTheScriptItIsMostlyIn() {
        // "open soultermx" with an Arabic word appended is still mostly Latin.
        assertFalse(ReplyLanguage.isArabic("open soultermx \u0644\u0648\u0633\u0645"))
        // An Arabic sentence that names an app in Latin letters is still Arabic.
        assertTrue(ReplyLanguage.isArabic("\u0627\u0641\u062a\u062d soultermx"))
        assertFalse(ReplyLanguage.isArabic("hello hello"))
        assertFalse(ReplyLanguage.isArabic("123 456"))
    }

    @Test
    fun theRuleIsTheLastThingInThePrompt() {
        val tail = ReplyLanguage.promptTail(english)
        assertTrue(tail, tail.endsWith(ReplyLanguage.rule(english)))
        assertTrue(tail, tail.startsWith(ReplyLanguage.PERSONA_YIELDS))
        // And the persona is told, in the same breath, that it does not decide the language.
        assertTrue(ReplyLanguage.PERSONA_YIELDS, ReplyLanguage.PERSONA_YIELDS.contains("never change the language"))
    }

    @Test
    fun chatAndCallUseOneDetector() {
        listOf(english, arabic, "hello hello", "\u0627\u0641\u062a\u062d soultermx", "", "OK").forEach { sample ->
            assertEquals(sample, CallPrompt.spokenIsArabic(sample), ReplyLanguage.isArabic(sample))
        }
    }

    @Test
    fun aWrongScriptIsWorthOneMoreAsk() {
        // The case that started this: an English message answered in Arabic.
        assertTrue(ReplyLanguage.mismatched(english, "\u0641\u062a\u062d\u062a SoulTerm X \u0648\u0642\u0645\u062a \u0628\u0641\u062d\u0635 \u0627\u0644\u0634\u0628\u0643\u0627\u062a"))
        // And the reverse, an Arabic message answered in English.
        assertTrue(ReplyLanguage.mismatched(arabic, "I opened SoulTerm X and scanned the networks."))
        // The right language is not re-asked.
        assertFalse(ReplyLanguage.mismatched(english, "I opened SoulTerm X for you."))
        // A short answer is not judged: a name or a number can be in either script.
        assertFalse(ReplyLanguage.mismatched(english, "\u062a\u0645"))
        assertFalse(ReplyLanguage.mismatched(english, "Done."))
    }

    @Test
    fun theSecondAskSaysWhyItIsAsking() {
        val note = ReplyLanguage.retryNote(english)
        assertTrue(note, note.contains("wrong language"))
        assertTrue(note, note.endsWith(ReplyLanguage.rule(english)))
    }
}
