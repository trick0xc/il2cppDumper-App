package com.trickhook.il2cppdumper

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Paleta escura em verde, no estilo do app da Expensify. */
private object Palette {
    val background = Color(0xFF061B09)
    val surface = Color(0xFF072419)
    val surfaceHigh = Color(0xFF0A2E25)
    val border = Color(0xFF1A3D32)
    val green = Color(0xFF03D47C)
    val greenDark = Color(0xFF002E22)
    val text = Color(0xFFE7ECE9)
    val textSupporting = Color(0xFFAFBBB0)
    val danger = Color(0xFFF25730)
}

private val colors = darkColorScheme(
    primary = Palette.green,
    onPrimary = Palette.greenDark,
    primaryContainer = Palette.border,
    onPrimaryContainer = Palette.green,
    secondary = Palette.green,
    onSecondary = Palette.greenDark,
    secondaryContainer = Palette.border,
    onSecondaryContainer = Palette.green,
    tertiary = Palette.textSupporting,
    background = Palette.background,
    onBackground = Palette.text,
    surface = Palette.background,
    onSurface = Palette.text,
    surfaceVariant = Palette.surfaceHigh,
    onSurfaceVariant = Palette.textSupporting,
    surfaceContainerLowest = Palette.background,
    surfaceContainerLow = Palette.surface,
    surfaceContainer = Palette.surface,
    surfaceContainerHigh = Palette.surfaceHigh,
    surfaceContainerHighest = Palette.surfaceHigh,
    outline = Palette.border,
    outlineVariant = Palette.border,
    error = Palette.danger,
    onError = Palette.text
)

// Botoes em pilula e cartoes bem arredondados.
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val typography = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Bold)
    )
}

@Composable
fun DumperTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = typography, content = content)
}
