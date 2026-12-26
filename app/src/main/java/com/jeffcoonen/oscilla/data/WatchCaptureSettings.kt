package com.jeffcoonen.oscilla.data

import android.content.Context
import org.json.JSONObject
import kotlin.math.abs

enum class LcdPolarityOption(
    val label: String,
    val storageKey: String,
    val forceInvert: Boolean?
) {
    AUTO("Auto", "auto", null),
    LIGHT("Light", "light", false),
    DARK("Dark", "dark", true);

    companion object {
        fun fromStorageKey(raw: String?): LcdPolarityOption =
            entries.firstOrNull { it.storageKey == raw } ?: AUTO
    }
}

data class WatchCaptureSettings(
    val zoomLinear: Float = DEFAULT_ZOOM_LINEAR,
    val sensitivity: Float = DEFAULT_SENSITIVITY,
    val lcdPolarity: LcdPolarityOption = LcdPolarityOption.AUTO,
    val stabilizationEnabled: Boolean = DEFAULT_STABILIZATION_ENABLED,
    val torchStrength: Float = DEFAULT_TORCH_STRENGTH
) {
    fun normalized(): WatchCaptureSettings = WatchCaptureSettings(
        zoomLinear = zoomLinear.takeIf { it.isFinite() }?.coerceIn(MIN_ZOOM_LINEAR, MAX_ZOOM_LINEAR)
            ?: DEFAULT_ZOOM_LINEAR,
        sensitivity = sensitivity.takeIf { it.isFinite() }?.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
            ?: DEFAULT_SENSITIVITY,
        lcdPolarity = lcdPolarity,
        stabilizationEnabled = stabilizationEnabled,
        torchStrength = torchStrength.takeIf { it.isFinite() }?.coerceIn(MIN_TORCH_STRENGTH, MAX_TORCH_STRENGTH)
            ?: DEFAULT_TORCH_STRENGTH
    )

    fun isDefault(): Boolean {
        val norm = normalized()
        return abs(norm.zoomLinear - DEFAULT_ZOOM_LINEAR) < EPSILON &&
            abs(norm.sensitivity - DEFAULT_SENSITIVITY) < EPSILON &&
            norm.lcdPolarity == LcdPolarityOption.AUTO &&
            norm.stabilizationEnabled == DEFAULT_STABILIZATION_ENABLED &&
            abs(norm.torchStrength - DEFAULT_TORCH_STRENGTH) < EPSILON
    }

    fun moreOptionsSummary(): String? {
        val norm = normalized()
        val parts = buildList {
            if (norm.lcdPolarity != LcdPolarityOption.AUTO) {
                add(norm.lcdPolarity.label)
            }
            if (!norm.stabilizationEnabled) {
                add("Stab off")
            }
            if (abs(norm.sensitivity - DEFAULT_SENSITIVITY) >= 0.01f) {
                add("Sens ${(norm.sensitivity * 100).toInt()}%")
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    companion object {
        const val DEFAULT_ZOOM_LINEAR = 0.30f
        const val MIN_ZOOM_LINEAR = 0f
        const val MAX_ZOOM_LINEAR = 1f

        const val DEFAULT_SENSITIVITY = 0.65f
        const val MIN_SENSITIVITY = 0.2f
        const val MAX_SENSITIVITY = 0.95f

        const val DEFAULT_STABILIZATION_ENABLED = true

        const val DEFAULT_TORCH_STRENGTH = 0.25f
        const val MIN_TORCH_STRENGTH = 0.05f
        const val MAX_TORCH_STRENGTH = 1f

        private const val EPSILON = 0.005f

        val DEFAULT = WatchCaptureSettings()
    }
}

class WatchCapturePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSettings(watchId: String): WatchCaptureSettings {
        val raw = prefs.getString(keyFor(watchId), null) ?: return WatchCaptureSettings.DEFAULT
        return try {
            val json = JSONObject(raw)
            WatchCaptureSettings(
                zoomLinear = json.optDouble(KEY_ZOOM, WatchCaptureSettings.DEFAULT_ZOOM_LINEAR.toDouble()).toFloat(),
                sensitivity = json.optDouble(KEY_SENSITIVITY, WatchCaptureSettings.DEFAULT_SENSITIVITY.toDouble()).toFloat(),
                lcdPolarity = LcdPolarityOption.fromStorageKey(
                    if (json.has(KEY_POLARITY) && !json.isNull(KEY_POLARITY)) json.optString(KEY_POLARITY) else null
                ),
                stabilizationEnabled = json.optBoolean(
                    KEY_STABILIZATION,
                    WatchCaptureSettings.DEFAULT_STABILIZATION_ENABLED
                ),
                torchStrength = json.optDouble(
                    KEY_TORCH_STRENGTH,
                    WatchCaptureSettings.DEFAULT_TORCH_STRENGTH.toDouble()
                ).toFloat()
            ).normalized()
        } catch (_: Exception) {
            WatchCaptureSettings.DEFAULT
        }
    }

    fun setSettings(watchId: String, settings: WatchCaptureSettings) {
        val normalized = settings.normalized()
        val key = keyFor(watchId)
        if (normalized.isDefault()) {
            prefs.edit().remove(key).apply()
            return
        }
        val json = JSONObject()
            .put(KEY_ZOOM, normalized.zoomLinear.toDouble())
            .put(KEY_SENSITIVITY, normalized.sensitivity.toDouble())
            .put(KEY_POLARITY, normalized.lcdPolarity.storageKey)
            .put(KEY_STABILIZATION, normalized.stabilizationEnabled)
            .put(KEY_TORCH_STRENGTH, normalized.torchStrength.toDouble())
        prefs.edit().putString(key, json.toString()).apply()
    }

    fun clearSettings(watchId: String) {
        prefs.edit().remove(keyFor(watchId)).apply()
    }

    private fun keyFor(watchId: String): String = "$KEY_PREFIX$watchId"

    companion object {
        private const val PREFS_NAME = "oscilla_prefs"
        private const val KEY_PREFIX = "watch_capture_settings_"

        private const val KEY_ZOOM = "zoomLinear"
        private const val KEY_SENSITIVITY = "sensitivity"
        private const val KEY_POLARITY = "lcdPolarity"
        private const val KEY_STABILIZATION = "stabilizationEnabled"
        private const val KEY_TORCH_STRENGTH = "torchStrength"
    }
}
