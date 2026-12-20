package com.soultechnologies.soulmindx.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soultechnologies.soulmindx.R
import com.soultechnologies.soulmindx.core.ThemeMode
import com.soultechnologies.soulmindx.core.ThemePalette

val SpaceGroteskFontFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold),
)

val InterFontFamily = FontFamily(
    Font(R.font.inter, FontWeight.Normal),
    Font(R.font.inter, FontWeight.Medium),
    Font(R.font.inter, FontWeight.SemiBold),
    Font(R.font.inter, FontWeight.Bold),
)

val JetBrainsMonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
)

val SoulMindXTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

val SoulMindXShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

fun ThemePalette.accentColor(): Color = when (this) {
    ThemePalette.FOREST -> Color(0xFF3DDC84)
    ThemePalette.BLUE -> Color(0xFF5CAEFF)
    ThemePalette.OCEAN -> Color(0xFF38BDF8)
    ThemePalette.INDIGO -> Color(0xFF818CF8)
    ThemePalette.LAVENDER -> Color(0xFFA78BFA)
    ThemePalette.ORCHID -> Color(0xFFE879F9)
    ThemePalette.ROSE -> Color(0xFFFB7185)
    ThemePalette.CORAL -> Color(0xFFFF8A65)
    ThemePalette.AMBER -> Color(0xFFFBBF24)
    ThemePalette.LIME -> Color(0xFFA3E635)
    ThemePalette.TEAL -> Color(0xFF2DD4BF)
    ThemePalette.SLATE -> Color(0xFF94A3B8)
}

private fun buildDarkScheme(palette: ThemePalette): ColorScheme {
    val accent = palette.accentColor()
    return darkColorScheme(
        primary = accent,
        onPrimary = Color(0xFF0A140E),
        primaryContainer = accent.copy(alpha = 0.18f),
        onPrimaryContainer = accent,
        secondary = Color(0xFF9BA3B0),
        onSecondary = Color(0xFF14161A),
        secondaryContainer = Color(0xFF24272F),
        onSecondaryContainer = Color(0xFFE5E8EE),
        tertiary = Color(0xFF64D2FF),
        onTertiary = Color(0xFF071B24),
        background = Color(0xFF121215),
        onBackground = Color(0xFFF2F4F7),
        surface = Color(0xFF17181C),
        onSurface = Color(0xFFF2F4F7),
        surfaceVariant = Color(0xFF22242B),
        onSurfaceVariant = Color(0xFFA0A7B4),
        surfaceContainerLowest = Color(0xFF0E0F12),
        surfaceContainerLow = Color(0xFF17181C),
        surfaceContainer = Color(0xFF1D1F25),
        surfaceContainerHigh = Color(0xFF24272F),
        surfaceContainerHighest = Color(0xFF2D313B),
        outline = Color(0xFF343844),
        outlineVariant = Color(0xFF262932),
        error = Color(0xFFFF6B6B),
        onError = Color(0xFF2A0909),
        errorContainer = Color(0xFF3D1A1A),
        onErrorContainer = Color(0xFFFFB4AB)
    )
}

private fun buildLightScheme(palette: ThemePalette): ColorScheme {
    val accent = palette.accentColor()
    val deepAccent = accent.copy(
        red = accent.red * 0.58f,
        green = accent.green * 0.65f,
        blue = accent.blue * 0.58f
    )
    return lightColorScheme(
        primary = deepAccent,
        onPrimary = Color.White,
        primaryContainer = accent.copy(alpha = 0.22f),
        onPrimaryContainer = Color(0xFF0D2016),
        secondary = Color(0xFF525A66),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE9EDF2),
        onSecondaryContainer = Color(0xFF1C2026),
        background = Color(0xFFF6F7F9),
        onBackground = Color(0xFF15171C),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF15171C),
        surfaceVariant = Color(0xFFECEFF4),
        onSurfaceVariant = Color(0xFF5B6370),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF8F9FB),
        surfaceContainer = Color(0xFFF1F3F6),
        surfaceContainerHigh = Color(0xFFEAECEF),
        surfaceContainerHighest = Color(0xFFE1E4E9),
        outline = Color(0xFFCFD5DE),
        outlineVariant = Color(0xFFE2E6EC),
        error = Color(0xFFD93838),
        onError = Color.White,
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002)
    )
}

@Composable
fun SoulMindXTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    palette: ThemePalette = ThemePalette.FOREST,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (useDark) buildDarkScheme(palette) else buildLightScheme(palette),
        typography = SoulMindXTypography,
        shapes = SoulMindXShapes,
        content = content
    )
}
