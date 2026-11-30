package com.dhg0x.il2cppdumper

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Visual no estilo do Ekspensify: fundo branco (ou grafite no escuro), cartoes
 * lavanda-acinzentados, cantos bem arredondados e uma cor de destaque que o
 * usuario escolhe na aba Info.
 */
enum class Accent(val label: String, val light: Color, val dark: Color) {
    VIOLETA("Violeta", Color(0xFF7F3DFF), Color(0xFF8F57FF)),
    AZUL("Azul", Color(0xFF0077FF), Color(0xFF248AFF)),
    VERDE("Verde", Color(0xFF00A86B), Color(0xFF2AB784)),
    VERMELHO("Vermelho", Color(0xFFFD3C4A), Color(0xFFFD5662)),
    AMARELO("Amarelo", Color(0xFFFCAC12), Color(0xFFFCBB3C)),
    LARANJA("Laranja", Color(0xFFF47920), Color(0xFFF68B3D)),
    TEAL("Teal", Color(0xFF008080), Color(0xFF1A9A9A))
}

enum class ThemeMode(val label: String) { SISTEMA("Sistema"), CLARO("Claro"), ESCURO("Escuro") }

/** Preferencias de aparencia, guardadas no aparelho. */
class AppearanceSettings(context: Context) {
    private val prefs = context.getSharedPreferences("aparencia", Context.MODE_PRIVATE)

    var accent by mutableStateOf(
        runCatching { Accent.valueOf(prefs.getString("cor", null) ?: "") }.getOrDefault(Accent.VIOLETA)
    )
        private set

    var mode by mutableStateOf(
        runCatching { ThemeMode.valueOf(prefs.getString("modo", null) ?: "") }.getOrDefault(ThemeMode.SISTEMA)
    )
        private set

    fun choose(value: Accent) {
        accent = value
        prefs.edit().putString("cor", value.name).apply()
    }

    fun choose(value: ThemeMode) {
        mode = value
        prefs.edit().putString("modo", value.name).apply()
    }
}

private object Palette {
    // Claro
    val white = Color(0xFFFFFFFF)
    val card = Color(0xFFF1F1FA)
    val cardHigh = Color(0xFFE9E9F4)
    val border = Color(0xFFE0E2E9)
    val ink = Color(0xFF0D0E0F)
    val inkSoft = Color(0xFF91919F)

    // Escuro
    val night = Color(0xFF292934)
    val nightCard = Color(0xFF31313F)
    val nightCardHigh = Color(0xFF3A3A4A)
    val nightBorder = Color(0xFF464A4D)
    val paper = Color(0xFFFFFFFF)
    val paperSoft = Color(0xFFA5A5B4)

    val red = Color(0xFFFD3C4A)
}

private fun lightScheme(accent: Accent) = lightColorScheme(
    primary = accent.light,
    onPrimary = Palette.white,
    primaryContainer = lerp(Palette.white, accent.light, 0.14f),
    onPrimaryContainer = accent.light,
    secondary = accent.light,
    onSecondary = Palette.white,
    secondaryContainer = lerp(Palette.white, accent.light, 0.14f),
    onSecondaryContainer = accent.light,
    tertiary = Palette.inkSoft,
    background = Palette.white,
    onBackground = Palette.ink,
    surface = Palette.white,
    onSurface = Palette.ink,
    surfaceVariant = Palette.card,
    onSurfaceVariant = Palette.inkSoft,
    surfaceContainerLowest = Palette.white,
    surfaceContainerLow = Palette.card,
    surfaceContainer = Palette.card,
    surfaceContainerHigh = Palette.cardHigh,
    surfaceContainerHighest = Palette.cardHigh,
    outline = Palette.border,
    outlineVariant = Palette.border,
    error = Palette.red,
    onError = Palette.white
)

private fun darkScheme(accent: Accent) = darkColorScheme(
    primary = accent.dark,
    onPrimary = Palette.paper,
    primaryContainer = lerp(Palette.night, accent.dark, 0.25f),
    onPrimaryContainer = lerp(accent.dark, Palette.paper, 0.35f),
    secondary = accent.dark,
    onSecondary = Palette.paper,
    secondaryContainer = lerp(Palette.night, accent.dark, 0.25f),
    onSecondaryContainer = lerp(accent.dark, Palette.paper, 0.35f),
    tertiary = Palette.paperSoft,
    background = Palette.night,
    onBackground = Palette.paper,
    surface = Palette.night,
    onSurface = Palette.paper,
    surfaceVariant = Palette.nightCard,
    onSurfaceVariant = Palette.paperSoft,
    surfaceContainerLowest = Palette.night,
    surfaceContainerLow = Palette.nightCard,
    surfaceContainer = Palette.nightCard,
    surfaceContainerHigh = Palette.nightCardHigh,
    surfaceContainerHighest = Palette.nightCardHigh,
    outline = Palette.nightBorder,
    outlineVariant = Palette.nightBorder,
    error = Palette.red,
    onError = Palette.paper
)

// Botoes em pilula e cartoes bem arredondados, como no Ekspensify.
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** Inter (rsms/inter, SIL OFL 1.1), a mesma fonte do Ekspensify. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

private val typography = Typography().run {
    fun TextStyle.inter(weight: FontWeight? = null) = copy(fontFamily = Inter, fontWeight = weight ?: fontWeight)
    copy(
        displayLarge = displayLarge.inter(), displayMedium = displayMedium.inter(), displaySmall = displaySmall.inter(),
        headlineLarge = headlineLarge.inter(FontWeight.Bold), headlineMedium = headlineMedium.inter(FontWeight.Bold),
        headlineSmall = headlineSmall.inter(FontWeight.SemiBold),
        titleLarge = titleLarge.inter(FontWeight.Bold),
        titleMedium = titleMedium.inter(FontWeight.SemiBold),
        titleSmall = titleSmall.inter(FontWeight.SemiBold),
        bodyLarge = bodyLarge.inter(FontWeight.Medium),
        bodyMedium = bodyMedium.inter(),
        bodySmall = bodySmall.inter(),
        labelLarge = labelLarge.inter(FontWeight.SemiBold),
        labelMedium = labelMedium.inter(FontWeight.Medium),
        labelSmall = labelSmall.inter(FontWeight.Medium)
    )
}

/** true quando o tema efetivo e escuro. */
@Composable
fun isDarkTheme(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SISTEMA -> isSystemInDarkTheme()
    ThemeMode.CLARO -> false
    ThemeMode.ESCURO -> true
}

@Composable
fun DumperTheme(accent: Accent, mode: ThemeMode, content: @Composable () -> Unit) {
    val colors = if (isDarkTheme(mode)) darkScheme(accent) else lightScheme(accent)
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = typography, content = content)
}
