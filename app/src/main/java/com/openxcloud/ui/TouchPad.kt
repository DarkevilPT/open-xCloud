package com.openxcloud.ui

import org.json.JSONObject
import kotlin.math.hypot

/**
 * Where one on-screen control sits, as a fraction of the panel, so the same layout reads the same
 * on any screen. [size] multiplies the control's own base size.
 */
data class PadElement(
    val id: String,
    val x: Float,
    val y: Float,
    val size: Float = 1f,
)

/** The controls the on-screen pad draws, the genre presets, and the pure input math. */
object TouchPad {

    const val STICK_DEADZONE_DEFAULT = 0.08f
    const val DPAD_DEADZONE_DEFAULT = 0.22f
    /** sin(22.5 deg) — clean 45-degree diagonal sectors on the 8-way D-pad. */
    const val DPAD_DIAG_THRESHOLD = 0.3827f

    val ids = listOf(
        "LT", "LB", "RT", "RB",
        "DPAD", "LSTICK", "RSTICK", "ABXY",
        "L3", "R3", "VIEW", "GUIDE", "MENU",
    )

    private val defaults: Map<String, PadElement> = mapOf(
        // Ergonomic Xbox layout matching OpenNOW / Linux Blood v0.15.18:
        // Triggers & bumpers tucked high, 8-way D-pad & ABXY mid-screen, sticks low for natural
        // thumb arcs, View / Xbox Nexus / Menu centred along the bottom edge.
        "LT" to PadElement("LT", 0.095f, 0.145f, 1.00f),
        "LB" to PadElement("LB", 0.210f, 0.155f, 0.94f),
        "RT" to PadElement("RT", 0.905f, 0.145f, 1.00f),
        "RB" to PadElement("RB", 0.790f, 0.155f, 0.94f),
        "DPAD" to PadElement("DPAD", 0.125f, 0.460f, 1.00f),
        "ABXY" to PadElement("ABXY", 0.875f, 0.450f, 1.00f),
        "LSTICK" to PadElement("LSTICK", 0.220f, 0.775f, 1.00f),
        "RSTICK" to PadElement("RSTICK", 0.780f, 0.775f, 1.00f),
        "L3" to PadElement("L3", 0.082f, 0.845f, 0.92f),
        "R3" to PadElement("R3", 0.918f, 0.845f, 0.92f),
        "VIEW" to PadElement("VIEW", 0.425f, 0.895f, 0.94f),
        "GUIDE" to PadElement("GUIDE", 0.500f, 0.875f, 1.04f),
        "MENU" to PadElement("MENU", 0.575f, 0.895f, 0.94f),
    )

    fun initial(): Map<String, PadElement> = defaults

    /** Named ergonomic presets; the layout editor can still fine-tune any preset afterwards. */
    enum class Preset(val labelKey: String, val descKey: String) {
        XBOX("pad.preset.xbox", "pad.preset.xbox.desc"),
        COMPACT("pad.preset.compact", "pad.preset.compact.desc"),
        FPS("pad.preset.fps", "pad.preset.fps.desc"),
        RACING("pad.preset.racing", "pad.preset.racing.desc"),
        ACTION_RPG("pad.preset.rpg", "pad.preset.rpg.desc"),
        MINIMAL("pad.preset.minimal", "pad.preset.minimal.desc"),
        RUNE("pad.preset.rune", "pad.preset.rune.desc"),
        MODERN("pad.preset.modern", "pad.preset.modern.desc"),
    }

    /** Primary 6 genre presets shown directly in the live in-stream quick controller drawer. */
    val quickPresets: List<Preset> = listOf(
        Preset.XBOX,
        Preset.COMPACT,
        Preset.FPS,
        Preset.RACING,
        Preset.ACTION_RPG,
        Preset.MINIMAL,
    )

    fun preset(preset: Preset): Map<String, PadElement> = when (preset) {
        Preset.XBOX -> defaults
        // Compact: tighter footprint tucked near the edges for maximum gameplay visibility.
        Preset.COMPACT -> mapOf(
            "LT" to PadElement("LT", 0.082f, 0.135f, 0.86f),
            "LB" to PadElement("LB", 0.185f, 0.145f, 0.82f),
            "RT" to PadElement("RT", 0.918f, 0.135f, 0.86f),
            "RB" to PadElement("RB", 0.815f, 0.145f, 0.82f),
            "DPAD" to PadElement("DPAD", 0.105f, 0.495f, 0.86f),
            "ABXY" to PadElement("ABXY", 0.895f, 0.485f, 0.86f),
            "LSTICK" to PadElement("LSTICK", 0.185f, 0.805f, 0.86f),
            "RSTICK" to PadElement("RSTICK", 0.815f, 0.805f, 0.86f),
            "L3" to PadElement("L3", 0.068f, 0.870f, 0.82f),
            "R3" to PadElement("R3", 0.932f, 0.870f, 0.82f),
            "VIEW" to PadElement("VIEW", 0.440f, 0.910f, 0.82f),
            "GUIDE" to PadElement("GUIDE", 0.500f, 0.895f, 0.90f),
            "MENU" to PadElement("MENU", 0.560f, 0.910f, 0.82f),
        )
        // FPS / Shooter: oversized dual sticks & wide LT/RT triggers for fast aiming and firing.
        Preset.FPS -> mapOf(
            "LT" to PadElement("LT", 0.110f, 0.155f, 1.18f),
            "LB" to PadElement("LB", 0.240f, 0.150f, 0.88f),
            "RT" to PadElement("RT", 0.890f, 0.155f, 1.18f),
            "RB" to PadElement("RB", 0.760f, 0.150f, 0.88f),
            "DPAD" to PadElement("DPAD", 0.095f, 0.415f, 0.82f),
            "ABXY" to PadElement("ABXY", 0.885f, 0.405f, 0.96f),
            "LSTICK" to PadElement("LSTICK", 0.195f, 0.745f, 1.18f),
            "RSTICK" to PadElement("RSTICK", 0.805f, 0.745f, 1.18f),
            "L3" to PadElement("L3", 0.072f, 0.845f, 0.90f),
            "R3" to PadElement("R3", 0.928f, 0.845f, 0.90f),
            "VIEW" to PadElement("VIEW", 0.430f, 0.900f, 0.88f),
            "GUIDE" to PadElement("GUIDE", 0.500f, 0.885f, 0.96f),
            "MENU" to PadElement("MENU", 0.570f, 0.900f, 0.88f),
        )
        // Racing: oversized left steering stick & wide brake/throttle triggers (LT/RT).
        Preset.RACING -> mapOf(
            "LT" to PadElement("LT", 0.120f, 0.160f, 1.24f),
            "LB" to PadElement("LB", 0.260f, 0.150f, 0.84f),
            "RT" to PadElement("RT", 0.880f, 0.160f, 1.24f),
            "RB" to PadElement("RB", 0.740f, 0.150f, 0.84f),
            "DPAD" to PadElement("DPAD", 0.092f, 0.420f, 0.78f),
            "ABXY" to PadElement("ABXY", 0.875f, 0.455f, 1.04f),
            "LSTICK" to PadElement("LSTICK", 0.190f, 0.750f, 1.22f),
            "RSTICK" to PadElement("RSTICK", 0.825f, 0.800f, 0.82f),
            "L3" to PadElement("L3", 0.068f, 0.865f, 0.84f),
            "R3" to PadElement("R3", 0.935f, 0.865f, 0.84f),
            "VIEW" to PadElement("VIEW", 0.430f, 0.900f, 0.88f),
            "GUIDE" to PadElement("GUIDE", 0.500f, 0.885f, 0.96f),
            "MENU" to PadElement("MENU", 0.570f, 0.900f, 0.88f),
        )
        // Action / RPG: big ABXY face diamond & sculpted D-Pad for quick combos and inventory.
        Preset.ACTION_RPG -> mapOf(
            "LT" to PadElement("LT", 0.095f, 0.145f, 1.02f),
            "LB" to PadElement("LB", 0.212f, 0.155f, 0.96f),
            "RT" to PadElement("RT", 0.905f, 0.145f, 1.02f),
            "RB" to PadElement("RB", 0.788f, 0.155f, 0.96f),
            "DPAD" to PadElement("DPAD", 0.120f, 0.435f, 1.12f),
            "ABXY" to PadElement("ABXY", 0.865f, 0.465f, 1.16f),
            "LSTICK" to PadElement("LSTICK", 0.215f, 0.765f, 1.08f),
            "RSTICK" to PadElement("RSTICK", 0.730f, 0.790f, 0.90f),
            "L3" to PadElement("L3", 0.075f, 0.850f, 0.88f),
            "R3" to PadElement("R3", 0.928f, 0.850f, 0.88f),
            "VIEW" to PadElement("VIEW", 0.425f, 0.895f, 0.92f),
            "GUIDE" to PadElement("GUIDE", 0.500f, 0.880f, 1.00f),
            "MENU" to PadElement("MENU", 0.575f, 0.895f, 0.92f),
        )
        // Retro 2D: prominent D-Pad & ABXY face buttons with compact low-profile sticks.
        Preset.MINIMAL -> mapOf(
            "LT" to PadElement("LT", 0.095f, 0.145f, 0.90f),
            "LB" to PadElement("LB", 0.200f, 0.155f, 0.86f),
            "RT" to PadElement("RT", 0.905f, 0.145f, 0.90f),
            "RB" to PadElement("RB", 0.800f, 0.155f, 0.86f),
            "DPAD" to PadElement("DPAD", 0.135f, 0.550f, 1.22f),
            "ABXY" to PadElement("ABXY", 0.865f, 0.545f, 1.16f),
            "LSTICK" to PadElement("LSTICK", 0.305f, 0.840f, 0.76f),
            "RSTICK" to PadElement("RSTICK", 0.695f, 0.840f, 0.76f),
            "L3" to PadElement("L3", 0.068f, 0.880f, 0.78f),
            "R3" to PadElement("R3", 0.932f, 0.880f, 0.78f),
            "VIEW" to PadElement("VIEW", 0.435f, 0.905f, 0.84f),
            "GUIDE" to PadElement("GUIDE", 0.500f, 0.890f, 0.92f),
            "MENU" to PadElement("MENU", 0.565f, 0.905f, 0.84f),
        )
        // Legacy Modern preset preserved for backwards compatibility.
        Preset.MODERN -> defaults + mapOf(
            "LT" to PadElement("LT", 0.200f, 0.140f, 1.25f),
            "LB" to PadElement("LB", 0.330f, 0.070f, 0.85f),
            "RT" to PadElement("RT", 0.800f, 0.140f, 1.25f),
            "RB" to PadElement("RB", 0.670f, 0.070f, 0.85f),
            "DPAD" to PadElement("DPAD", 0.130f, 0.380f, 1.05f),
            "ABXY" to PadElement("ABXY", 0.880f, 0.430f, 1.05f),
            "LSTICK" to PadElement("LSTICK", 0.250f, 0.780f, 1.18f),
            "RSTICK" to PadElement("RSTICK", 0.850f, 0.760f, 1.15f),
            "L3" to PadElement("L3", 0.070f, 0.900f, 0.9f),
            "R3" to PadElement("R3", 0.930f, 0.900f, 0.9f),
        )
        // Legacy Rune preset preserved for backwards compatibility.
        Preset.RUNE -> defaults + mapOf(
            "LT" to PadElement("LT", 0.075f, 0.080f, 1.05f),
            "LB" to PadElement("LB", 0.075f, 0.165f, 1.05f),
            "RT" to PadElement("RT", 0.925f, 0.080f, 1.05f),
            "RB" to PadElement("RB", 0.925f, 0.165f, 1.05f),
            "DPAD" to PadElement("DPAD", 0.095f, 0.415f, 0.95f),
            "LSTICK" to PadElement("LSTICK", 0.140f, 0.750f, 1.15f),
            "RSTICK" to PadElement("RSTICK", 0.740f, 0.750f, 1.15f),
            "ABXY" to PadElement("ABXY", 0.905f, 0.560f, 1.10f),
            "L3" to PadElement("L3", 0.240f, 0.900f, 0.95f),
            "R3" to PadElement("R3", 0.840f, 0.900f, 0.95f),
        )
    }

    /**
     * Computes 360-degree radially clamped analog stick axes in [-1, 1] with smooth radial
     * deadzone rescaling so diagonals never exceed magnitude 1.0.
     */
    fun computeStickAxes(
        dx: Float,
        dy: Float,
        maxTravel: Float,
        deadzone: Float = STICK_DEADZONE_DEFAULT,
    ): Pair<Float, Float> {
        if (maxTravel <= 0.001f) return 0f to 0f
        val nx = dx / maxTravel
        val ny = dy / maxTravel
        val dist = hypot(nx.toDouble(), ny.toDouble()).toFloat()
        val dz = deadzone.coerceIn(0f, 0.45f)
        if (dist <= dz) return 0f to 0f
        val clampedDist = dist.coerceAtMost(1f)
        val scaledMag = ((clampedDist - dz) / (1f - dz)).coerceIn(0f, 1f)
        val factor = scaledMag / dist
        return (nx * factor).coerceIn(-1f, 1f) to (ny * factor).coerceIn(-1f, 1f)
    }

    /**
     * Computes 8-way slideable D-pad direction flags ("UP", "DOWN", "LEFT", "RIGHT") from a
     * finger offset relative to the D-pad centre. Returns empty set inside the centre deadzone.
     */
    fun computeDpadDirections(
        dx: Float,
        dy: Float,
        radius: Float,
        deadzone: Float = DPAD_DEADZONE_DEFAULT,
        diagThreshold: Float = DPAD_DIAG_THRESHOLD,
    ): Set<String> {
        if (radius <= 0.001f) return emptySet()
        val nx = dx / radius
        val ny = dy / radius
        val dist = hypot(nx.toDouble(), ny.toDouble()).toFloat()
        if (dist < deadzone) return emptySet()
        val ux = nx / dist
        val uy = ny / dist
        val out = LinkedHashSet<String>(2)
        if (uy < -diagThreshold) out.add("UP")
        if (uy > diagThreshold) out.add("DOWN")
        if (ux < -diagThreshold) out.add("LEFT")
        if (ux > diagThreshold) out.add("RIGHT")
        return out
    }

    /** Reads a saved layout, filling in any control the saved one does not carry. */
    fun decode(raw: String?): Map<String, PadElement> {
        if (raw.isNullOrBlank()) return defaults
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return defaults
        // Layouts saved before the Xbox face layout existed are not carried over: their positions
        // came from the Nintendo diamond and would keep the buttons in the wrong places.
        if (parsed.optInt("version", 1) != 2) return defaults
        val out = LinkedHashMap(defaults)
        for (id in ids) {
            val item = parsed.optJSONObject(id) ?: continue
            val x = item.optDouble("x", defaults[id]!!.x.toDouble()).toFloat()
            val y = item.optDouble("y", defaults[id]!!.y.toDouble()).toFloat()
            val size = item.optDouble("size", 1.0).toFloat()
            out[id] = PadElement(
                id,
                x.coerceIn(0.02f, 0.98f),
                y.coerceIn(0.02f, 0.98f),
                size.coerceIn(0.4f, 2.5f),
            )
        }
        return out
    }

    /**
     * Where the four face buttons sit, in pixels: the Xbox diamond, Y at the top, X on the left,
     * B on the right, A at the bottom. Shared by the drawing and the hit test so a label can never
     * disagree with the button that a finger lands on.
     */
    fun abxyPositions(
        element: PadElement,
        width: Int,
        height: Int,
        unit: Float,
    ): Map<String, Pair<Float, Float>> {
        val cx = width * element.x
        val cy = height * element.y
        val offset = unit * 0.072f * element.size
        return mapOf(
            "Y" to (cx to cy - offset),
            "X" to (cx - offset to cy),
            "B" to (cx + offset to cy),
            "A" to (cx to cy + offset),
        )
    }

    fun encode(layout: Map<String, PadElement>): String {
        val json = JSONObject()
        json.put("version", 2)
        layout.forEach { (id, element) ->
            json.put(
                id,
                JSONObject().apply {
                    put("x", element.x.toDouble())
                    put("y", element.y.toDouble())
                    put("size", element.size.toDouble())
                },
            )
        }
        return json.toString()
    }
}

/** The accents the pad can wear, cycled from Settings. */
object PadTints {
    val values: List<Int> = listOf(
        0xFF7BE33A.toInt(), // Xbox green
        0xFF4CC2FF.toInt(), // ice blue
        0xFFF0BE5A.toInt(), // amber
        0xFF8CF06A.toInt(), // lime
        0xFFC9A6FF.toInt(), // violet
        0xFFF2F6FC.toInt(), // white
    )

    fun next(current: Int): Int {
        val index = values.indexOf(current)
        return values[(index + 1).mod(values.size)]
    }
}
