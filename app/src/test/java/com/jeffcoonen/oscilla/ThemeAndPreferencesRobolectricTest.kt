package com.jeffcoonen.oscilla

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.jeffcoonen.oscilla.data.ThemeMode
import com.jeffcoonen.oscilla.data.ThemePreferences
import com.jeffcoonen.oscilla.ui.theme.adaptColorForTheme
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeAndPreferencesRobolectricTest {

    @Test
    fun themePreferences_defaultsToSystemAndPersistsSelection() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("oscilla_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = ThemePreferences(context)
        assertEquals(ThemeMode.SYSTEM, prefs.getThemeMode())

        prefs.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, ThemePreferences(context).getThemeMode())

        prefs.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, ThemePreferences(context).getThemeMode())

        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageKey(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageKey("unknown_theme"))
    }

    @Test
    fun parseWatchColor_adaptsLowLuminanceColorsForDarkTheme() {
        val darkCarbonLight = parseWatchColor("#3A4754", isDark = false)
        val darkCarbonDark = parseWatchColor("#3A4754", isDark = true)

        assertTrue(darkCarbonDark.luminance() > darkCarbonLight.luminance())

        val alreadyBright = Color(0xFFE6B84C)
        assertEquals(alreadyBright, adaptColorForTheme(alreadyBright, isDark = true))

        val invalidHexDark = parseWatchColor("not-a-color", isDark = true)
        val invalidHexLight = parseWatchColor("not-a-color", isDark = false)
        assertTrue(invalidHexDark.luminance() >= invalidHexLight.luminance())
    }
}
