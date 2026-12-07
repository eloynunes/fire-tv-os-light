package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IconBackdropTest {
    private val white = 0xFFFFFFFF.toInt()
    private val clear = 0x00000000

    private fun icon(w: Int, h: Int, edge: (x: Int, y: Int) -> Int, center: Int = 0xFF112233.toInt()): IntArray =
        IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val border = x < w / 5 || x >= w - w / 5 || y < h / 5 || y >= h - h / 5
            if (border) edge(x, y) else center
        }

    @Test fun solidEdgeGivesThatColor() {
        assertEquals(white, IconBackdrop.edgeColor(icon(100, 100, { _, _ -> white }), 100, 100))
    }

    @Test fun roundedTransparentCornersAreIgnored() {
        val px = icon(100, 100, { x, y -> if ((x < 6 || x > 93) && (y < 6 || y > 93)) clear else white })
        assertEquals(white, IconBackdrop.edgeColor(px, 100, 100))
    }

    @Test fun transparentEdgeGivesNull() {
        assertNull(IconBackdrop.edgeColor(icon(100, 100, { _, _ -> clear }), 100, 100))
    }

    @Test fun multicolorEdgeGivesNull() {
        val px = icon(100, 100, { x, _ -> if (x < 50) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() })
        assertNull(IconBackdrop.edgeColor(px, 100, 100))
    }

    @Test fun tooSmallOrShortArrayGivesNull() {
        assertNull(IconBackdrop.edgeColor(IntArray(16) { white }, 4, 4))
        assertNull(IconBackdrop.edgeColor(IntArray(10), 100, 100))
    }
}
