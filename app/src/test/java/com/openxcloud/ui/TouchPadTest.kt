package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchPadTest {

    @Test
    fun theDefaultsCarryEveryControl() {
        assertEquals(TouchPad.ids.size, TouchPad.initial().size)
        assertTrue(TouchPad.initial().containsKey("GUIDE"))
    }

    @Test
    fun everyPresetProvidesValidInBoundsControls() {
        TouchPad.Preset.entries.forEach { preset ->
            val layout = TouchPad.preset(preset)
            assertEquals("Preset ${preset.name} must carry every control", TouchPad.ids.size, layout.size)
            layout.values.forEach { el ->
                assertTrue("${preset.name}.${el.id} x out of bounds", el.x in 0.02f..0.98f)
                assertTrue("${preset.name}.${el.id} y out of bounds", el.y in 0.02f..0.98f)
                assertTrue("${preset.name}.${el.id} size out of bounds", el.size in 0.4f..2.5f)
            }
        }
    }

    @Test
    fun aSavedLayoutSurvivesARoundTrip() {
        val layout = LinkedHashMap(TouchPad.initial())
        layout["LSTICK"] = PadElement("LSTICK", 0.32f, 0.44f, 1.4f)
        val decoded = TouchPad.decode(TouchPad.encode(layout))
        assertEquals(0.32f, decoded["LSTICK"]!!.x)
        assertEquals(0.44f, decoded["LSTICK"]!!.y)
        assertEquals(1.4f, decoded["LSTICK"]!!.size)
        assertEquals(TouchPad.initial()["GUIDE"], decoded["GUIDE"])
    }

    @Test
    fun anEmptySaveFallsBackToTheDefaults() {
        assertEquals(TouchPad.initial(), TouchPad.decode(""))
        assertEquals(TouchPad.initial(), TouchPad.decode("{}"))
    }
}
