package com.gemini.explorer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

object Gx {
    val Black = Color(0xFF03040A)
    val Navy = Color(0xFF0A1128)
    val Card = Color(0xFF101938)
    val CardBorder = Color(0xFF232F5C)
    val Purple = Color(0xFF8B5CF6)
    val Blue = Color(0xFF3B82F6)
    val Text = Color(0xFFE8ECFF)
    val Muted = Color(0xFF8E9ACB)
    val Ok = Color(0xFF34D399)
    val Warn = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)

    val Background: Brush get() = Brush.verticalGradient(listOf(Black, Navy))
    val Accent: Brush get() = Brush.horizontalGradient(listOf(Purple, Blue))
}

private val GxScheme = darkColorScheme(
    primary = Gx.Purple,
    onPrimary = Color.White,
    secondary = Gx.Blue,
    background = Gx.Black,
    onBackground = Gx.Text,
    surface = Gx.Card,
    onSurface = Gx.Text,
    surfaceVariant = Gx.Navy,
    onSurfaceVariant = Gx.Muted,
    error = Gx.Error,
    outline = Gx.CardBorder
)

@Composable
fun GeminiExplorerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = GxScheme, typography = Typography(), content = content)
}
