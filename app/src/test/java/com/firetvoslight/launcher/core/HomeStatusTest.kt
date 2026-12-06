package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.HomeStatus.Net
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStatusTest {
    @Test fun batteryHidesUnknown() {
        assertNull(HomeStatus.battery(null))
        assertNull(HomeStatus.battery(-1))
        assertNull(HomeStatus.battery(101))
    }

    @Test fun batteryLowBelowTwenty() {
        assertEquals(HomeStatus.Battery(82, false), HomeStatus.battery(82))
        assertEquals(HomeStatus.Battery(20, false), HomeStatus.battery(20))
        assertEquals(HomeStatus.Battery(19, true), HomeStatus.battery(19))
        assertEquals(HomeStatus.Battery(0, true), HomeStatus.battery(0))
    }

    @Test fun remoteIsFirstPeripheralWithLevel() {
        assertEquals(82, HomeStatus.remoteLevel(listOf(true to -1, false to 50, true to 82)))
        assertNull(HomeStatus.remoteLevel(listOf(true to -1, false to 50)))
        assertNull(HomeStatus.remoteLevel(emptyList()))
    }

    @Test fun netPrefersCable() {
        assertEquals(Net.Cable, HomeStatus.net(cableOnline = true, wifiConnected = true, wifiValidated = false, wifiSignal = 0))
        assertEquals(Net.Wifi(3), HomeStatus.net(false, true, true, 3))
        assertEquals(Net.Wifi(1), HomeStatus.net(false, true, true, 0))
        assertEquals(Net.Offline, HomeStatus.net(false, true, false, 3))
        assertEquals(Net.Offline, HomeStatus.net(false, false, false, 0))
    }

    @Test fun offlineWaitsBeforeShowing() {
        val d = HomeStatus.OfflineDebounce()
        assertEquals(Net.Wifi(2), d.next(Net.Wifi(2), 0))
        assertEquals(Net.Wifi(2), d.next(Net.Offline, 1_000))
        assertTrue(d.pending)
        assertEquals(Net.Wifi(2), d.next(Net.Offline, 10_999))
        assertEquals(Net.Offline, d.next(Net.Offline, 11_000))
        assertFalse(d.pending)
    }

    @Test fun shortDropNeverShows() {
        val d = HomeStatus.OfflineDebounce()
        d.next(Net.Cable, 0)
        assertEquals(Net.Cable, d.next(Net.Offline, 1_000))
        assertEquals(Net.Cable, d.next(Net.Cable, 5_000))
        assertEquals(Net.Cable, d.next(Net.Offline, 12_000)) // nova queda começa a contar de novo
    }

    @Test fun offlineAtStartShowsAtOnce() {
        assertEquals(Net.Offline, HomeStatus.OfflineDebounce().next(Net.Offline, 0))
    }
}
