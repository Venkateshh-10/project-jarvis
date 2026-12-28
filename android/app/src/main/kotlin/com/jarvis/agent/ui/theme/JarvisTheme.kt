package com.jarvis.agent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object JarvisColors {
    val Void = Color(0xFF070B12)
    val Surface = Color(0xFF0E1524)
    val SurfaceElevated = Color(0xFF141E32)
    val Border = Color(0xFF1E2D4A)
    val Cyan = Color(0xFF00E5FF)
    val Emerald = Color(0xFF10B981)
    val Amber = Color(0xFFF59E0B)
    val Crimson = Color(0xFFEF4444)
    val CrimsonDark = Color(0xFF450A0A)
    val TextPrimary = Color(0xFFE2E8F0)
    val TextSecondary = Color(0xFF94A3B8)
}

private val JarvisColorScheme = darkColorScheme(
    primary = JarvisColors.Cyan,
    onPrimary = JarvisColors.Void,
    secondary = JarvisColors.Emerald,
    tertiary = JarvisColors.Amber,
    background = JarvisColors.Void,
    surface = JarvisColors.Surface,
    surfaceVariant = JarvisColors.SurfaceElevated,
    onBackground = JarvisColors.TextPrimary,
    onSurface = JarvisColors.TextPrimary,
    onSurfaceVariant = JarvisColors.TextSecondary,
    error = JarvisColors.Crimson,
    outline = JarvisColors.Border
)

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = JarvisColorScheme, content = content)
}
