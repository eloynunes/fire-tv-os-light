package com.firetvoslight.ethernet

import com.firetvoslight.ethernet.CableNotice.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CableNoticeTest {
    @Test fun firstConnectionIsSilent() {
        val n = CableNotice()
        assertNull(n.phase(false, 0))
        assertNull(n.check(60_000))
        assertNull(n.phase(true, 61_000))
    }

    @Test fun dropAfterFiveSecondsThenBack() {
        val n = CableNotice()
        n.phase(true, 0)
        assertNull(n.phase(false, 1_000))
        assertNull(n.check(5_999))
        assertEquals(Event.DROPPED, n.check(6_000))
        assertNull(n.check(20_000)) // uma vez só
        assertNull(n.phase(false, 21_000)) // outra fase fora do ar não repete
        assertEquals(Event.RESTORED, n.phase(true, 30_000))
        assertNull(n.phase(true, 31_000))
    }

    @Test fun shortBlipIsSilent() {
        val n = CableNotice()
        n.phase(true, 0)
        n.phase(false, 1_000)
        assertNull(n.phase(true, 4_000))
        assertNull(n.check(10_000))
    }

    @Test fun dropCountsFromFirstOfflinePhase() {
        val n = CableNotice()
        n.phase(true, 0)
        n.phase(false, 1_000)          // cabo solto
        assertNull(n.phase(false, 3_000)) // depois sem adaptador: não reinicia a contagem
        assertEquals(Event.DROPPED, n.phase(false, 6_500))
    }
}
