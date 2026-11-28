package com.ainoise.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Tema oscuro y de poco brillo, pensado para usarse de noche.
private val NightColors = darkColorScheme(
    primary = Color(0xFF8FB4E8),
    onPrimary = Color(0xFF0B1B30),
    primaryContainer = Color(0xFF1F3A5F),
    onPrimaryContainer = Color(0xFFD6E4FA),
    secondary = Color(0xFF9DB7C9),
    tertiary = Color(0xFFE0B97A),
    background = Color(0xFF0B0E14),
    onBackground = Color(0xFFD5DAE3),
    surface = Color(0xFF0B0E14),
    onSurface = Color(0xFFD5DAE3),
    surfaceVariant = Color(0xFF1A2030),
    onSurfaceVariant = Color(0xFFA9B2C3),
    surfaceContainerHigh = Color(0xFF151B28),
    outline = Color(0xFF3A4458),
    error = Color(0xFFE5877F),
)

@Composable
fun AInoiseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = NightColors, content = content)
}
