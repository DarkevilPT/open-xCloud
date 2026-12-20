package com.openxcloud.ui

import org.json.JSONObject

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

/** The controls the on-screen pad draws, and the layout they start from. */
object TouchPad {

    val ids = listOf("LT", "LB", "RT", "RB", "DPAD", "LSTICK", "RSTICK", "ABXY", "L3", "R3", "VIEW", "MENU")

    private val defaults: Map<String, PadElement> = mapOf(
        // Fractions of the panel, following LunaONE's default preset so the thumbs land where a
        // familiar pad expects them: triggers inside the shoulders, D-pad above the left stick.
        "LT" to PadElement("LT", 0.140f, 0.055f),
        "LB" to PadElement("LB", 0.255f, 0.105f),
        "RT" to PadElement("RT", 0.860f, 0.055f),
        "RB" to PadElement("RB", 0.745f, 0.105f),
        "DPAD" to PadElement("DPAD", 0.205f, 0.390f),
        "LSTICK" to PadElement("LSTICK", 0.255f, 0.800f),
        "RSTICK" to PadElement("RSTICK", 0.820f, 0.800f),
        "ABXY" to PadElement("ABXY", 0.825f, 0.390f),
        "L3" to PadElement("L3", 0.125f, 0.885f),
        "R3" to PadElement("R3", 0.950f, 0.885f),
        "VIEW" to PadElement("VIEW", 0.425f, 0.900f),
        "MENU" to PadElement("MENU", 0.575f, 0.900f),
    )

    fun initial(): Map<String, PadElement> = defaults

    /** Named layouts to start from; the editor then tunes whichever one was picked. */
    enum class Preset(val labelKey: String) {
        XBOX("pad.preset.xbox"),
        COMPACT("pad.preset.compact"),
        FPS("pad.preset.fps"),
        RACING("pad.preset.racing"),
        RUNE("pad.preset.rune"),
        MODERN("pad.preset.modern"),
    }

    fun preset(preset: Preset): Map<String, PadElement> = when (preset) {
        Preset.XBOX -> defaults
        // Everything pulled towards the edges and smaller, so the picture stays visible.
        Preset.COMPACT -> defaults.mapValues { (_, e) ->
            e.copy(
                x = if (e.x < 0.5f) e.x * 0.82f else 1f - (1f - e.x) * 0.82f,
                y = if (e.y < 0.5f) e.y * 0.9f else 1f - (1f - e.y) * 0.86f,
                size = e.size * 0.85f,
            )
        }
        // Thumbs take the sticks, the face buttons sit high and the D-pad moves out of the way.
        Preset.FPS -> defaults + mapOf(
            "LSTICK" to PadElement("LSTICK", 0.175f, 0.760f, 1.12f),
            "RSTICK" to PadElement("RSTICK", 0.825f, 0.760f, 1.12f),
            "ABXY" to PadElement("ABXY", 0.865f, 0.330f, 1.10f),
            "DPAD" to PadElement("DPAD", 0.130f, 0.330f, 0.85f),
            "L3" to PadElement("L3", 0.175f, 0.920f, 1f),
            "R3" to PadElement("R3", 0.825f, 0.920f, 1f),
        )
        // Wide, round and calm: big triggers high on both sides, a cross D-pad on the left, the
        // face buttons spread on the right, sticks low and far apart, system buttons on the floor.
        Preset.MODERN -> defaults + mapOf(
            "LT" to PadElement("LT", 0.200f, 0.140f, 1.25f),
            "LB" to PadElement("LB", 0.330f, 0.070f, 0.85f),
            "RT" to PadElement("RT", 0.800f, 0.140f, 1.25f),
            "RB" to PadElement("RB", 0.670f, 0.070f, 0.85f),
            "DPAD" to PadElement("DPAD", 0.130f, 0.360f, 1.05f),
            "ABXY" to PadElement("ABXY", 0.880f, 0.430f, 1.05f),
            "LSTICK" to PadElement("LSTICK", 0.250f, 0.780f, 1.20f),
            "RSTICK" to PadElement("RSTICK", 0.920f, 0.760f, 1.15f),
            "L3" to PadElement("L3", 0.070f, 0.900f, 0.9f),
            "R3" to PadElement("R3", 0.820f, 0.900f, 0.9f),
            "VIEW" to PadElement("VIEW", 0.455f, 0.860f, 1.1f),
            "MENU" to PadElement("MENU", 0.545f, 0.860f, 1.1f),
        )
        // The ornamented layout: shoulders tucked into the corners, sticks low and far apart,
        // face buttons high on the right, system buttons along the bottom edge.
        Preset.RUNE -> defaults + mapOf(
            "LT" to PadElement("LT", 0.070f, 0.060f, 1.05f),
            "LB" to PadElement("LB", 0.070f, 0.145f, 1.05f),
            "RT" to PadElement("RT", 0.930f, 0.060f, 1.05f),
            "RB" to PadElement("RB", 0.930f, 0.145f, 1.05f),
            "DPAD" to PadElement("DPAD", 0.085f, 0.400f, 0.95f),
            "LSTICK" to PadElement("LSTICK", 0.100f, 0.740f, 1.15f),
            "RSTICK" to PadElement("RSTICK", 0.700f, 0.740f, 1.15f),
            "ABXY" to PadElement("ABXY", 0.915f, 0.620f, 1.10f),
            "L3" to PadElement("L3", 0.190f, 0.900f, 1f),
            "R3" to PadElement("R3", 0.780f, 0.900f, 1f),
            "VIEW" to PadElement("VIEW", 0.450f, 0.935f, 1f),
            "MENU" to PadElement("MENU", 0.550f, 0.935f, 1f),
        )
        // Steering lives on the left stick, pedals under the triggers, and little else is needed.
        Preset.RACING -> defaults + mapOf(
            "LT" to PadElement("LT", 0.135f, 0.060f, 1.25f),
            "RT" to PadElement("RT", 0.865f, 0.060f, 1.25f),
            "LB" to PadElement("LB", 0.300f, 0.070f, 0.9f),
            "RB" to PadElement("RB", 0.700f, 0.070f, 0.9f),
            "LSTICK" to PadElement("LSTICK", 0.185f, 0.760f, 1.15f),
            "RSTICK" to PadElement("RSTICK", 0.860f, 0.760f, 0.9f),
            "ABXY" to PadElement("ABXY", 0.870f, 0.420f, 1.1f),
            "DPAD" to PadElement("DPAD", 0.120f, 0.400f, 0.7f),
        )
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
            out[id] = PadElement(id, x.coerceIn(0.02f, 0.98f), y.coerceIn(0.02f, 0.98f), size.coerceIn(0.4f, 2.5f))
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
        val offset = unit * 0.070f * element.size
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
