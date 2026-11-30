package com.mutya.ecodroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

val Graphite = Color(0xFF16181D)
val Mint = Color(0xFF34D399)
val Amber = Color(0xFFFBBF24)
val Coral = Color(0xFFF87171)
val Muted = Color(0xFF9CA3AF)

private val Colors = darkColorScheme(
    primary = Mint,
    onPrimary = Color(0xFF052E24),
    secondary = Color(0xFF86EFAC),
    background = Color(0xFF0D0F12),
    surface = Graphite,
    surfaceVariant = Color(0xFF252930),
    onSurface = Color(0xFFF5F6F7),
    onSurfaceVariant = Muted,
    error = Coral,
)

private val DefaultTypography = Typography()
private val EcoTypography = Typography(
    displayLarge = DefaultTypography.displayLarge.copy(fontFamily = FontFamily.SansSerif),
    headlineLarge = DefaultTypography.headlineLarge.copy(fontFamily = FontFamily.SansSerif),
    titleLarge = DefaultTypography.titleLarge.copy(fontFamily = FontFamily.SansSerif),
    bodyLarge = DefaultTypography.bodyLarge.copy(fontFamily = FontFamily.SansSerif),
)

@Composable
fun EcoDroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Colors,
        typography = EcoTypography,
        shapes = Shapes(
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
