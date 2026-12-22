package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.voice.SpeechVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which voice speaks which language.
 *
 * The two sources are not the same thing: the Gemini voice needs the network and his key, the
 * phone's engine works offline and costs nothing. He chooses per language, and the choice has to
 * be the one that actually speaks, including for the sample button.
 */
class SpeechSourceTest {

    @Test
    fun eachLanguageUsesItsOwnChoice() {
        assertEquals(
            SpeechVoice.PHONE,
            SpeechVoice.sourceFor(arabic = true, forArabic = SpeechVoice.PHONE, forEnglish = SpeechVoice.GEMINI)
        )
        assertEquals(
            SpeechVoice.GEMINI,
            SpeechVoice.sourceFor(arabic = false, forArabic = SpeechVoice.PHONE, forEnglish = SpeechVoice.GEMINI)
        )
    }

    @Test
    fun theTextDecidesWhichChoiceApplies() {
        assertTrue(SpeechVoice.isArabicText("إزيك يا أحمد"))
        assertTrue(SpeechVoice.isArabicText("افتح Facebook"))
        assertFalse(SpeechVoice.isArabicText("Hello hello"))
        assertFalse(SpeechVoice.isArabicText(""))
    }

    @Test
    fun aStoredKeyAlwaysResolvesToASource() {
        assertEquals(SpeechVoice.GEMINI, SpeechVoice.from("gemini"))
        assertEquals(SpeechVoice.PHONE, SpeechVoice.from("phone"))
        assertEquals(SpeechVoice.GEMINI, SpeechVoice.from("something else"))
        assertEquals(SpeechVoice.GEMINI, SpeechVoice.from(null))
    }
}
