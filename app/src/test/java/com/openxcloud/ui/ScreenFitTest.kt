package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenFitTest {

    @Test
    fun aWidePanelGetsPillarsEitherSide() {
        val (width, height) = ScreenFit.fitted(2400, 1080)
        assertEquals(1920, width)
        assertEquals(1080, height)
    }

    @Test
    fun aSixteenByNinePanelFillsExactly() {
        val (width, height) = ScreenFit.fitted(1920, 1080)
        assertEquals(1920, width)
        assertEquals(1080, height)
    }

    @Test
    fun aTallPanelGetsBarsAboveAndBelow() {
        val (width, height) = ScreenFit.fitted(1080, 2400)
        assertEquals(1080, width)
        assertEquals(607, height)
    }
}
