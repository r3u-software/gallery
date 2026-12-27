package com.example.gallery.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// The same palette as the web dashboard (app/src/main/assets/web/css/styles.css), so the app and the
// browser look like one product. Light and dark follow the phone's theme.
private val LightColors = lightColorScheme(
    primary = Color(0xFF4361EE),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE3E8FD),
    onPrimaryContainer = Color(0xFF1B2A7A),
    background = Color(0xFFF6F6F3),
    onBackground = Color(0xFF1B1C1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1C1F),
    surfaceVariant = Color(0xFFEEEEEA),
    onSurfaceVariant = Color(0xFF6A6D75),
    outline = Color(0xFFE3E3DE),
    outlineVariant = Color(0xFFE3E3DE),
    error = Color(0xFFD63A3A),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8099FF),
    onPrimary = Color(0xFF0A0D1F),
    primaryContainer = Color(0xFF2A3263),
    onPrimaryContainer = Color(0xFFDCE2FF),
    background = Color(0xFF101113),
    onBackground = Color(0xFFECECEE),
    surface = Color(0xFF18191C),
    onSurface = Color(0xFFECECEE),
    surfaceVariant = Color(0xFF232428),
    onSurfaceVariant = Color(0xFF9B9EA7),
    outline = Color(0xFF2B2C31),
    outlineVariant = Color(0xFF2B2C31),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF1A0707),
)

private val GalleryShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Material 3 with the dashboard's colors and rounded shapes. */
@Composable
fun GalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = GalleryShapes,
        content = content,
    )
}
