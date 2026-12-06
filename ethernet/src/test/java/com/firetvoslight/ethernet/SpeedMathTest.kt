package com.firetvoslight.ethernet

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedMathTest {
    @Test fun mbps() {
        assertEquals(100.0, SpeedMath.mbps(12_500_000, 1_000_000_000), 1e-9)   // 12,5 MB em 1 s = 100 Mbps
        assertEquals(0.0, SpeedMath.mbps(0, 1_000_000_000), 0.0)
        assertEquals(0.0, SpeedMath.mbps(10, 0), 0.0)
    }

    @Test fun median() {
        assertEquals(46L, SpeedMath.median(listOf(50, 46, 44)))
        assertEquals(45L, SpeedMath.median(listOf(44, 46)))
        assertEquals(0L, SpeedMath.median(emptyList()))
    }

    @Test fun format() {
        assertEquals("148 Mbps", SpeedMath.format(148.2))
        assertEquals("9,4 Mbps", SpeedMath.format(9.43))
        assertEquals("850 kbps", SpeedMath.format(0.85))
    }
}
