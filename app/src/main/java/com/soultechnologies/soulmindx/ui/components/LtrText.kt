package com.soultechnologies.soulmindx.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit

/**
 * A value that reads left to right, inside a screen that reads right to left.
 *
 * The whole tree flips to RTL when he picks Arabic, which is right for sentences and wrong for
 * anything with its own direction: code, a shell command and its output, a hash, a URL, JSON.
 * Those used to reorder themselves in the middle of an Arabic screen - a path split in two, a
 * hash read from the wrong end. This keeps the line itself LTR while the labels around it stay
 * Arabic.
 */
@Composable
fun LtrText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    color: Color = Color.Unspecified,
    fontFamily: FontFamily? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE
) {
    val base = style.copy(
        fontFamily = fontFamily ?: style.fontFamily,
        fontSize = if (fontSize == TextUnit.Unspecified) style.fontSize else fontSize,
        textDirection = TextDirection.Ltr
    )
    val resolved = if (color == Color.Unspecified) base else base.copy(color = color)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(text = text, modifier = modifier, style = resolved, maxLines = maxLines)
    }
}
