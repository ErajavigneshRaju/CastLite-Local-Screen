package com.example.util

import android.content.Context
import com.example.model.FpsPreset
import com.example.model.QualityPreset
import com.example.model.ResolutionPreset

/**
 * Persists user stream settings (resolution, FPS cap, JPEG quality, PIN preference)
 * locally using standard Android SharedPreferences with zero external dependencies.
 */
class StreamPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadResolution(): ResolutionPreset =
        ResolutionPreset.fromId(prefs.getString(KEY_RESOLUTION, null))

    fun saveResolution(preset: ResolutionPreset) {
        prefs.edit().putString(KEY_RESOLUTION, preset.id).apply()
    }

    fun loadFps(): FpsPreset =
        FpsPreset.fromFps(prefs.getInt(KEY_FPS, FpsPreset.DEFAULT.fps))

    fun saveFps(preset: FpsPreset) {
        prefs.edit().putInt(KEY_FPS, preset.fps).apply()
    }

    fun loadQuality(): QualityPreset =
        QualityPreset.fromPercent(prefs.getInt(KEY_QUALITY, QualityPreset.DEFAULT.percent))

    fun saveQuality(preset: QualityPreset) {
        prefs.edit().putInt(KEY_QUALITY, preset.percent).apply()
    }

    fun loadRequirePin(): Boolean =
        prefs.getBoolean(KEY_REQUIRE_PIN, true)

    fun saveRequirePin(requirePin: Boolean) {
        prefs.edit().putBoolean(KEY_REQUIRE_PIN, requirePin).apply()
    }

    fun loadLastReceiverUrl(): String =
        prefs.getString(KEY_LAST_RECEIVER_URL, "").orEmpty()

    fun saveLastReceiverUrl(url: String) {
        prefs.edit().putString(KEY_LAST_RECEIVER_URL, url).apply()
    }

    companion object {
        private const val PREFS_NAME = "castlocal_prefs"
        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_FPS = "fps"
        private const val KEY_QUALITY = "quality"
        private const val KEY_REQUIRE_PIN = "require_pin"
        private const val KEY_LAST_RECEIVER_URL = "last_receiver_url"
    }
}
