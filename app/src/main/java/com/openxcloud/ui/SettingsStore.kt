package com.openxcloud.ui

import android.content.Context
import java.util.Locale

/** Stream quality presets the session API accepts. */
enum class StreamQuality(val label: String, val width: Int, val height: Int, val bitrateKbps: Int) {
    HD("720p · 8 Mbps", 1280, 720, 8000),
    FULL_HD("1080p · 12 Mbps", 1920, 1080, 12000),
    FULL_HD_BOOST("1080p · 20 Mbps", 1920, 1080, 20000),
}

/** The two looks the shell can wear. */
enum class AppTheme(val key: String, val labelKey: String) {
    /** The original deep navy with flat cards. */
    CLASSIC("classic", "theme.classic"),
    /** Translucent films, soft borders and a blurred backdrop behind every overlay. */
    GLASS("glass", "theme.glass"),
    /** Tonal surfaces and accents taken from the device wallpaper on Android 12+. */
    MATERIAL_YOU("material-you", "theme.materialYou"),
}

/**
 * A supported country the sign-in can claim to come from.
 *
 * Xbox Cloud Gaming decides whether an account may sign in from the address the request arrives
 * from, so an account in a country it does not serve is refused before it ever gets a token. The
 * GSSV edge honours the `X-Forwarded-For` header, which is the only lever the web client has: the
 * sign-in is sent as if it came from one of these addresses, and the session is then created in
 * the region that address belongs to.
 */
enum class SignInCountry(val ip: String?, val labelKey: String) {
    OFF(null, "bypass.off"),
    BRAZIL("169.150.198.66", "region.brazil"),
    JAPAN("138.199.21.239", "region.japan"),
    KOREA("121.125.60.151", "region.korea"),
    POLAND("45.134.212.66", "region.poland"),
    UNITED_STATES("143.244.47.65", "region.unitedStates"),
}

/** How the 16:9 stream is placed on a phone that is taller or narrower than that. */
enum class StreamFit(val labelKey: String) {
    /** Whole frame, bars outside it. */
    FIT("settings.fit"),
    /** Whole frame, scaled unevenly so it reaches the panel's edges — nothing is cropped. */
    STRETCH("settings.stretch"),
    /** Panel filled, the overflow cropped away. */
    FILL("settings.fill"),
    /** Panel filled to the very edges, under the display cutout: no margins at all. */
    MAX("settings.none"),
}

/**
 * Every language the Xbox catalogue itself offers. `tag` selects the [Strings] table and
 * `catalogTag` is the BCP-47 value the catalogue and store requests take.
 */
enum class AppLanguage(val tag: String, val catalogTag: String, val label: String) {
    ENGLISH("en", "en-US", "English"),
    PORTUGUESE_BRAZIL("pt-BR", "pt-BR", "Português (Brasil)"),
    PORTUGUESE_PORTUGAL("pt-PT", "pt-PT", "Português (Portugal)"),
    SPANISH_SPAIN("es-ES", "es-ES", "Español (España)"),
    SPANISH_MEXICO("es-MX", "es-MX", "Español (México)"),
    FRENCH("fr", "fr-FR", "Français"),
    GERMAN("de", "de-DE", "Deutsch"),
    ITALIAN("it", "it-IT", "Italiano"),
    DUTCH("nl", "nl-NL", "Nederlands"),
    DANISH("da", "da-DK", "Dansk"),
    NORWEGIAN("nb", "nb-NO", "Norsk bokmål"),
    SWEDISH("sv", "sv-SE", "Svenska"),
    FINNISH("fi", "fi-FI", "Suomi"),
    POLISH("pl", "pl-PL", "Polski"),
    CZECH("cs", "cs-CZ", "Čeština"),
    SLOVAK("sk", "sk-SK", "Slovenčina"),
    HUNGARIAN("hu", "hu-HU", "Magyar"),
    ROMANIAN("ro", "ro-RO", "Română"),
    BULGARIAN("bg", "bg-BG", "Български"),
    CROATIAN("hr", "hr-HR", "Hrvatski"),
    GREEK("el", "el-GR", "Ελληνικά"),
    RUSSIAN("ru", "ru-RU", "Русский"),
    UKRAINIAN("uk", "uk-UA", "Українська"),
    TURKISH("tr", "tr-TR", "Türkçe"),
    JAPANESE("ja", "ja-JP", "日本語"),
    KOREAN("ko", "ko-KR", "한국어"),
    CHINESE_SIMPLIFIED("zh-Hans", "zh-CN", "中文（简体）"),
    CHINESE_TRADITIONAL("zh-Hant", "zh-TW", "中文（繁體）"),
    ARABIC("ar", "ar-SA", "العربية");

    companion object {
        /** The entry the device locale asks for, so a first launch already reads natively. */
        fun fromLocale(locale: Locale): AppLanguage {
            val language = locale.language.lowercase()
            val country = locale.country.uppercase()
            return when (language) {
                "pt" -> if (country == "BR") PORTUGUESE_BRAZIL else PORTUGUESE_PORTUGAL
                "es" -> if (country == "MX") SPANISH_MEXICO else SPANISH_SPAIN
                "zh" -> if (locale.script == "Hant" || country == "TW" || country == "HK") {
                    CHINESE_TRADITIONAL
                } else {
                    CHINESE_SIMPLIFIED
                }
                else -> entries.firstOrNull { it.tag == language } ?: ENGLISH
            }
        }
    }
}

/**
 * Settings the app can actually act on. Anything that would need a knob the xCloud session does not
 * expose is left out rather than shown as a dead switch.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("openxcloud_settings", Context.MODE_PRIVATE)

    var theme: AppTheme
        get() = AppTheme.entries.firstOrNull { it.key == prefs.getString("theme", null) } ?: AppTheme.CLASSIC
        set(value) = prefs.edit().putString("theme", value.key).apply()

    var quality: StreamQuality
        get() = StreamQuality.entries.firstOrNull { it.name == prefs.getString("quality", null) }
            ?: StreamQuality.FULL_HD
        set(value) = prefs.edit().putString("quality", value.name).apply()

    var language: AppLanguage
        get() = AppLanguage.entries.firstOrNull { it.tag == prefs.getString("language", null) }
            ?: AppLanguage.fromLocale(Locale.getDefault())
        set(value) = prefs.edit().putString("language", value.tag).apply()

    /** Preferred session server, as a region prefix (`uks`, `eus`, `wus`…); empty is automatic. */
    var serverRegion: String
        get() = prefs.getString("server_region", "").orEmpty()
        set(value) = prefs.edit().putString("server_region", value).apply()

    /** Country the GSSV sign-in is sent from, so a blocked account can still reach the service. */
    var signInCountry: SignInCountry
        get() = SignInCountry.entries.firstOrNull { it.name == prefs.getString("sign_in_country", null) }
            ?: SignInCountry.OFF
        set(value) = prefs.edit().putString("sign_in_country", value.name).apply()

    /** Storefront market for the catalogue, `auto` follows the device region. */
    var market: String
        get() = prefs.getString("market", "auto").orEmpty().ifBlank { "auto" }
        set(value) = prefs.edit().putString("market", value).apply()

    /** Download a newer release at launch and hand it to Android's installer for confirmation. */
    var autoUpdateEnabled: Boolean
        get() = prefs.getBoolean("auto_update", false)
        set(value) = prefs.edit().putBoolean("auto_update", value).apply()

    /** The newest release already offered automatically, preventing a prompt on every launch. */
    var autoUpdateLastTag: String
        get() = prefs.getString("auto_update_last_tag", "").orEmpty()
        set(value) = prefs.edit().putString("auto_update_last_tag", value).apply()

    var hudEnabled: Boolean
        get() = prefs.getBoolean("hud", true)
        set(value) = prefs.edit().putBoolean("hud", value).apply()

    var rumbleEnabled: Boolean
        get() = prefs.getBoolean("rumble", true)
        set(value) = prefs.edit().putBoolean("rumble", value).apply()

    var fit: StreamFit
        get() = StreamFit.entries.firstOrNull { it.name == prefs.getString("fit", null) } ?: StreamFit.STRETCH
        set(value) = prefs.edit().putString("fit", value.name).apply()

    /** On-screen pad size, in percent of the unit the layout is drawn from. */
    var touchPadScale: Int
        get() = prefs.getInt("pad_scale", 100)
        set(value) = prefs.edit().putInt("pad_scale", value).apply()

    /** On-screen pad opacity, in percent: from barely visible to solid. */
    var touchPadOpacity: Int
        get() = prefs.getInt("pad_opacity", 80)
        set(value) = prefs.edit().putInt("pad_opacity", value).apply()

    /** Snap a control to the nearest edge while it is dragged in the editor. */
    var padSnap: Boolean
        get() = prefs.getBoolean("pad_snap", true)
        set(value) = prefs.edit().putBoolean("pad_snap", value).apply()

    /** Editor guide grid, in percent of the panel: 0 draws none. */
    var padGrid: Int
        get() = prefs.getInt("pad_grid", 0)
        set(value) = prefs.edit().putInt("pad_grid", value).apply()

    /** Accent the pad draws with, as an ARGB value; the classic Xbox green by default. */
    var padTint: Int
        get() = prefs.getInt("pad_tint", 0xFFF2F6FC.toInt())
        set(value) = prefs.edit().putInt("pad_tint", value).apply()

    /** How the pad is drawn: the flat Xbox glass, or the ornate rune skin. */
    var padSkin: String
        get() = prefs.getString("pad_skin", "XBOX").orEmpty()
        set(value) = prefs.edit().putString("pad_skin", value).apply()

    /** Which layout the on-screen pad starts from. */
    var padPreset: String
        get() = prefs.getString("pad_preset", TouchPad.Preset.RUNE.name).orEmpty()
        set(value) = prefs.edit().putString("pad_preset", value).apply()

    /** Sharpening the Vulkan compositor applies (CAS), in percent: 0 leaves the picture alone. */
    var videoSharpness: Int
        get() = prefs.getInt("video_sharpness", 0)
        set(value) = prefs.edit().putInt("video_sharpness", value).apply()

    /** Colour saturation the Vulkan compositor applies, in percent of the original. */
    var videoSaturation: Int
        get() = prefs.getInt("video_saturation", 100)
        set(value) = prefs.edit().putInt("video_saturation", value).apply()

    /** Contrast the Vulkan compositor applies, in percent either side of the original. */
    var videoContrast: Int
        get() = prefs.getInt("video_contrast", 0)
        set(value) = prefs.edit().putInt("video_contrast", value).apply()

    /** Which picture path the session uses: the Vulkan compositor, or WebRTC's GL renderer. */
    var renderer: String
        get() = prefs.getString("renderer", "VULKAN").orEmpty().ifBlank { "VULKAN" }
        set(value) = prefs.edit().putString("renderer", value).apply()

    /** Native frame generation on the Vulkan path: off, or every real frame doubled. */
    var frameGen: String
        get() = prefs.getString("frame_gen", "OFF").orEmpty().ifBlank { "OFF" }
        set(value) = prefs.edit().putString("frame_gen", value).apply()

    /** When the on-screen pad is on: always, only until it goes idle, or never. */
    var padShow: String
        get() = prefs.getString("pad_show", "ALWAYS").orEmpty().ifBlank { "ALWAYS" }
        set(value) = prefs.edit().putString("pad_show", value).apply()

    /**
     * Whether the on-screen pad steps aside when a real controller is connected. A pad on screen
     * is in the way of someone holding one, and they can always ask for it back from the session
     * menu.
     */
    var padHideWithGamepad: Boolean
        get() = prefs.getBoolean("pad_hide_with_gamepad", true)
        set(value) = prefs.edit().putBoolean("pad_hide_with_gamepad", value).apply()

    /** Seconds of untouched pad before it fades away, when [padShow] is `AUTO`. */
    var padHideSeconds: Int
        get() = prefs.getInt("pad_hide_seconds", 5)
        set(value) = prefs.edit().putInt("pad_hide_seconds", value).apply()

    /** Ink the pad is drawn with: its own accent, plain white, or a muted grey. */
    var padFinish: String
        get() = prefs.getString("pad_finish", "DEFAULT").orEmpty().ifBlank { "DEFAULT" }
        set(value) = prefs.edit().putString("pad_finish", value).apply()

    /** Where the on-screen controls sit, as [TouchPad.encode] writes it. */
    var touchPadLayout: String
        get() = prefs.getString("pad_layout", "").orEmpty()
        set(value) = prefs.edit().putString("pad_layout", value).apply()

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
            val country = Locale.getDefault().country
            if (country.isBlank()) "US" else country.uppercase()
        } else {
            market
        }

    fun resolvedLanguageTag(): String = language.catalogTag

    /**
     * The storefronts to try when the chosen one has no cloud catalogue.
     *
     * Xbox Cloud Gaming is not sold everywhere, and a country it does not serve answers with an
     * empty shelf rather than an error. The country the sign-in already borrows is tried first, so
     * prices and titles match the region the session actually runs in.
     */
    fun catalogueFallbacks(): List<String> {
        val own = resolvedMarket()
        val borrowed = when (signInCountry) {
            SignInCountry.BRAZIL -> "BR"
            SignInCountry.JAPAN -> "JP"
            SignInCountry.KOREA -> "KR"
            SignInCountry.POLAND -> "PL"
            SignInCountry.UNITED_STATES -> "US"
            SignInCountry.OFF -> null
        }
        val served = listOfNotNull(borrowed) +
            listOf("US", "GB", "DE", "FR", "NL", "BR", "SE", "AU", "CA", "MX", "JP", "KR")
        return served.filter { !it.equals(own, ignoreCase = true) }.distinct()
    }
}
