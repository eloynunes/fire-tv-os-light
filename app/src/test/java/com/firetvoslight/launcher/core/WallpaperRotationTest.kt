package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperRotationTest {
    private val h = WallpaperRotation.PERIOD_MS

    @Test fun sameWithinAPeriodAndNextAfterIt() {
        assertEquals(WallpaperRotation.index(10 * h, 12), WallpaperRotation.index(10 * h + h - 1, 12))
        assertEquals((WallpaperRotation.index(10 * h, 12) + 1) % 12, WallpaperRotation.index(11 * h, 12))
    }

    @Test fun wrapsAroundAndStaysInRange() {
        assertEquals(0, WallpaperRotation.index(12 * h, 12))
        for (t in listOf(-5 * h, -1L, 0L, 123_456_789_000L)) {
            val i = WallpaperRotation.index(t, 7)
            assert(i in 0 until 7) { "fora do intervalo: $i" }
        }
    }

    @Test fun emptyListIsSafe() {
        assertEquals(0, WallpaperRotation.index(5 * h, 0))
        assertEquals(0, WallpaperRotation.next(3, 0))
    }

    @Test fun nextCycles() {
        assertEquals(1, WallpaperRotation.next(0, 3))
        assertEquals(0, WallpaperRotation.next(2, 3))
    }
}
