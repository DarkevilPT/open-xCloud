package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchPadTest {

    @Test
    fun theDefaultsCarryEveryControl() {
        assertEquals(TouchPad.ids.size, TouchPad.initial().size)
    }

    @Test
    fun aSavedLayoutSurvivesARoundTrip() {
        val layout = LinkedHashMap(TouchPad.initial())
        layout["LSTICK"] = PadElement("LSTICK", 0.32f, 0.44f, 1.4f)
        val decoded = TouchPad.decode(TouchPad.encode(layout))
        assertEquals(0.32f, decoded["LSTICK"]!!.x)
        assertEquals(0.44f, decoded["LSTICK"]!!.y)
        assertEquals(1.4f, decoded["LSTICK"]!!.size)
    }

    @Test
    fun anEmptySaveFallsBackToTheDefaults() {
        assertEquals(TouchPad.initial(), TouchPad.decode(""))
        assertEquals(TouchPad.initial(), TouchPad.decode("{}"))
    }
}
