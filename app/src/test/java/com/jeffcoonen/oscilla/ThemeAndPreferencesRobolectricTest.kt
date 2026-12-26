package com.jeffcoonen.oscilla

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.jeffcoonen.oscilla.data.LcdPolarityOption
import com.jeffcoonen.oscilla.data.ThemeMode
import com.jeffcoonen.oscilla.data.ThemePreferences
import com.jeffcoonen.oscilla.data.WatchCapturePreferences
import com.jeffcoonen.oscilla.data.WatchCaptureSettings
import com.jeffcoonen.oscilla.ui.theme.adaptColorForTheme
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun watchCapturePreferences_persistsPerWatchAndClearsDefaults() {
        val context = RuntimeEnvironment.getApplication()
        val rawPrefs = context.getSharedPreferences("oscilla_prefs", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val themePrefs = ThemePreferences(context)
        themePrefs.setThemeMode(ThemeMode.DARK)

        val capturePrefs = WatchCapturePreferences(context)
        assertEquals(WatchCaptureSettings.DEFAULT, capturePrefs.getSettings("watch-unknown"))
        assertTrue(WatchCaptureSettings.DEFAULT.isDefault())
        assertNull(WatchCaptureSettings.DEFAULT.moreOptionsSummary())

        val invertedWatch = WatchCaptureSettings(
            zoomLinear = 0.55f,
            sensitivity = 0.85f,
            lcdPolarity = LcdPolarityOption.DARK,
            stabilizationEnabled = true,
            torchStrength = 0.40f
        )
        val lightWatch = WatchCaptureSettings(
            zoomLinear = 0.20f,
            sensitivity = 0.65f,
            lcdPolarity = LcdPolarityOption.LIGHT,
            stabilizationEnabled = false,
            torchStrength = 0.25f
        )

        capturePrefs.setSettings("w1", invertedWatch)
        capturePrefs.setSettings("w2", lightWatch)

        val reloaded = WatchCapturePreferences(context)
        assertEquals(invertedWatch, reloaded.getSettings("w1"))
        assertEquals(lightWatch, reloaded.getSettings("w2"))
        assertEquals(WatchCaptureSettings.DEFAULT, reloaded.getSettings("w3"))
        assertEquals("Dark · Sens 85%", reloaded.getSettings("w1").moreOptionsSummary())
        assertEquals("Light · Stab off", reloaded.getSettings("w2").moreOptionsSummary())
        assertEquals("Dark", WatchCaptureSettings(lcdPolarity = LcdPolarityOption.DARK).moreOptionsSummary())

        // Resetting w1 back to defaults removes its stored entry without affecting w2 or theme
        reloaded.setSettings("w1", WatchCaptureSettings.DEFAULT)
        assertFalse(rawPrefs.contains("watch_capture_settings_w1"))
        assertTrue(rawPrefs.contains("watch_capture_settings_w2"))
        assertEquals(ThemeMode.DARK, themePrefs.getThemeMode())

        // clearSettings removes only the specified watch
        reloaded.clearSettings("w2")
        assertFalse(rawPrefs.contains("watch_capture_settings_w2"))
        assertEquals(WatchCaptureSettings.DEFAULT, reloaded.getSettings("w2"))
        assertEquals(ThemeMode.DARK, themePrefs.getThemeMode())
    }

    @Test
    fun watchCapturePreferences_clampsOutOfRangeValuesAndHandlesCorruptJson() {
        val context = RuntimeEnvironment.getApplication()
        val rawPrefs = context.getSharedPreferences("oscilla_prefs", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val capturePrefs = WatchCapturePreferences(context)
        capturePrefs.setSettings(
            "clamped",
            WatchCaptureSettings(
                zoomLinear = 5.0f,
                sensitivity = 0.01f,
                lcdPolarity = LcdPolarityOption.DARK,
                stabilizationEnabled = false,
                torchStrength = 2.0f
            )
        )
        val clamped = capturePrefs.getSettings("clamped")
        assertEquals(WatchCaptureSettings.MAX_ZOOM_LINEAR, clamped.zoomLinear, 1e-4f)
        assertEquals(WatchCaptureSettings.MIN_SENSITIVITY, clamped.sensitivity, 1e-4f)
        assertEquals(LcdPolarityOption.DARK, clamped.lcdPolarity)
        assertFalse(clamped.stabilizationEnabled)
        assertEquals(WatchCaptureSettings.MAX_TORCH_STRENGTH, clamped.torchStrength, 1e-4f)

        rawPrefs.edit().putString("watch_capture_settings_corrupt", "{not valid json").commit()
        assertEquals(WatchCaptureSettings.DEFAULT, capturePrefs.getSettings("corrupt"))
        assertEquals(LcdPolarityOption.AUTO, LcdPolarityOption.fromStorageKey("bogus"))
    }
}
