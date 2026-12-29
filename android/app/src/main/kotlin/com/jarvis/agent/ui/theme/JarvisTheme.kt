package com.jarvis.agent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Primary JARVIS LIVE pure OLED black-and-silver design palette (mandatory design reference).
 */
object JarvisLiveColors {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF0D0F12)
    val Card = Color(0xFF121418)
    val CardElevated = Color(0xFF1A1D23)
    val Hairline = Color(0xFF23262C)
    val CardBorder = Color(0xFF2E323A)
    val SilverBright = Color(0xFFF3F5F8)
    val Silver = Color(0xFFD0D6DE)
    val SilverMuted = Color(0xFF8E95A0)
    val SilverDim = Color(0xFF5A606A)
    val ReadyGreen = Color(0xFF22C55E)
    val Amber = Color(0xFFF59E0B)
    val Crimson = Color(0xFFEF4444)
    val ButtonTextDark = Color(0xFF0A0B0D)
}

/**
 * Retained aliases so existing Advanced tools / DevCC screens continue compiling cleanly.
 */
object JarvisColors {
    val Void = JarvisLiveColors.Black
    val Surface = JarvisLiveColors.Surface
    val SurfaceElevated = JarvisLiveColors.CardElevated
    val Border = JarvisLiveColors.Hairline
    val Cyan = JarvisLiveColors.SilverBright
    val Emerald = JarvisLiveColors.ReadyGreen
    val Amber = JarvisLiveColors.Amber
    val Crimson = JarvisLiveColors.Crimson
    val CrimsonDark = Color(0xFF2A0C0C)
    val TextPrimary = JarvisLiveColors.SilverBright
    val TextSecondary = JarvisLiveColors.SilverMuted
}

private val JarvisColorScheme = darkColorScheme(
    primary = JarvisLiveColors.SilverBright,
    onPrimary = JarvisLiveColors.ButtonTextDark,
    secondary = JarvisLiveColors.ReadyGreen,
    tertiary = JarvisLiveColors.Silver,
    background = JarvisLiveColors.Black,
    surface = JarvisLiveColors.Surface,
    surfaceVariant = JarvisLiveColors.Card,
    onBackground = JarvisLiveColors.SilverBright,
    onSurface = JarvisLiveColors.SilverBright,
    onSurfaceVariant = JarvisLiveColors.SilverMuted,
    error = JarvisLiveColors.Crimson,
    outline = JarvisLiveColors.CardBorder
)

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = JarvisColorScheme, content = content)
}
