package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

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

    @Test
    fun stickAxesApplyRadialCircularClampingAndDeadzone() {
        // Inside deadzone -> neutral (0, 0)
        val (cx, cy) = TouchPad.computeStickAxes(4f, -3f, 100f, 0.08f)
        assertEquals(0f, cx, 0.0001f)
        assertEquals(0f, cy, 0.0001f)

        // Full cardinal right -> (1, 0)
        val (rx, ry) = TouchPad.computeStickAxes(140f, 0f, 100f, 0.08f)
        assertEquals(1f, rx, 0.001f)
        assertEquals(0f, ry, 0.001f)

        // Far diagonal corner -> radially clamped to unit circle (~0.707, ~-0.707), never (1, -1)
        val (dx, dy) = TouchPad.computeStickAxes(160f, -160f, 100f, 0.08f)
        val mag = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        assertEquals(1f, mag, 0.01f)
        assertTrue("Diagonal X should be ~0.707", dx in 0.68f..0.73f)
        assertTrue("Diagonal Y should be ~-0.707", dy in -0.73f..-0.68f)
    }

    @Test
    fun dpadResolvesEightWayCardinalsDiagonalsAndCenterDeadzone() {
        val r = 100f
        assertEquals(emptySet<String>(), TouchPad.computeDpadDirections(0f, 0f, r))
        assertEquals(emptySet<String>(), TouchPad.computeDpadDirections(10f, -10f, r))
        assertEquals(setOf("UP"), TouchPad.computeDpadDirections(0f, -70f, r))
        assertEquals(setOf("DOWN"), TouchPad.computeDpadDirections(0f, 70f, r))
        assertEquals(setOf("LEFT"), TouchPad.computeDpadDirections(-70f, 0f, r))
        assertEquals(setOf("RIGHT"), TouchPad.computeDpadDirections(70f, 0f, r))
        assertEquals(setOf("UP", "RIGHT"), TouchPad.computeDpadDirections(65f, -65f, r))
        assertEquals(setOf("DOWN", "LEFT"), TouchPad.computeDpadDirections(-65f, 65f, r))
        assertEquals(setOf("UP", "LEFT"), TouchPad.computeDpadDirections(-65f, -65f, r))
        assertEquals(setOf("DOWN", "RIGHT"), TouchPad.computeDpadDirections(65f, 65f, r))
    }
}
