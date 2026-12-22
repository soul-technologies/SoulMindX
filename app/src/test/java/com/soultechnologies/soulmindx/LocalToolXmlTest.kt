package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.ai.LocalToolSelection
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.integrations.local.LocalToolXml
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LFM3 writes tool calls as XML, so the app has to read that shape itself. These are the cases
 * that decide whether a real model's answer becomes an action or a wall of text.
 */
class LocalToolXmlTest {

    private val weather = ToolSpec(
        name = "get_weather",
        description = "The weather for a city.",
        parametersJson = """{"type":"object","properties":{"city":{"type":"string"},"unit":{"type":"string"}},"required":["city"]}""",
    )
    private val torch = ToolSpec(
        name = "flashlight",
        description = "Turn the torch on.",
        parametersJson = """{"type":"object","properties":{}}""",
    )

    private fun calls(text: String, tools: List<ToolSpec> = listOf(weather, torch)): List<com.soultechnologies.soulmindx.ai.ToolCall> =
        (LocalToolXml.parse(text, tools) as LocalToolXml.Parsed.Calls).calls

    private fun refused(text: String, tools: List<ToolSpec> = listOf(weather, torch)): String =
        (LocalToolXml.parse(text, tools) as LocalToolXml.Parsed.Refused).reason

    @Test
    fun aCallWithTwoParametersKeepsBoth() {
        val text = """
            <tool_call>
            <function=get_weather>
            <parameter=city>
            Paris
            </parameter>
            <parameter=unit>
            celsius
            </parameter>
            </function>
            </tool_call>
        """.trimIndent()
        val call = calls(text).single()
        assertEquals("get_weather", call.name)
        val arguments = Json.parseToJsonElement(call.argumentsJson).jsonObject
        assertEquals("Paris", arguments["city"]!!.jsonPrimitive.content)
        assertEquals("celsius", arguments["unit"]!!.jsonPrimitive.content)
    }

    @Test
    fun aCallWithNoParametersIsAnEmptyObject() {
        val call = calls("<tool_call><function=flashlight></function></tool_call>").single()
        assertEquals("flashlight", call.name)
        assertEquals(0, Json.parseToJsonElement(call.argumentsJson).jsonObject.size)
    }

    @Test
    fun aNumberStaysANumber() {
        val counting = ToolSpec(
            name = "get_weather",
            description = "The weather for a city.",
            parametersJson = """{"type":"object","properties":{"city":{"type":"string"}}}""",
        )
        val call = calls("<tool_call><function=get_weather><parameter=city>42</parameter></function></tool_call>", listOf(counting)).single()
        val city = Json.parseToJsonElement(call.argumentsJson).jsonObject["city"]!!.jsonPrimitive
        assertFalse("a bare number must not become text", city.isString)
        assertEquals("42", city.content)
    }

    @Test
    fun twoCallsInOneAnswerBothComeBack() {
        val text = "<tool_call><function=flashlight></function></tool_call>\n" +
            "<tool_call><function=get_weather><parameter=city>Paris</parameter></function></tool_call>"
        assertEquals(listOf("flashlight", "get_weather"), calls(text).map { it.name })
    }

    @Test
    fun anUnclosedCallIsRefusedRatherThanHalfApplied() {
        val reason = refused("<tool_call>\n<function=get_weather>\n<parameter=city>Paris")
        assertTrue(reason, reason.contains("never closed"))
    }

    @Test
    fun aToolTheAppDoesNotOfferIsRefused() {
        val reason = refused("<tool_call><function=rm_rf></function></tool_call>")
        assertTrue(reason, reason.contains("rm_rf"))
    }

    @Test
    fun aCallMissingARequiredParameterIsRefused() {
        val reason = refused("<tool_call><function=get_weather><parameter=unit>celsius</parameter></function></tool_call>")
        assertTrue(reason, reason.contains("missing city"))
    }

    @Test
    fun plainWordsAreNotACall() {
        assertEquals(LocalToolXml.Parsed.None, LocalToolXml.parse("I opened SoulTerm X for you.", listOf(weather)))
    }

    @Test
    fun theCallIsNotLeftInTheWordsHeReads() {
        val text = "Let me check.\n<tool_call><function=get_weather><parameter=city>Paris</parameter></function></tool_call>"
        assertEquals("Let me check.", LocalToolXml.strip(text))
    }

    @Test
    fun theToolsFollowTheRequest() {
        val specs = listOf(
            ToolSpec("open_app", "Open an installed app by name.", "{}"),
            ToolSpec("create_reminder", "Create a reminder.", "{}"),
            ToolSpec("write_file", "Write a file.", "{}"),
            ToolSpec("screen_read", "Read what is on the screen.", "{}"),
            ToolSpec("screen_tap", "Tap something on the screen.", "{}"),
            ToolSpec("run_shell", "Run a shell command.", "{}"),
            ToolSpec("dial", "Dial a phone number.", "{}"),
            ToolSpec("flashlight", "Turn the torch on or off.", "{}"),
            ToolSpec("volume", "Set the media volume.", "{}"),
        )
        val open = LocalToolSelection.forRequest("open soultermx", specs, LocalToolSelection.chatOrder()).map { it.name }
        assertTrue(open.toString(), open.contains("open_app"))
        assertFalse(open.toString(), open.contains("run_shell"))

        // A screen action always brings the ability to read the screen with it.
        val tap = LocalToolSelection.forRequest("tap the second button", specs, LocalToolSelection.chatOrder()).map { it.name }
        assertTrue(tap.toString(), tap.contains("screen_tap"))
        assertTrue(tap.toString(), tap.contains("screen_read"))

        val reminder = LocalToolSelection.forRequest("\u0641\u0643\u0631\u0646\u064a \u0623\u0634\u062a\u0631\u064a \u0644\u0628\u0646", specs, LocalToolSelection.chatOrder()).map { it.name }
        assertTrue(reminder.toString(), reminder.contains("create_reminder"))

        // Nothing matched: the eight that cover a phone, never an empty set.
        val nothing = LocalToolSelection.forRequest("hello there", specs, LocalToolSelection.chatOrder())
        assertEquals(LocalToolSelection.LIMIT, nothing.size)
        assertTrue(nothing.any { it.name == "open_app" })
    }

    @Test
    fun theToolSetForAPhoneModelIsSmallAndOrdered() {
        val specs = listOf("list_files", "read_file", "run_shell", "open_app", "dial", "flashlight", "volume")
            .map { ToolSpec(it, it, "{}") }
        // Seven fits: nothing is dropped.
        assertEquals(7, LocalToolSelection.select(specs, LocalToolSelection.chatOrder()).size)

        val many = (0 until 20).map { ToolSpec("tool$it", "t", "{}") } +
            listOf(ToolSpec("open_app", "t", "{}"), ToolSpec("dial", "t", "{}"))
        val chosen = LocalToolSelection.select(many, LocalToolSelection.chatOrder())
        assertEquals(LocalToolSelection.LIMIT, chosen.size)
        assertEquals(listOf("open_app", "dial"), chosen.take(2).map { it.name })
    }
}
