package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.voice.CallPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two language rules the call lives or dies by, held as plain values.
 *
 * He had English selected, said "hello hello", and got an Arabic answer back, because the call
 * was given one fixed Arabic sentence. These are the checks that keep the rule following him
 * instead of the app's setting, without needing a phone to prove it.
 */
class CallPromptTest {

    @Test
    fun englishWordsAreEnglishWhateverTheAppIsSetTo() {
        assertFalse(CallPrompt.spokenIsArabic("Hello hello"))
        val rule = CallPrompt.answerRule("Hello hello")
        assertTrue("an English turn must be answered in English, got: $rule", rule.contains("English"))
        assertFalse("an English turn must not be answered in Arabic, got: $rule", rule.contains("Arabic only"))
    }

    @Test
    fun arabicWordsAreEgyptianArabic() {
        assertTrue(CallPrompt.spokenIsArabic("إزيك يا أحمد، عامل إيه"))
        val rule = CallPrompt.answerRule("إزيك يا أحمد")
        assertTrue("an Arabic turn must stay Egyptian, got: $rule", rule.contains("Egyptian"))
        assertTrue("the dialect must be stated, got: $rule", rule.contains("Modern Standard Arabic"))
    }

    @Test
    fun anArabicSentenceWithLatinWordsIsStillArabic() {
        assertTrue(CallPrompt.spokenIsArabic("افتح Facebook"))
        assertTrue(CallPrompt.spokenIsArabic("كلم أمي على WhatsApp"))
    }

    @Test
    fun theCallRuleFollowsTheSpeakerNotTheSetting() {
        val rule = CallPrompt.FOLLOW_SPOKEN_LANGUAGE
        assertTrue("the rule must name what he speaks: $rule", rule.contains("language the user is speaking"))
        assertTrue("the rule must keep English English: $rule", rule.contains("answer in English only"))
        assertTrue("the rule must keep Arabic Egyptian: $rule", rule.contains("Egyptian colloquial"))
        assertFalse(
            "a fixed 'speak Arabic' line is what broke this before: $rule",
            rule.contains("Speak Arabic only")
        )
        // The persona is his, and it must not be able to overrule the language rule.
        assertTrue(CallPrompt.PERSONA_KEEPS_LANGUAGE.contains("never the language rule"))
    }

    @Test
    fun theStepDownSaysWhichLanguageItLandedOn() {
        assertEquals(CallPrompt.StepDown.PHONE_LANGUAGE, CallPrompt.stepDownLevel(1))
        assertEquals(CallPrompt.StepDown.SERVICE_PICK, CallPrompt.stepDownLevel(2))
    }

    @Test
    fun theRecogniserIsAskedForTheLanguageHeChose() {
        assertEquals("ar-EG", CallPrompt.recogniserTag(arabic = true))
        assertEquals("en-US", CallPrompt.recogniserTag(arabic = false))
    }
}
