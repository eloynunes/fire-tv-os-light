package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.SleepTimer.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
