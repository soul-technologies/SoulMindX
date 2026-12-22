package com.soultechnologies.soulmindx.tools
import com.soultechnologies.soulmindx.ui.i18n.t

import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolRegistry
import com.soultechnologies.soulmindx.ai.ToolResult
import com.soultechnologies.soulmindx.ai.ToolSchema
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.ai.parseToolArguments
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.reminder.ReminderMode
import com.soultechnologies.soulmindx.reminder.ReminderScheduler
import com.soultechnologies.soulmindx.reminder.ReminderStore
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The reminder tool: the only way a reminder gets created from chat, and it runs through the
 * same approval gate as every other tool, so nothing is scheduled until he taps.
 */
class ReminderTools(
    private val store: ReminderStore,
    private val scheduler: ReminderScheduler
) : ToolPlugin {

    override fun register(
        registry: ToolRegistry,
        projectFolder: String,
        permissionMode: PermissionMode
    ) {
        registry.register(
            ToolSpec(
                name = "create_reminder",
                description = "Set a reminder for Ahmed. After in_minutes it arrives either like a " +
                    "phone call that covers the screen and rings (mode 'call'), or as a plain " +
                    "notification (mode 'notification'). If he answers the call, the reminder is " +
                    "spoken aloud in his chosen voice.",
                parametersJson = ToolSchema.obj(
                    "title" to ToolSchema.string("What to remind him about, in his own words"),
                    "in_minutes" to ToolSchema.integer("Minutes from now until the reminder"),
                    "mode" to ToolSchema.string(
                        "How it should arrive; leave it out to use his default",
                        enum = listOf("call", "notification")
                    ),
                    required = listOf("title", "in_minutes")
                )
            )
        ) { call: ToolCall ->
            val args = parseToolArguments(call.argumentsJson)
            val title = args.stringArg("title")
            val minutes = (args["in_minutes"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
            val mode = args.stringArg("mode")?.let { ReminderMode.from(it) } ?: store.defaultMode()
            when {
                title.isNullOrBlank() ->
                    ToolResult(call.id, "create_reminder", "Missing title.", isError = true)
                minutes == null || minutes <= 0.0 ->
                    ToolResult(call.id, "create_reminder", "Missing or invalid in_minutes.", isError = true)
                else -> {
                    val at = System.currentTimeMillis() + (minutes * 60_000.0).toLong()
                    val reminder = store.add(title, at, mode)
                    val scheduled = scheduler.schedule(reminder)
                    ToolResult(
                        call.id,
                        "create_reminder",
                        buildString {
                            append("Reminder set for ")
                            append(reminder.timeLabel())
                            append(" as ")
                            append(t(reminder.mode.label))
                            append(". ")
                            if (scheduled) {
                                append("The alarm is scheduled.")
                            } else {
                                append("The system refused the alarm, so it will not fire on its own.")
                            }
                        },
                        isError = !scheduled
                    )
                }
            }
        }
    }
}
