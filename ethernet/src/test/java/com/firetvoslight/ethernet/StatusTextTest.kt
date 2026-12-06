package com.firetvoslight.ethernet

import com.firetvoslight.ethernet.CableState.Phase
import com.firetvoslight.ethernet.CableState.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class StatusTextTest {
    private val tz = TimeZone.getTimeZone("America/Sao_Paulo")
    // 2026-12-06 15:59 em São Paulo (UTC-3) = 18:59 UTC.
    private val at = 1796583540000L

    @Test fun linkSpeed() {
        assertEquals("1 Gb/s", StatusText.link(1000))
        assertEquals("2,5 Gb/s", StatusText.link(2500))
        assertEquals("100 Mb/s", StatusText.link(100))
    }

    @Test fun sublineOnline() {
        assertEquals("Cabo a 1 Gb/s · Wi‑Fi de reserva", StatusText.subline(Snapshot(phase = Phase.ONLINE, linkMbps = 1000)))
        assertEquals("Ligue o cabo de rede no adaptador", StatusText.subline(Snapshot(phase = Phase.CABLE_UNPLUGGED)))
        assertEquals("detalhe", StatusText.subline(Snapshot(phase = Phase.RETRYING, detail = "detalhe")))
    }

    @Test fun usageOnlyWhenOnline() {
        val s = Snapshot(phase = Phase.ONLINE, rxBytes = 155_000_000, txBytes = 120_000_000)
        assertEquals("155 MB baixados · 120 MB enviados", StatusText.usage(s))
        assertNull(StatusText.usage(s.copy(phase = Phase.GATEWAY_DOWN)))
        assertEquals("0,3 MB baixados · 1,5 GB enviados", StatusText.usage(s.copy(rxBytes = 300_000, txBytes = 1_500_000_000)))
    }

    @Test fun detailRowsUseDocumentationAddresses() {
        val s = Snapshot(phase = Phase.ONLINE, ipv4 = "192.0.2.10", gateway = "192.0.2.1", linkMbps = 1000)
        assertEquals(listOf("Velocidade do cabo" to "1 Gb/s", "Endereço IPv4" to "192.0.2.10", "Roteador" to "192.0.2.1"), StatusText.detailRows(s))
    }

    @Test fun measuredAtToday() {
        assertEquals("Medido pelo cabo hoje às 15:59", StatusText.measuredAt("pelo cabo", at, at + 3_600_000, tz))
    }

    @Test fun measuredAtYesterdayAndBefore() {
        assertEquals("Medido pelo Wi‑Fi ontem às 15:59", StatusText.measuredAt("pelo Wi‑Fi", at, at + 86_400_000, tz))
        assertEquals("Medido pelo cabo em 06/12 às 15:59", StatusText.measuredAt("pelo cabo", at, at + 3 * 86_400_000L, tz))
    }
}
