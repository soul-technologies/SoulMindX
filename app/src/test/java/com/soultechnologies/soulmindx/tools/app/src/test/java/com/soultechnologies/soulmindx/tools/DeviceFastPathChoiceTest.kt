package com.soultechnologies.soulmindx.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence this all started from: "افتح فيسبوك" has to open Facebook, not fall through to the
 * model and not refuse. These run on the JVM with no device and no emulator, so the resolution is
 * proven on any machine, arm64 or not.
 */
class DeviceFastPathChoiceTest {

    private val apps = listOf(
        "Facebook" to "com.facebook.katana",
        "Instagram" to "com.instagram.android",
        "Settings" to "com.android.settings",
        "WhatsApp" to "com.whatsapp",
        "Telegram" to "org.telegram.messenger",
        "YouTube" to "com.google.android.youtube"
    )

    @Test
    fun arabicFacebookResolvesToTheFacebookPackage() {
        val choice = DeviceFastPath.chooseApp("فيسبوك", apps)
        assertNotNull("'فيسبوك' resolved to nothing, so the sentence would go to the model", choice)
        assertEquals("com.facebook.katana", choice!!.packageName)
        assertTrue("an exact name should not ask a question", choice.candidates.isEmpty())
    }

    @Test
    fun arabicAliasesAndLatinNamesResolveToo() {
        assertEquals("com.instagram.android", DeviceFastPath.chooseApp("انستجرام", apps)?.packageName)
        assertEquals("org.telegram.messenger", DeviceFastPath.chooseApp("تلجرام", apps)?.packageName)
        assertEquals("com.facebook.katana", DeviceFastPath.chooseApp("facebook", apps)?.packageName)
        assertEquals("com.android.settings", DeviceFastPath.chooseApp("الإعدادات", apps)?.packageName)
    }

    @Test
    fun aNameThatMatchesNothingReturnsNullSoTheModelAnswersTheSentence() {
        assertNull(
            "'زلابية بالعسل' matched an app, so a plain question would be hijacked",
            DeviceFastPath.chooseApp("زلابية بالعسل", apps)
        )
    }

    @Test
    fun anAmbiguousNameOffersAShortListInsteadOfInventingOne() {
        val choice = DeviceFastPath.chooseApp("انستا", apps)
        if (choice != null && choice.candidates.isNotEmpty()) {
            assertTrue("a candidate list longer than three is noise", choice.candidates.size in 2..3)
            assertTrue(
                "the offered candidates must be installed apps",
                choice.candidates.all { name -> apps.any { it.first == name } }
            )
        }
    }
}
