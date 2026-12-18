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
        "LT" to PadElement("LT", 0.0725f, 0.055f),
        "LB" to PadElement("LB", 0.075f, 0.120f),
        "RT" to PadElement("RT", 0.9225f, 0.055f),
        "RB" to PadElement("RB", 0.9205f, 0.120f),
        "DPAD" to PadElement("DPAD", 0.150f, 0.380f),
        "LSTICK" to PadElement("LSTICK", 0.190f, 0.700f),
        "RSTICK" to PadElement("RSTICK", 0.810f, 0.700f),
        "ABXY" to PadElement("ABXY", 0.830f, 0.370f),
        "L3" to PadElement("L3", 0.165f, 0.925f),
        "R3" to PadElement("R3", 0.835f, 0.925f),
        "VIEW" to PadElement("VIEW", 0.450f, 0.9325f),
        "MENU" to PadElement("MENU", 0.550f, 0.9325f),
    )

    fun initial(): Map<String, PadElement> = defaults

    /** Reads a saved layout, filling in any control the saved one does not carry. */
    fun decode(raw: String?): Map<String, PadElement> {
        if (raw.isNullOrBlank()) return defaults
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return defaults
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
