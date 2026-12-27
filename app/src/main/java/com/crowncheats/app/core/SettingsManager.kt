package com.crowncheats.app.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Settings(
    val gamePackage: String = "",
    val gameLabel: String = "",
    val autoplay: Boolean = true,
    val autoDismissAds: Boolean = true,
    val helixTap: Boolean = false,
    val rootIntervalMs: Long = 2000L,
    val captureBackend: String = "root",
    val frameIntervalMs: Long = 300L,
    val rootThreshold: Float = 0.85f,
)

class SettingsManager(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("crown_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        Settings(
            prefs.getString("pkg", "") ?: "",
            prefs.getString("label", "") ?: "",
            prefs.getBoolean("autoplay", true),
            prefs.getBoolean("autoAds", true),
            prefs.getBoolean("helixTap", false),
            prefs.getLong("rootIntervalMs", 2000L),
            prefs.getString("captureBackend", "root") ?: "root",
            prefs.getLong("frameIntervalMs", 300L),
            prefs.getFloat("rootThreshold", 0.85f),
        )
    )
    val settings: StateFlow<Settings> = _settings

    fun update(transform: (Settings) -> Settings) {
        val s = transform(_settings.value)
        _settings.value = s
        prefs.edit()
            .putString("pkg", s.gamePackage)
            .putString("label", s.gameLabel)
            .putBoolean("autoplay", s.autoplay)
            .putBoolean("autoAds", s.autoDismissAds)
            .putBoolean("helixTap", s.helixTap)
            .putLong("rootIntervalMs", s.rootIntervalMs)
            .putString("captureBackend", s.captureBackend)
            .putLong("frameIntervalMs", s.frameIntervalMs)
            .putFloat("rootThreshold", s.rootThreshold)
            .apply()
    }
}
