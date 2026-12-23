package com.soultechnologies.soulmindx.ui.components
import kotlinx.serialization.decodeFromString
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.core.ToolActivity
import com.soultechnologies.soulmindx.ui.components.LtrText

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.soultechnologies.soulmindx.core.MessageRole
import com.soultechnologies.soulmindx.data.db.MessageEntity
import com.soultechnologies.soulmindx.ui.theme.JetBrainsMonoFontFamily
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.ui.i18n.t
import androidx.compose.ui.platform.testTag

@Composable
fun MessageBubble(
    message: MessageEntity,
    collapseThinkingByDefault: Boolean,
    showHandoffToCode: Boolean,
    isLastAssistant: Boolean,
    onToggleSave: () -> Unit,
    onRegenerate: () -> Unit,
    onHandoffToCode: () -> Unit,
    onCopied: () -> Unit,
    onSpeak: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val isUser = message.role == MessageRole.USER.name
    val clipboard = LocalClipboardManager.current
    // An on-device turn that was given tools and called none answered in words. The note is
    // worked out here, not baked into the stored text, so it follows the chosen language.
    val localAnsweredWithoutTool = !isUser &&
        message.modelUsed.startsWith(ProviderKind.ON_DEVICE.displayName) &&
        message.toolsJson.trim().let { it.isEmpty() || it == "[]" }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        if (!isUser && message.thinking.isNotBlank()) {
            ThinkingAccordion(
                thinking = message.thinking,
                durationMs = message.thinkingMs,
                initiallyCollapsed = collapseThinkingByDefault
            )
            Spacer(Modifier.height(6.dp))
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = when {
                    message.isError -> MaterialTheme.colorScheme.errorContainer
                    isUser -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainer
                }
            ),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 6.dp,
                bottomEnd = if (isUser) 6.dp else 18.dp
            ),
            modifier = Modifier.widthIn(max = 560.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                if (message.isError) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Provider notice",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }

                SelectionContainer {
                    FormattedMessageText(
                        text = message.text,
                        textColor = when {
                            message.isError -> MaterialTheme.colorScheme.onErrorContainer
                            isUser -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                }

                if (!isUser && (message.modelUsed.isNotBlank() || message.latencyMs > 0L)) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (message.modelUsed.isNotBlank()) {
                            Text(
                                text = message.modelUsed,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (message.latencyMs > 0L) {
                            Text(
                                text = String.format(java.util.Locale.US, "%.1fs", message.latencyMs / 1000f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (message.tokenEstimate > 0) {
                            Text(
                                text = "~${message.tokenEstimate} tok",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        val toolTrace = remember(message.toolsJson) {
            runCatching {
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                    .decodeFromString<List<ToolActivity>>(message.toolsJson)
            }.getOrDefault(emptyList())
        }
        if (!isUser && toolTrace.isNotEmpty()) {
            ToolTrace(toolTrace)
        }

        if (localAnsweredWithoutTool) {
            Text(
                text = t(
                    "This local model answered in words and called no tool. " +
                        "Small on-device models often cannot use tools; switch to Gemini to make the app act. " +
                        "A small model that does call tools is Qwen 2.5 1.5B - download it in Tools - GGUF."
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 6.dp, start = 4.dp, end = 4.dp)
                    .testTag("local_no_tool_note")
            )
        }

        if (!isUser) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 2.dp)
            ) {
                IconButton(onClick = {
                    clipboard.setText(AnnotatedString(message.text))
                    onCopied()
                }) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = t("Copy reply"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (onSpeak != null) {
                    IconButton(onClick = onSpeak) {
                        Icon(
                            Icons.Default.VolumeUp,
                            contentDescription = t("Listen to this reply"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = onToggleSave) {
                    Icon(
                        if (message.isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        contentDescription = if (message.isSaved) t("Remove bookmark") else t("Save answer"),
                        tint = if (message.isSaved) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (isLastAssistant) {
                    IconButton(onClick = onRegenerate) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = t("Regenerate reply"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (showHandoffToCode && !message.isError) {
                    IconButton(onClick = onHandoffToCode) {
                        Icon(
                            Icons.Default.Terminal,
                            contentDescription = t("Continue in Code"),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ThinkingAccordion(
    thinking: String,
    durationMs: Long,
    initiallyCollapsed: Boolean,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyCollapsed) { mutableStateOf(!initiallyCollapsed) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .widthIn(max = 560.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (durationMs > 0L) "Thought • ${String.format(java.util.Locale.US, "%.1fs", durationMs / 1000f)}" else "Thinking…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse thinking" else "Expand thinking",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = thinking,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun FormattedMessageText(text: String, textColor: androidx.compose.ui.graphics.Color) {
    val segments = remember(text) { splitCodeFences(text) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        segments.forEach { (isCode, chunk) ->
            if (isCode) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LtrText(
                        text = chunk.trimEnd(),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            } else {
                Text(
                    text = chunk.trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = textColor
                )
            }
        }
    }
}

private fun splitCodeFences(raw: String): List<Pair<Boolean, String>> {
    val lines = raw.lines()
    val result = mutableListOf<Pair<Boolean, String>>()
    val buf = StringBuilder()
    var inCode = false
    lines.forEach { line ->
        if (line.trimStart().startsWith("```")) {
            if (buf.isNotEmpty()) {
                result.add(inCode to buf.toString())
                buf.clear()
            }
            inCode = !inCode
        } else {
            buf.appendLine(line)
        }
    }
    if (buf.isNotEmpty()) result.add(inCode to buf.toString())
    return if (result.isEmpty()) listOf(false to raw) else result
}

/**
 * What a run actually did, under the reply.
 *
 * A Code turn used to show a progress bar and then text, with no record of the file it wrote or
 * the command it ran - the activity was collected and stored but never shown. Two lines are
 * visible, the rest behind a tap, so a long run does not push the answer off the screen.
 */
@Composable
private fun ToolTrace(tools: List<ToolActivity>) {
    var expanded by remember { mutableStateOf(false) }
    val shown = if (expanded) tools else tools.take(2)
    Column(
        modifier = Modifier
            .padding(top = 6.dp, start = 4.dp, end = 4.dp)
            .testTag("tool_trace"),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            t("What it did"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        shown.forEach { tool ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (tool.isError) Icons.Default.ErrorOutline else Icons.Default.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = if (tool.isError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    tool.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (tool.isError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface
                )
                if (tool.target.isNotBlank()) {
                    Spacer(Modifier.width(5.dp))
                    LtrText(
                        text = tool.target,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            if (expanded && tool.summary.isNotBlank()) {
                LtrText(
                    text = tool.summary.lineSequence().take(3).joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 18.dp)
                )
            }
        }
        if (tools.size > 2) {
            Text(
                if (expanded) t("Hide") else tf("Show all (%s)", tools.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { expanded = !expanded }
            )
        }
    }
}
