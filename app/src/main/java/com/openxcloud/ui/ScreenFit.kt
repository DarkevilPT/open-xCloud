package com.openxcloud.ui

/** The 16:9 box a stream occupies inside a panel, which is what fit mode resizes the surface to. */
object ScreenFit {

    fun fitted(widthPx: Int, heightPx: Int): Pair<Int, Int> {
        val width = minOf(widthPx, heightPx * 16 / 9)
        return width to width * 9 / 16
    }
}
