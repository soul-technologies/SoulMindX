package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.integrations.local.LocalSelfTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The self-test card's verdict, decided here so it can be checked without a phone: a call that
 * came through, a call missing its argument, a model that answered in words, and a run that
 * failed.
 */
class LocalSelfTestTest {

    @Test
    fun aCallThatCameThroughIsReportedWithItsArguments() {
        val result = LocalSelfTest.read(
            calls = listOf(ToolCall("id-1", "echo", """{"text":"soulmind"}""")),
            text = "",
            seconds = 12.5,
            decodePerSecond = 4.2,
        )
        assertEquals(LocalSelfTest.Outcome.CALLED, result.outcome)
        assertEquals("echo", result.tool)
        assertTrue(result.argumentsOk)
        assertTrue(result.arguments, result.arguments.contains("text = soulmind"))
        assertEquals(12.5, result.seconds, 0.001)
        assertEquals(4.2, result.decodePerSecond, 0.001)
    }

    @Test
    fun aCallWithoutTheRequiredArgumentIsMarkedUnusable() {
        val result = LocalSelfTest.read(
            calls = listOf(ToolCall("id-2", "echo", "{}")),
            text = "",
            seconds = 9.0,
            decodePerSecond = 3.0,
        )
        assertEquals(LocalSelfTest.Outcome.CALLED, result.outcome)
        assertFalse("an empty call must not be called usable", result.argumentsOk)
    }

    @Test
    fun anAnswerInWordsIsReportedAsNoCallWithWhatItSaid() {
        val result = LocalSelfTest.read(
            calls = emptyList(),
            text = "I have called the echo tool for you.",
            seconds = 20.0,
            decodePerSecond = 2.5,
        )
        assertEquals(LocalSelfTest.Outcome.NO_CALL, result.outcome)
        assertEquals("I have called the echo tool for you.", result.said)
        assertEquals(2.5, result.decodePerSecond, 0.001)
    }

    @Test
    fun aFailedRunCarriesTheEngineMessage() {
        val result = LocalSelfTest.read(
            calls = emptyList(),
            text = "",
            seconds = 1.0,
            decodePerSecond = 0.0,
            failure = "Could not load this model.",
        )
        assertEquals(LocalSelfTest.Outcome.ERROR, result.outcome)
        assertEquals("Could not load this model.", result.error)
    }

    @Test
    fun theTestToolIsHarmlessAndAsksForOneText() {
        val tool = LocalSelfTest.tools.single()
        assertEquals("echo", tool.name)
        assertTrue(tool.parametersJson.contains("\"required\":[\"text\"]"))
        assertTrue(LocalSelfTest.PROMPT.contains("echo"))
    }
}
