package com.openxcloud.ui

import android.content.Context
import android.graphics.Color
import android.os.Build

/** The tonal slots Material You draws with, dark scheme. */
private enum class Tone {
    BACKGROUND, SURFACE, CONTAINER_LOW, CONTAINER, CONTAINER_HIGH, CONTAINER_HIGHEST,
    ON_SURFACE, ON_SURFACE_VARIANT, OUTLINE, OUTLINE_VARIANT, PRIMARY, PRIMARY_CONTAINER,
    ON_PRIMARY_CONTAINER, TERTIARY, ERROR, ERROR_CONTAINER,
}

/**
 * A dark Material You scheme, built from the wallpaper's tonal palette.
 *
 * The tones are picked by number rather than by feel: surfaces step up through the neutral ramp so
 * a card still reads as a card on top of another, and everything drawn on them comes from the
 * light end of the ramp. Accents are the light tones of the wallpaper's own colour, which is what
 * keeps text legible on a dark background.
 */
private class MaterialPalette(private val tones: Map<Tone, Int>) {
    fun color(tone: Tone): Int = tones[tone] ?: Color.WHITE

    companion object {
        private fun blend(from: Int, to: Int, amount: Float): Int {
            val t = amount.coerceIn(0f, 1f)
            fun channel(shift: Int): Int {
                val a = (from shr shift) and 0xFF
                val b = (to shr shift) and 0xFF
                return (a + (b - a) * t).toInt().coerceIn(0, 255)
            }
            return Color.argb(channel(24), channel(16), channel(8), channel(0))
        }

        fun from(context: Context?): MaterialPalette {
            if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val resources = context.resources
                fun tone(group: String, shade: Int): Int? {
                    val id = resources.getIdentifier("system_${group}_$shade", "color", "android")
                    if (id == 0) return null
                    return runCatching { resources.getColor(id, null) }.getOrNull()
                }
                val accent = tone("accent1", 80) ?: tone("accent1", 100) ?: tone("accent1", 200)
                val accentDim = tone("accent1", 700) ?: tone("accent1", 600)
                val neutral900 = tone("neutral1", 900)
                val neutral800 = tone("neutral1", 800)
                val neutral700 = tone("neutral1", 700)
                val neutral600 = tone("neutral1", 600)
                val neutral200 = tone("neutral1", 200)
                val neutral100 = tone("neutral1", 100)
                val accent2 = tone("accent2", 200)
                val accent3 = tone("accent3", 100) ?: tone("accent3", 200)
                if (accent != null && neutral900 != null && neutral800 != null &&
                    neutral100 != null && neutral200 != null
                ) {
                    val surface = blend(neutral900, neutral800, 0.35f)
                    return MaterialPalette(
                        mapOf(
                            Tone.BACKGROUND to neutral900,
                            Tone.SURFACE to surface,
                            Tone.CONTAINER_LOW to blend(surface, neutral700 ?: neutral800, 0.35f),
                            Tone.CONTAINER to blend(surface, neutral700 ?: neutral800, 0.6f),
                            Tone.CONTAINER_HIGH to (neutral700 ?: neutral800),
                            Tone.CONTAINER_HIGHEST to blend(
                                neutral700 ?: neutral800,
                                neutral600 ?: neutral800,
                                0.6f,
                            ),
                            Tone.ON_SURFACE to neutral100,
                            Tone.ON_SURFACE_VARIANT to blend(neutral100, neutral200, 0.55f),
                            Tone.OUTLINE to (tone("neutral2", 500) ?: neutral200),
                            Tone.OUTLINE_VARIANT to blend(neutral700 ?: neutral800, surface, 0.35f),
                            Tone.PRIMARY to accent,
                            Tone.PRIMARY_CONTAINER to (accentDim ?: blend(accent, neutral900, 0.55f)),
                            Tone.ON_PRIMARY_CONTAINER to blend(accent, Color.WHITE, 0.35f),
                            Tone.TERTIARY to (accent3 ?: accent2 ?: accent),
                            Tone.ERROR to (
                                tone("error", 200) ?: Color.parseColor("#F2B8B5")
                            ),
                            Tone.ERROR_CONTAINER to (
                                tone("error", 700) ?: Color.parseColor("#8C1D18")
                            ),
                        ),
                    )
                }
            }
            return fallback()
        }

        /** The Material 3 dark baseline, for Android 11 and devices without a wallpaper palette. */
        fun fallback(): MaterialPalette = MaterialPalette(
            mapOf(
                Tone.BACKGROUND to Color.parseColor("#121016"),
                Tone.SURFACE to Color.parseColor("#17151C"),
                Tone.CONTAINER_LOW to Color.parseColor("#1D1B22"),
                Tone.CONTAINER to Color.parseColor("#231F29"),
                Tone.CONTAINER_HIGH to Color.parseColor("#2B2733"),
                Tone.CONTAINER_HIGHEST to Color.parseColor("#352F3D"),
                Tone.ON_SURFACE to Color.parseColor("#EBE5F0"),
                Tone.ON_SURFACE_VARIANT to Color.parseColor("#C8C0D4"),
                Tone.OUTLINE to Color.parseColor("#938F99"),
                Tone.OUTLINE_VARIANT to Color.parseColor("#47414F"),
                Tone.PRIMARY to Color.parseColor("#D0BCFF"),
                Tone.PRIMARY_CONTAINER to Color.parseColor("#4F378B"),
                Tone.ON_PRIMARY_CONTAINER to Color.parseColor("#EADDFF"),
                Tone.TERTIARY to Color.parseColor("#EFB8C8"),
                Tone.ERROR to Color.parseColor("#F2B8B5"),
                Tone.ERROR_CONTAINER to Color.parseColor("#8C1D18"),
            ),
        )
    }
}

/**
 * Three looks for the shell: the original deep navy, a liquid-glass skin whose surfaces are
 * translucent films over a blurred backdrop, and a Material You scheme that pulls its tones from
 * the wallpaper. Call sites keep naming their classic colour and [color] swaps it for the current
 * theme's tone, so the palettes stay in one table instead of in every screen.
 */
object Skin {

    var theme: AppTheme = AppTheme.CLASSIC
        private set

    private var material: MaterialPalette? = null

    val glass: Boolean get() = theme == AppTheme.GLASS
    val materialYou: Boolean get() = theme == AppTheme.MATERIAL_YOU
    val openGamepadUi: Boolean get() = theme == AppTheme.OPEN_GAMEPAD_UI

    fun apply(theme: AppTheme, context: Context? = null) {
        this.theme = theme
        material = if (theme == AppTheme.MATERIAL_YOU) MaterialPalette.from(context) else null
    }

    fun color(hex: String): Int = when (theme) {
        AppTheme.CLASSIC -> Color.parseColor(hex)
        AppTheme.GLASS -> Color.parseColor(films[hex.uppercase()] ?: hex)
        AppTheme.MATERIAL_YOU -> materialColor(hex)
        AppTheme.OPEN_GAMEPAD_UI -> Color.parseColor(openGamepadUiColors[hex.uppercase()] ?: hex)
    }

    /** Corner radius adjustments per theme, in dp. */
    fun corner(radiusDp: Int): Int = when (theme) {
        AppTheme.GLASS -> radiusDp + 6
        AppTheme.MATERIAL_YOU -> radiusDp + 8
        AppTheme.OPEN_GAMEPAD_UI -> radiusDp.coerceAtMost(12)
        AppTheme.CLASSIC -> radiusDp
    }

    private fun materialColor(hex: String): Int {
        val key = hex.uppercase()
        val palette = material ?: MaterialPalette.fallback()
        val tone = roles[key] ?: return Color.parseColor(key)
        val base = palette.color(tone)
        val alpha = if (key.length == 9) key.substring(1, 3).toIntOrNull(16) ?: 255 else 255
        return (base and 0x00FFFFFF) or (alpha shl 24)
    }

    private val roles: Map<String, Tone> = buildMap {
        fun assign(hex: String, tone: Tone) {
            put(hex.uppercase(), tone)
        }
        assign("#070B14", Tone.BACKGROUND)
        put("#080A16", Tone.BACKGROUND)
        put("#0B1024", Tone.CONTAINER_LOW)
        put("#0B111C", Tone.CONTAINER_LOW)
        put("#0B121B", Tone.CONTAINER_LOW)
        put("#0C121B", Tone.CONTAINER_LOW)
        put("#0D141D", Tone.CONTAINER_LOW)
        put("#0D1420", Tone.CONTAINER)
        put("#0F151F", Tone.CONTAINER)
        put("#111A26", Tone.CONTAINER)
        put("#121A2B", Tone.CONTAINER_HIGH)
        put("#1A2233", Tone.CONTAINER_HIGH)
        put("#233046", Tone.CONTAINER_HIGHEST)
        put("#14203A", Tone.CONTAINER_HIGH)
        put("#14261A", Tone.PRIMARY_CONTAINER)
        put("#1F3357", Tone.PRIMARY_CONTAINER)
        put("#1B2431", Tone.OUTLINE_VARIANT)
        put("#334155", Tone.OUTLINE_VARIANT)
        put("#57647A", Tone.OUTLINE)
        put("#5F7188", Tone.ON_SURFACE_VARIANT)
        put("#6C7A92", Tone.ON_SURFACE_VARIANT)
        put("#7C8BA1", Tone.ON_SURFACE_VARIANT)
        put("#8B99AD", Tone.ON_SURFACE_VARIANT)
        put("#8C97AC", Tone.ON_SURFACE_VARIANT)
        put("#93A1B6", Tone.ON_SURFACE_VARIANT)
        put("#94A3B8", Tone.ON_SURFACE_VARIANT)
        put("#A8B4C7", Tone.ON_SURFACE_VARIANT)
        put("#C6D0DC", Tone.ON_SURFACE)
        put("#E2E8F0", Tone.ON_SURFACE)
        put("#E6ECF5", Tone.ON_SURFACE)
        put("#E9EFF7", Tone.ON_SURFACE)
        put("#EEF3F5", Tone.ON_SURFACE)
        put("#F1F5F9", Tone.ON_SURFACE)
        put("#F5F8FC", Tone.ON_SURFACE)
        put("#F8FAFC", Tone.ON_SURFACE)
        put("#FFFFFF", Tone.ON_SURFACE)
        put("#7BE33A", Tone.PRIMARY)
        put("#34D399", Tone.TERTIARY)
        put("#E7B03B", Tone.TERTIARY)
        put("#4CC2FF", Tone.TERTIARY)
        put("#F87171", Tone.ERROR)
        put("#FCA5A5", Tone.ERROR)
        put("#E0534D", Tone.ERROR)
        put("#1F7A3A", Tone.PRIMARY_CONTAINER)
        put("#14532D", Tone.PRIMARY_CONTAINER)
        put("#08120A", Tone.CONTAINER_LOW)
        put("#24161B", Tone.ERROR_CONTAINER)
        put("#4C1D24", Tone.ERROR_CONTAINER)
        put("#7F1D1D", Tone.ERROR_CONTAINER)
        put("#E60B121B", Tone.CONTAINER_HIGH)
        put("#AA0B121B", Tone.CONTAINER_HIGH)
        put("#AA0B0F19", Tone.CONTAINER_HIGH)
        put("#E6101624", Tone.CONTAINER_HIGH)
        put("#EE0F1522", Tone.CONTAINER_HIGH)
        put("#CC0B1220", Tone.CONTAINER_HIGH)
        put("#EE04070C", Tone.BACKGROUND)
        put("#F504070C", Tone.BACKGROUND)
        put("#6604070C", Tone.BACKGROUND)
        put("#8804070C", Tone.BACKGROUND)
    }

    // Dark glass: every surface is a translucent slab of the night sky, never a white veil, with
    // a hairline highlight where the light would catch the edge.
    private val films: Map<String, String> = mapOf(
        "#070B14" to "#05070E",
        "#080A16" to "#070A12",
        "#0B1024" to "#0A0E1C",
        "#0B111C" to "#8C101825",
        "#0B121B" to "#8C101825",
        "#0C121B" to "#8C101825",
        "#0D141D" to "#99131B28",
        "#0D1420" to "#99131B28",
        "#0F151F" to "#99131B28",
        "#111A26" to "#A6141D2C",
        "#121A2B" to "#A6162033",
        "#1A2233" to "#B31B2438",
        "#233046" to "#B3263048",
        "#14203A" to "#A61B2740",
        "#14261A" to "#5C8CF06A",
        "#1F3357" to "#6647A8D8",
        "#1B2431" to "#40FFFFFF",
        "#334155" to "#4DFFFFFF",
        "#57647A" to "#7C8CA4",
        "#5F7188" to "#8FA1B8",
        "#6C7A92" to "#9AACC2",
        "#7C8BA1" to "#A3B4C9",
        "#8B99AD" to "#B3C2D6",
        "#8C97AC" to "#B3C2D6",
        "#93A1B6" to "#BECCDE",
        "#94A3B8" to "#C4D1E2",
        "#A8B4C7" to "#D2DDEB",
        "#C6D0DC" to "#DCE6F2",
        "#E2E8F0" to "#E9F0F9",
        "#E6ECF5" to "#EFF4FB",
        "#E9EFF7" to "#F2F6FC",
        "#EEF3F5" to "#F4F8FD",
        "#7BE33A" to "#8CF06A",
        "#34D399" to "#6BE3B4",
        "#E7B03B" to "#F0BE5A",
        "#F87171" to "#FF9A9A",
        "#FCA5A5" to "#FFB4B4",
        "#E0534D" to "#FF6F6F",
        "#4CC2FF" to "#7FD3FF",
        "#1F7A3A" to "#2F9E63",
        "#14532D" to "#1C6B45",
        "#08120A" to "#0A1A10",
        "#24161B" to "#7A2A1A22",
        "#4C1D24" to "#8C57232B",
        "#7F1D1D" to "#8C8E2B2B",
        "#E60B121B" to "#CC131B2A",
        "#AA0B121B" to "#A6131B2A",
        "#AA0B0F19" to "#A60F1622",
        "#E6101624" to "#CC141C2B",
        "#EE0F1522" to "#D91A2334",
        "#CC0B1220" to "#C0111927",
        "#EE04070C" to "#CC050A14",
        "#F504070C" to "#D9050A14",
        "#6604070C" to "#66050A14",
        "#8804070C" to "#88050A14",
    )

    // OpenGamepadUI Card UI (Dracula slate): #15161B canvas, #1B1D25 inner cards, #282A36 floating
    // docks and modals, #44475A active fills, #BD93F9 primary purple, #FF79C6 pink highlights.
    private val openGamepadUiColors: Map<String, String> = mapOf(
        "#070B14" to "#15161B",
        "#080A16" to "#131419",
        "#0B1024" to "#181A22",
        "#0B111C" to "#1B1D25",
        "#0B121B" to "#1B1D25",
        "#0C121B" to "#1B1D25",
        "#0D141D" to "#1B1D25",
        "#0D1420" to "#1B1D25",
        "#0F151F" to "#1B1D25",
        "#111A26" to "#1B1D25",
        "#121A2B" to "#282A36",
        "#14203A" to "#282A36",
        "#1A2233" to "#282A36",
        "#233046" to "#343646",
        "#1F3357" to "#44475A",
        "#14261A" to "#2E2447",
        "#1B2431" to "#383B4E",
        "#2E3B4E" to "#44475A",
        "#334155" to "#6272A4",
        "#57647A" to "#6272A4",
        "#5F7188" to "#8F9BC4",
        "#6C7A92" to "#8F9BC4",
        "#7C8BA1" to "#8F9BC4",
        "#7C8FA6" to "#8F9BC4",
        "#8B99AD" to "#8F9BC4",
        "#8C97AC" to "#8F9BC4",
        "#93A1B6" to "#B8C0DC",
        "#94A3B8" to "#B8C0DC",
        "#9FB0C6" to "#B8C0DC",
        "#A8B4C7" to "#D0D4E6",
        "#C6D0DC" to "#E2E5F0",
        "#D8E2EE" to "#E2E5F0",
        "#E2E8F0" to "#F8F8F2",
        "#E6ECF5" to "#F8F8F2",
        "#E9EFF7" to "#F8F8F2",
        "#EEF3F5" to "#F8F8F2",
        "#F1F5F9" to "#F8F8F2",
        "#F5F8FC" to "#F8F8F2",
        "#F8FAFC" to "#F8F8F2",
        "#FFFFFF" to "#F8F8F2",
        "#7BE33A" to "#BD93F9",
        "#557BE33A" to "#88BD93F9",
        "#34D399" to "#50FA7B",
        "#E7B03B" to "#FFB86C",
        "#4CC2FF" to "#FF79C6",
        "#F87171" to "#FF5555",
        "#FCA5A5" to "#FF6E6E",
        "#E0534D" to "#FF5555",
        "#1F7A3A" to "#5E4396",
        "#14532D" to "#3D2D66",
        "#08120A" to "#15161B",
        "#24161B" to "#441C24",
        "#4C1D24" to "#59222E",
        "#7F1D1D" to "#7A2838",
        "#EB0B121B" to "#EB282A36",
        "#E60B121B" to "#EB282A36",
        "#E6101624" to "#EB282A36",
        "#EE0F1522" to "#F2282A36",
        "#AA0B121B" to "#D9282A36",
        "#AA0B0F19" to "#D9282A36",
        "#CC0B1220" to "#E0282A36",
        "#EE04070C" to "#EB0B0C11",
        "#F504070C" to "#F20B0C11",
        "#6604070C" to "#770B0C11",
        "#8804070C" to "#990B0C11",
    )
}
