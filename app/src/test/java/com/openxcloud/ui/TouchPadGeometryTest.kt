package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchPadGeometryTest {

    private val element = PadElement("ABXY", 0.83f, 0.37f, 1f)
    private val width = 2558
    private val height = 1216
    private val unit = 1216f

    @Test
    fun theFaceButtonsSitInTheXboxDiamond() {
        val positions = TouchPad.abxyPositions(element, width, height, unit)
        val y = positions["Y"]!!
        val x = positions["X"]!!
        val b = positions["B"]!!
        val a = positions["A"]!!

        assertTrue("Y sits above A", y.second < a.second)
        assertTrue("X sits left of B", x.first < b.first)
        assertEquals(y.first, a.first)
        assertEquals(x.second, b.second)
    }

    @Test
    fun everyPressLandsOnTheButtonItIsDrawnUnder() {
        val positions = TouchPad.abxyPositions(element, width, height, unit)
        val radius = unit * 0.05f
        val names = listOf("Y", "X", "B", "A")
        names.forEach { expected ->
            val centre = positions[expected]!!
            val hit = names.firstOrNull { name ->
                val other = positions[name]!!
                Math.hypot(
                    (centre.first - other.first).toDouble(),
                    (centre.second - other.second).toDouble(),
                ) <= radius
            }
            assertEquals(expected, hit)
        }
    }
}
