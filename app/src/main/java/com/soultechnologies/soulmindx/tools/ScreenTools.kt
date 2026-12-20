package com.soultechnologies.soulmindx.tools

import com.soultechnologies.soulmindx.access.AppControlService
import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolRegistry
import com.soultechnologies.soulmindx.ai.ToolResult
import com.soultechnologies.soulmindx.ai.ToolSchema
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.ai.parseToolArguments
import com.soultechnologies.soulmindx.core.PermissionMode
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Acting inside other apps, through the accessibility service the user switched on.
 *
 * Each tool refuses in one plain sentence when the service is off, and a row index is
 * valid only for the read that produced it, so the model is told to read again instead
 * of tapping something that moved.
 */
class ScreenTools : ToolPlugin {

    override fun register(registry: ToolRegistry, projectFolder: String, permissionMode: PermissionMode) {
        if (AppControlService.instance == null) return

        registry.register(
            ToolSpec(
                name = "screen_read",
                description = "Read the screen in front of the user as a numbered list: index, role, label, what it accepts, and its box. Read before every tap or type; a new read renumbers everything.",
                parametersJson = ToolSchema.obj(
                    "limit" to ToolSchema.integer("Maximum rows to return. Default 200.")
                )
            )
        ) { call: ToolCall ->
            val service = AppControlService.instance
                ?: return@register refused(call, "screen_read")
            if (service.isStopped()) {
                return@register ToolResult(call.id, "screen_read", service.stoppedMessage(), isError = true)
            }
            service.beginAction()
            val limit = parseToolArguments(call.argumentsJson)["limit"]?.jsonPrimitive?.intOrNull ?: 200
            val rows = service.read(limit.coerceIn(20, 400))
            if (rows.isEmpty()) {
                ToolResult(call.id, "screen_read", "The screen is empty or the app does not expose its content.")
            } else {
                val body = buildString {
                    appendLine("app: ${service.foregroundPackage()}")
                    service.windows().forEach { appendLine(it) }
                    appendLine("index\trole\tlabel\taccepts\tbox")
                    rows.forEach { row ->
                        val flags = buildList {
                            if (row.clickable) add("tap")
                            if (row.editable) add("type")
                            if (row.scrollable) add("scroll")
                            row.checked?.let { add(if (it) "checked" else "unchecked") }
                        }
                        val box = "${row.bounds.left},${row.bounds.top} ${row.bounds.width()}x${row.bounds.height()}"
                        appendLine("${row.index}\t${row.role}\t${row.label.ifEmpty { "(no label)" }}\t${flags.joinToString(",")}\t$box")
                    }
                }.trim()
                ToolResult(call.id, "screen_read", body)
            }
        }

        registry.register(
            ToolSpec(
                name = "screen_tap",
                description = "Tap one row from the last screen_read, by its index, or tap the first row whose label contains a text. Read again after the screen changes.",
                parametersJson = ToolSchema.obj(
                    "index" to ToolSchema.integer("Row index from the last screen_read."),
                    "text" to ToolSchema.string("Tap the first row whose label contains this text, when no index is given.")
                )
            )
        ) { call: ToolCall ->
            val service = AppControlService.instance
                ?: return@register refused(call, "screen_tap")
            if (service.isStopped()) {
                return@register ToolResult(call.id, "screen_tap", service.stoppedMessage(), isError = true)
            }
            service.beginAction()
            val args = parseToolArguments(call.argumentsJson)
            val index = args["index"]?.jsonPrimitive?.intOrNull
            val text = args.stringArg("text").orEmpty().trim()
            val row = when {
                index != null -> service.node(index)
                text.isNotEmpty() -> {
                    service.read()
                    (0 until 400).mapNotNull { service.node(it) }
                        .firstOrNull { it.label.contains(text, ignoreCase = true) }
                }
                else -> null
            } ?: return@register ToolResult(
                call.id, "screen_tap", "No row matches. Run screen_read again and use a current index.", isError = true
            )
            val error = service.tap(row)
            if (error == null) {
                ToolResult(call.id, "screen_tap", "Tapped ${row.index}: ${row.label.ifEmpty { row.role }}")
            } else {
                ToolResult(call.id, "screen_tap", error, isError = true)
            }
        }

        registry.register(
            ToolSpec(
                name = "screen_type",
                description = "Type into a field row from the last screen_read. Sets the whole text of that field. Read again afterwards to confirm what the app shows.",
                parametersJson = ToolSchema.obj(
                    "index" to ToolSchema.integer("Row index of the field from the last screen_read."),
                    "text" to ToolSchema.string("Text to put in the field."),
                    required = listOf("index", "text")
                )
            )
        ) { call: ToolCall ->
            val service = AppControlService.instance
                ?: return@register refused(call, "screen_type")
            if (service.isStopped()) {
                return@register ToolResult(call.id, "screen_type", service.stoppedMessage(), isError = true)
            }
            service.beginAction()
            val args = parseToolArguments(call.argumentsJson)
            val index = args["index"]?.jsonPrimitive?.intOrNull
            val text = args.stringArg("text").orEmpty()
            val row = index?.let { service.node(it) }
                ?: return@register ToolResult(call.id, "screen_type", "No such row. Run screen_read again.", isError = true)
            val error = service.type(row, text)
            if (error == null) {
                ToolResult(call.id, "screen_type", "Typed into ${row.index}: ${row.label.ifEmpty { row.role }}")
            } else {
                ToolResult(call.id, "screen_type", error, isError = true)
            }
        }

        registry.register(
            ToolSpec(
                name = "screen_scroll",
                description = "Scroll the current screen forward or backward.",
                parametersJson = ToolSchema.obj(
                    "direction" to ToolSchema.string("Which way to scroll", enum = listOf("forward", "backward"))
                )
            )
        ) { call: ToolCall ->
            val service = AppControlService.instance
                ?: return@register refused(call, "screen_scroll")
            if (service.isStopped()) {
                return@register ToolResult(call.id, "screen_scroll", service.stoppedMessage(), isError = true)
            }
            service.beginAction()
            val direction = parseToolArguments(call.argumentsJson).stringArg("direction") ?: "forward"
            val error = service.scroll(forward = direction != "backward")
            if (error == null) {
                ToolResult(call.id, "screen_scroll", "Scrolled $direction.")
            } else {
                ToolResult(call.id, "screen_scroll", error, isError = true)
            }
        }

        registry.register(
            ToolSpec(
                name = "screen_back",
                description = "Press the system back button.",
                parametersJson = ToolSchema.obj()
            )
        ) { call: ToolCall ->
            val service = AppControlService.instance
                ?: return@register refused(call, "screen_back")
            if (service.isStopped()) {
                return@register ToolResult(call.id, "screen_back", service.stoppedMessage(), isError = true)
            }
            service.beginAction()
            val error = service.back()
            if (error == null) {
                ToolResult(call.id, "screen_back", "Pressed back.")
            } else {
                ToolResult(call.id, "screen_back", error, isError = true)
            }
        }
    }

    private fun refused(call: ToolCall, tool: String) = ToolResult(
        call.id,
        tool,
        "App control is off. Turn it on in Settings, App control, and try again.",
        isError = true
    )
}
