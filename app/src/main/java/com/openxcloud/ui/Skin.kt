package com.openxcloud.ui

import android.graphics.Color

/**
 * Two looks for the shell: the original deep navy, and a liquid-glass skin whose surfaces are
 * translucent films over a blurred backdrop. Call sites keep naming their classic colour, and in
 * glass mode [color] swaps it for the matching film, border or text tone — that keeps the two
 * palettes in one table instead of scattering conditionals across every screen.
 */
object Skin {

    var theme: AppTheme = AppTheme.CLASSIC

    val glass: Boolean get() = theme == AppTheme.GLASS

    fun color(hex: String): Int {
        if (!glass) return Color.parseColor(hex)
        return Color.parseColor(films[hex.uppercase()] ?: hex)
    }

    /** Extra corner radius for glass surfaces, in dp. */
    fun corner(radiusDp: Int): Int = if (glass) radiusDp + 6 else radiusDp

    private val films: Map<String, String> = mapOf(
        // Backdrop and panels
        "#070B14" to "#04060C",
        "#080A16" to "#070B16",
        "#0B1024" to "#070B16",
        "#0B111C" to "#1FFFFFFF",
        "#0B121B" to "#1AFFFFFF",
        "#0C121B" to "#1AFFFFFF",
        "#0D141D" to "#1CFFFFFF",
        "#0D1420" to "#1CFFFFFF",
        "#0F151F" to "#1EFFFFFF",
        "#111A26" to "#22FFFFFF",
        "#121A2B" to "#24FFFFFF",
        "#1A2233" to "#29FFFFFF",
        "#233046" to "#2EFFFFFF",
        "#14203A" to "#2BFFFFFF",
        "#14261A" to "#338CF06A",
        "#1F3357" to "#47A8D8FF",
        // Borders
        "#1B2431" to "#33FFFFFF",
        "#334155" to "#38FFFFFF",
        // Text and icons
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
        // Accents and states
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
        "#24161B" to "#2A1A22",
        "#4C1D24" to "#57232B",
        "#7F1D1D" to "#8E2B2B",
        // Stream chrome and scrims: thinner films so the picture shows through
        "#E60B121B" to "#BF1E2634",
        "#AA0B121B" to "#8C1E2634",
        "#AA0B0F19" to "#8C141B29",
        "#E6101624" to "#BF20283A",
        "#EE0F1522" to "#B8242C3E",
        "#CC0B1220" to "#B31A2233",
        "#EE04070C" to "#A8050A14",
        "#F504070C" to "#B8050A14",
        "#6604070C" to "#66050A14",
        "#8804070C" to "#88050A14",
    )
}
