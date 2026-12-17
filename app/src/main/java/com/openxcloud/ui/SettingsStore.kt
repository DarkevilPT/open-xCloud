package com.openxcloud.ui

import android.content.Context

/** Stream quality presets the session API accepts. */
enum class StreamQuality(val label: String, val width: Int, val height: Int, val bitrateKbps: Int) {
    HD("720p · 8 Mbps", 1280, 720, 8000),
    FULL_HD("1080p · 12 Mbps", 1920, 1080, 12000),
    FULL_HD_BOOST("1080p · 20 Mbps", 1920, 1080, 20000),
}

enum class AppLanguage(val tag: String, val label: String) {
    ENGLISH("en", "English"),
    PORTUGUESE("pt", "Português"),
    SPANISH("es", "Español"),
    FRENCH("fr", "Français"),
}

/**
 * Settings the app can actually act on. Anything that would need a knob the xCloud session does not
 * expose is left out rather than shown as a dead switch.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("openxcloud_settings", Context.MODE_PRIVATE)

    var quality: StreamQuality
        get() = StreamQuality.entries.firstOrNull { it.name == prefs.getString("quality", null) }
            ?: StreamQuality.FULL_HD
        set(value) = prefs.edit().putString("quality", value.name).apply()

    var language: AppLanguage
        get() = AppLanguage.entries.firstOrNull { it.tag == prefs.getString("language", null) }
            ?: defaultLanguage()
        set(value) = prefs.edit().putString("language", value.tag).apply()

    /** Storefront market for the catalogue, `auto` follows the device region. */
    var market: String
        get() = prefs.getString("market", "auto").orEmpty().ifBlank { "auto" }
        set(value) = prefs.edit().putString("market", value).apply()

    var hudEnabled: Boolean
        get() = prefs.getBoolean("hud", true)
        set(value) = prefs.edit().putBoolean("hud", value).apply()

    var rumbleEnabled: Boolean
        get() = prefs.getBoolean("rumble", true)
        set(value) = prefs.edit().putBoolean("rumble", value).apply()

    /** Inner stick deadzone, as a fraction of full deflection. */
    var deadzone: Float
        get() = prefs.getFloat("deadzone", 0.06f)
        set(value) = prefs.edit().putFloat("deadzone", value).apply()

    var regionHost: String?
        get() = prefs.getString("region_host", null)
        set(value) = prefs.edit().apply {
            if (value.isNullOrBlank()) remove("region_host") else putString("region_host", value)
        }.apply()

    fun resolvedMarket(): String =
        if (market == "auto") {
            val country = java.util.Locale.getDefault().country
            if (country.isBlank()) "US" else country.uppercase()
        } else {
            market
        }

    fun resolvedLanguageTag(): String = when (language) {
        AppLanguage.ENGLISH -> "en-US"
        AppLanguage.PORTUGUESE -> "pt-PT"
        AppLanguage.SPANISH -> "es-ES"
        AppLanguage.FRENCH -> "fr-FR"
    }

    private fun defaultLanguage(): AppLanguage {
        val tag = java.util.Locale.getDefault().language.lowercase()
        return AppLanguage.entries.firstOrNull { it.tag == tag } ?: AppLanguage.ENGLISH
    }
}
