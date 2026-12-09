package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.SleepTimer.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    private val min = 60_000L

    @Test fun cycleGoesThroughOptionsAndOff() {
        assertEquals(15, SleepTimer.next(null))
        assertEquals(30, SleepTimer.next(15))
        assertEquals(90, SleepTimer.next(60))
        assertNull(SleepTimer.next(120))
        assertEquals(15, SleepTimer.next(7)) // valor estranho recomeça
    }

    @Test fun stages() {
        val end = 60 * min
        assertNull(SleepTimer.stage(end, end - 6 * min))
        assertEquals(Stage.WARN_EARLY, SleepTimer.stage(end, end - 5 * min))
        assertEquals(Stage.WARN_LAST, SleepTimer.stage(end, end - min))
        assertEquals(Stage.OFF, SleepTimer.stage(end, end))
        assertEquals(Stage.OFF, SleepTimer.stage(end, end + 10 * min))
    }

    @Test fun alarmsInOrder() {
        val end = 15 * min
        assertEquals(end - 5 * min, SleepTimer.nextAlarm(end, 0, null))
        assertEquals(end - min, SleepTimer.nextAlarm(end, end - 5 * min, Stage.WARN_EARLY))
        assertEquals(end, SleepTimer.nextAlarm(end, end - min, Stage.WARN_LAST))
    }

    @Test fun alarmSkipsPassedWarnings() {
        val end = 3 * min // ex.: "mais 30 min" não, mas um relógio que pulou
        assertEquals(end - min, SleepTimer.nextAlarm(end, 0, null))
        assertEquals(end, SleepTimer.nextAlarm(end, end - 30_000, null))
    }

    @Test fun minutesLeftRoundsUp() {
        assertEquals(15, SleepTimer.minutesLeft(15 * min, 0))
        assertEquals(1, SleepTimer.minutesLeft(15 * min, 15 * min - 1))
        assertEquals(0, SleepTimer.minutesLeft(15 * min, 15 * min))
    }

    @Test fun alexaCallsSpacedAndRepeated() {
        val calls = SleepTimer.ALEXA_CALLS_MS
        assertEquals(0L, calls.first())
        assertTrue(calls.size >= 4)
        assertEquals(calls.sorted(), calls)
        assertEquals(calls.distinct(), calls)
    }

    @Test fun waitBeforeNeverNegative() {
        assertEquals(10_000L, SleepTimer.waitBefore(30_000L, 20_000L))
        assertEquals(0L, SleepTimer.waitBefore(10_000L, 25_000L))
    }

    @Test fun alexaOnlyWhileTvOn() {
        assertTrue(SleepTimer.shouldCallAlexa(0, true))
        assertTrue(SleepTimer.shouldCallAlexa(0, null))
        assertFalse(SleepTimer.shouldCallAlexa(0, false))
        // Repetir com a TV desligada ou sem sinal faz a Alexa falar no quarto.
        assertTrue(SleepTimer.shouldCallAlexa(1, true))
        assertFalse(SleepTimer.shouldCallAlexa(1, false))
        assertFalse(SleepTimer.shouldCallAlexa(3, null))
    }
}
