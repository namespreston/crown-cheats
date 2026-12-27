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
            .apply()
    }
}
