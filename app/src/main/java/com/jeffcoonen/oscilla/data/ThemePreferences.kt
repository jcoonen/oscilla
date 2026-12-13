package com.jeffcoonen.oscilla.data

import android.content.Context

enum class ThemeMode(val storageKey: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromStorageKey(raw: String?): ThemeMode {
            return entries.firstOrNull { it.storageKey == raw } ?: SYSTEM
        }
    }
}

class ThemePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getThemeMode(): ThemeMode {
        return ThemeMode.fromStorageKey(prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.storageKey))
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.storageKey).apply()
    }

    companion object {
        private const val PREFS_NAME = "oscilla_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
    }
}
