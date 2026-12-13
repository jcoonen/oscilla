package com.jeffcoonen.oscilla.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class OscillaColors(
    val isDark: Boolean,
    val lcdBg: Color,
    val lcdBorder: Color,
    val lcdInk: Color,
    val lcdSubtleInk: Color,
    val bezelBlue: Color,
    val bezelGold: Color,
    val bezelRed: Color,
    val signalGreen: Color,
    val signalAmber: Color,
    val panelSurface: Color,
    val recessedBg: Color,
    val rule: Color,
    val ink: Color,
    val slate: Color
)

private val SteelLightExtraColors = OscillaColors(
    isDark = false,
    lcdBg = SteelLcdBg,
    lcdBorder = SteelLcdBorder,
    lcdInk = SteelInk,
    lcdSubtleInk = SteelSlate,
    bezelBlue = SteelBlue,
    bezelGold = SteelGold,
    bezelRed = SteelRed,
    signalGreen = SteelGreen,
    signalAmber = SteelAmber,
    panelSurface = SteelPanelSurface,
    recessedBg = SteelRecessedBg,
    rule = SteelRule,
    ink = SteelInk,
    slate = SteelSlate
)

private val ResinDarkExtraColors = OscillaColors(
    isDark = true,
    lcdBg = ResinLcdBg,
    lcdBorder = ResinLcdBorder,
    lcdInk = ResinLcdInk,
    lcdSubtleInk = ResinLcdSubtleInk,
    bezelBlue = ResinBlue,
    bezelGold = ResinGold,
    bezelRed = ResinRed,
    signalGreen = ResinGreen,
    signalAmber = ResinAmber,
    panelSurface = ResinPanelSurface,
    recessedBg = ResinRecessedBg,
    rule = ResinRule,
    ink = ResinWhiteInk,
    slate = ResinSlate
)

private val LocalOscillaColors = staticCompositionLocalOf { SteelLightExtraColors }

private val SteelLightColorScheme = lightColorScheme(
    primary = SteelInk,
    onPrimary = SteelPanelSurface,
    primaryContainer = SteelBlueTint,
    onPrimaryContainer = SteelBlue,
    secondary = SteelBlue,
    onSecondary = SteelPanelSurface,
    secondaryContainer = SteelBlueTint,
    onSecondaryContainer = SteelBlue,
    tertiary = SteelRed,
    onTertiary = SteelPanelSurface,
    tertiaryContainer = SteelRedTint,
    onTertiaryContainer = SteelRed,
    background = SteelChassisBg,
    onBackground = SteelInk,
    surface = SteelChassisBg,
    onSurface = SteelInk,
    surfaceVariant = SteelRecessedBg,
    onSurfaceVariant = SteelSlate,
    surfaceContainerLowest = SteelPanelSurface,
    surfaceContainerLow = SteelChassisBg,
    surfaceContainer = SteelPanelSurface,
    surfaceContainerHigh = SteelRecessedBg,
    surfaceContainerHighest = SteelPressedBg,
    outline = SteelRule,
    outlineVariant = SteelRuleSubtle,
    error = SteelRed,
    onError = Color.White,
    errorContainer = SteelRedTint,
    onErrorContainer = SteelRed
)

private val ResinDarkColorScheme = darkColorScheme(
    primary = ResinBlue,
    onPrimary = Color.White,
    primaryContainer = ResinBlueContainer,
    onPrimaryContainer = ResinOnBlueContainer,
    secondary = ResinGold,
    onSecondary = ResinCaseBg,
    secondaryContainer = ResinGoldContainer,
    onSecondaryContainer = ResinOnGoldContainer,
    tertiary = ResinRed,
    onTertiary = Color.White,
    tertiaryContainer = ResinRedContainer,
    onTertiaryContainer = Color(0xFFFFB4AB),
    background = ResinCaseBg,
    onBackground = ResinWhiteInk,
    surface = ResinCaseBg,
    onSurface = ResinWhiteInk,
    surfaceVariant = ResinRecessedBg,
    onSurfaceVariant = ResinSlate,
    surfaceContainerLowest = ResinCaseBg,
    surfaceContainerLow = ResinPanelSurface,
    surfaceContainer = ResinPanelSurface,
    surfaceContainerHigh = ResinRecessedBg,
    surfaceContainerHighest = ResinPressedBg,
    outline = ResinRule,
    outlineVariant = ResinRuleSubtle,
    error = ResinRed,
    onError = Color.White,
    errorContainer = ResinRedContainer,
    onErrorContainer = Color(0xFFFFB4AB)
)

// Crisp chamfered digital-instrument corner radii
private val OscillaShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(10.dp)
)

object OscillaTheme {
    val colors: OscillaColors
        @Composable
        @ReadOnlyComposable
        get() = LocalOscillaColors.current
}

@Composable
fun OscillaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ResinDarkColorScheme else SteelLightColorScheme
    val extraColors = if (darkTheme) ResinDarkExtraColors else SteelLightExtraColors

    CompositionLocalProvider(LocalOscillaColors provides extraColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = OscillaShapes,
            content = content
        )
    }
}
