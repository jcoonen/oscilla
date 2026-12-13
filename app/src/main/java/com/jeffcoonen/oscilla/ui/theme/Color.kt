package com.jeffcoonen.oscilla.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

// Light Theme: Brushed Stainless-Steel Digital Instrument Palette (Silver-Steel & Reflective LCD)
val SteelChassisBg = Color(0xFFECEFF2)       // Brushed stainless-steel background
val SteelPanelSurface = Color(0xFFF7F9FA)    // Crisp matte instrument panel surface
val SteelRecessedBg = Color(0xFFE1E6EB)      // Recessed bezel / secondary well
val SteelPressedBg = Color(0xFFD4DCE3)       // Pressed instrument key well

val SteelLcdBg = Color(0xFFD8E0D1)           // Reflective sage-gray LCD screen well
val SteelLcdBorder = Color(0xFF9CA799)       // Inset hairline frame for LCD wells

val SteelRule = Color(0xFFC4CCD4)            // Crisp bezel divider rule
val SteelRuleSubtle = Color(0xFFDCE2E8)      // Hairline internal separator

val SteelInk = Color(0xFF161B20)             // Deep LCD segment crystal ink
val SteelSlate = Color(0xFF4D5864)           // Gunmetal silkscreen secondary text
val SteelMuted = Color(0xFF74818F)           // Micro-label annotation gray

val SteelBlue = Color(0xFF1B5599)            // Classic cobalt blue bezel accent
val SteelBlueTint = Color(0xFFE1ECF7)        // Soft cobalt highlight wash
val SteelGold = Color(0xFF9E7B2F)            // Warm champagne-gold accent
val SteelRed = Color(0xFFC53929)             // Crimson micro-accent
val SteelRedTint = Color(0xFFFCE8E6)         // Soft crimson wash

val SteelGreen = Color(0xFF1D7A56)           // Backlight green / synced / on-time
val SteelAmber = Color(0xFFB86B00)           // Amber indicator / fast / warning
val SteelAmberTint = Color(0xFFFFF3DF)       // Soft amber wash

// Dark Theme: Matte Black Resin Instrument Palette, Cobalt Ring, Warm Gold & Smoked LCD
val ResinCaseBg = Color(0xFF121417)          // Matte black urethane resin case
val ResinPanelSurface = Color(0xFF1B1F24)    // Faceplate black card surface
val ResinRecessedBg = Color(0xFF232830)      // Recessed inner bezel well
val ResinPressedBg = Color(0xFF2C333D)       // Pressed button / key well

val ResinLcdBg = Color(0xFF1C2621)           // Smoked backlit green-gray LCD well
val ResinLcdBorder = Color(0xFF3A4E43)       // Inner LCD bezel hairline
val ResinLcdInk = Color(0xFFE2EFE6)          // Crisp high-contrast LCD numerals in dark mode
val ResinLcdSubtleInk = Color(0xFF92ACA0)    // Muted LCD caption ink

val ResinRule = Color(0xFF363E4A)            // Bezel divider rule
val ResinRuleSubtle = Color(0xFF272D36)      // Hairline card separator

val ResinWhiteInk = Color(0xFFECEFF4)        // Crisp faceplate white ink
val ResinSlate = Color(0xFFA2ACB8)           // Muted silkscreen secondary gray

val ResinBlue = Color(0xFF3B82F6)            // Electric cobalt perimeter pinstripe
val ResinBlueContainer = Color(0xFF1A3154)   // Soft cobalt selection container
val ResinOnBlueContainer = Color(0xFFA8CBFF) // Text on cobalt container

val ResinGold = Color(0xFFE6B84C)            // Warm yellow-gold bezel accent
val ResinGoldContainer = Color(0xFF3A2E14)   // Soft gold highlight container
val ResinOnGoldContainer = Color(0xFFF7D783) // Text on gold container

val ResinRed = Color(0xFFEF5350)             // Crimson marker accent
val ResinRedContainer = Color(0xFF3F1A1A)    // Soft crimson container

val ResinGreen = Color(0xFF3BD188)           // Green micro-LED glow
val ResinAmber = Color(0xFFF0A93B)           // Fast / caution highlight

// Curated high-contrast instrument ink colors for multi-watch plotting
val WatchSeriesPalette = listOf(
    "#1B5599", // Cobalt Blue
    "#C53929", // Chrono Crimson
    "#1D7A56", // Backlight Teal-Green
    "#B86B00", // Warm Amber
    "#5E4B8B", // Quartz Violet
    "#167485", // Marine Cyan
    "#8C4A27", // Copper Brass
    "#3A4754"  // Gunmetal Carbon
)

fun adaptColorForTheme(color: Color, isDark: Boolean): Color {
    if (!isDark) return color
    return if (color.luminance() < 0.25f) {
        lerp(color, Color.White, 0.38f)
    } else {
        color
    }
}

fun parseWatchColor(hex: String, isDark: Boolean = false): Color {
    val parsed = try {
        val cleaned = hex.removePrefix("#")
        val colorInt = cleaned.toLong(16)
        if (cleaned.length == 6) {
            Color(0xFF000000L or colorInt)
        } else {
            SteelBlue
        }
    } catch (_: Exception) {
        SteelBlue
    }
    return adaptColorForTheme(parsed, isDark)
}
