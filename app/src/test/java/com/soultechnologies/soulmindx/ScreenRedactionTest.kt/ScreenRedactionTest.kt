package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.access.ScreenRedaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The screen read is the one place a password could leave the phone: its rows become text in the
 * prompt, and his prompt goes to a cloud model. These are the checks that keep a login screen
 * from being a password leak.
 */
class ScreenRedactionTest {

    @Test
    fun aPasswordFieldKeepsNothingButTheMask() {
        assertEquals(ScreenRedaction.MASK, ScreenRedaction.label("hunter2", "", "", isPassword = true))
        assertEquals(ScreenRedaction.MASK, ScreenRedaction.label("", "PIN 1234", "", isPassword = true))
        assertEquals(ScreenRedaction.MASK, ScreenRedaction.label("", "", "the code we sent you", isPassword = true))
        // An empty password box is still a password box: the row says so and nothing more.
        assertEquals(ScreenRedaction.MASK, ScreenRedaction.label("", "", "", isPassword = true))
    }

    @Test
    fun aPasswordRowNeverCarriesTheValue() {
        val row = ScreenRedaction.label("my bank password", "password field", "Password", isPassword = true)
        assertFalse(row, row.contains("my bank"))
        assertFalse(row, row.contains("PIN"))
        assertEquals(ScreenRedaction.MASK, row)
    }

    @Test
    fun anOrdinaryFieldIsReadAsItAlwaysWas() {
        assertEquals("Sign in", ScreenRedaction.label("Sign in", "", "", isPassword = false))
        assertEquals("Search", ScreenRedaction.label("", "Search", "", isPassword = false))
        assertEquals("Email", ScreenRedaction.label("", "", "Email", isPassword = false))
        assertEquals("", ScreenRedaction.label("", "", "", isPassword = false))
        assertEquals("padded", ScreenRedaction.label("  padded  ", "", "", isPassword = false))
    }
}
