package com.firetvoslight.ethernet.net

import org.junit.Assert.*
import org.junit.Test

class ArpIpv4Test {
    private val HOST_IP = v4("192.0.2.20")
    private val HOST_MAC = hex("02:11:22:33:44:55")

    private fun List<ByteArray>.arpReqFor(ip: ByteArray) = count { isArp(it) && arpOp(it) == 1 && it.copyOfRange(38, 42).contentEquals(ip) }
    private fun List<ByteArray>.ipv4Only() = filter { u16(it, 12) == 0x0800 || u16(it, 12) == 0x0806 }

    private fun bound(): Rig = Rig().also { it.bindDhcp() }

    @Test fun repliesToArpRequestForOurIp() {
        val r = bound()
        r.rx(arpFrame(1, GW_MAC, GW_IP, ByteArray(6), OUR_IP, BC))
        val f = r.take().single()
        assertTrue(isArp(f)); assertEquals(2, arpOp(f))
        assertArrayEquals(GW_MAC, f.copyOfRange(0, 6)); assertArrayEquals(OUR_MAC, f.copyOfRange(6, 12))
        assertArrayEquals(OUR_MAC, f.copyOfRange(22, 28)); assertArrayEquals(OUR_IP, f.copyOfRange(28, 32))
        assertArrayEquals(GW_MAC, f.copyOfRange(32, 38)); assertArrayEquals(GW_IP, f.copyOfRange(38, 42))
    }

    @Test fun ignoresRequestForOtherIp() {
        val r = bound()
        r.rx(arpFrame(1, GW_MAC, GW_IP, ByteArray(6), v4("192.0.2.99"), BC))
        assertTrue(r.take().isEmpty())
    }

    @Test fun learnsOnlyWithMatchingMacInSubnetAndUnicastSender() {
        val r = bound()
        // MAC do ARP diferente do MAC Ethernet
        r.rx(arpFrame(2, HOST_MAC, HOST_IP, OUR_MAC, OUR_IP, OUR_MAC, ethSrc = hex("02:de:ad:be:ef:01")))
        // fora da sub-rede
        r.rx(arpFrame(2, HOST_MAC, v4("198.51.100.5"), OUR_MAC, OUR_IP, OUR_MAC))
        // MAC multicast
        val mc = hex("01:00:5e:00:00:05")
        r.rx(arpFrame(2, mc, HOST_IP, OUR_MAC, OUR_IP, OUR_MAC))
        // broadcast como remetente
        r.rx(arpFrame(2, BC, HOST_IP, OUR_MAC, OUR_IP, OUR_MAC))
        assertEquals(0, r.stack.arpN.size)
        assertTrue(r.stack.sendIp(outPacket(HOST_IP), 0, 40))
        val f = r.take().single()
        assertTrue("deve pedir ARP", isArp(f) && arpOp(f) == 1)
        // aprendizado legítimo
        r.learnHost(HOST_IP, HOST_MAC)
        val out = r.take().single()
        assertEquals(0x0800, u16(out, 12)); assertArrayEquals(HOST_MAC, out.copyOfRange(0, 6))
    }

    @Test fun broadcastRequestsFromOthersDoNotPolluteCache() {
        val r = bound()
        r.rx(arpFrame(1, HOST_MAC, HOST_IP, ByteArray(6), v4("192.0.2.99"), BC))
        assertEquals(0, r.stack.arpN.size)
        // mas pedido direcionado a nós ensina o remetente
        r.rx(arpFrame(1, HOST_MAC, HOST_IP, ByteArray(6), OUR_IP, BC))
        assertEquals(1, r.stack.arpN.size)
    }

    @Test fun parksPacketsAndFlushesOnReply() {
        val r = bound()
        for (i in 1..3) assertTrue(r.stack.sendIp(outPacket(HOST_IP, size = 40 + i), 0, 40 + i))
        val req = r.take()
        assertEquals(1, req.size)                      // uma só requisição
        assertTrue(isArp(req[0]) && arpOp(req[0]) == 1 && req[0].copyOfRange(38, 42).contentEquals(HOST_IP))
        assertEquals(3, r.stack.stats().arpPending)
        r.learnHost(HOST_IP, HOST_MAC)
        val out = r.take()
        assertEquals(3, out.size)
        for ((i, f) in out.withIndex()) {
            assertArrayEquals(HOST_MAC, f.copyOfRange(0, 6)); assertArrayEquals(OUR_MAC, f.copyOfRange(6, 12))
            assertEquals(0x0800, u16(f, 12))
            assertEquals(40 + 1 + i, u16(f, 16))       // ordem preservada
        }
        assertEquals(0, r.stack.stats().arpPending)
    }

    @Test fun parkingIsBoundedPerHopAndTotal() {
        val r = bound()
        var ok = 0
        val dropped0 = r.stack.stats().dropped
        for (i in 1..20) if (r.stack.sendIp(outPacket(HOST_IP), 0, 40)) ok++
        assertEquals(16, ok)
        assertEquals(16, r.stack.stats().arpPending)
        assertEquals(dropped0 + 4, r.stack.stats().dropped)
        // outros próximos saltos: até 64 no total
        var more = 0
        for (h in 21..60) for (k in 1..2) if (r.stack.sendIp(outPacket(v4("192.0.2.$h")), 0, 40)) more++
        assertEquals(48, more)
        assertEquals(64, r.stack.stats().arpPending)
    }

    @Test fun parkedPacketsDroppedAfterThreeRequests() {
        val r = bound()
        val before = r.stack.stats().dropped
        assertTrue(r.stack.sendIp(outPacket(HOST_IP), 0, 40))
        assertEquals(1, r.take().arpReqFor(HOST_IP))    // 1ª requisição
        r.advance(4000, 50)
        assertEquals(2, r.take().arpReqFor(HOST_IP))    // retries a 0,5 s e 1,5 s
        assertEquals(0, r.stack.stats().arpPending)
        assertEquals(before + 1, r.stack.stats().dropped)
        // resposta tardia não libera nada
        r.learnHost(HOST_IP, HOST_MAC)
        assertTrue(r.take().isEmpty())
    }

    @Test fun arpRetrySchedule() {
        val r = bound()
        assertTrue(r.stack.sendIp(outPacket(HOST_IP), 0, 40))
        val t0 = r.clock.t
        val at = arrayListOf(0L)
        r.take()
        repeat(80) {
            r.advance(50)
            val n = r.take().arpReqFor(HOST_IP)
            repeat(n) { at += r.clock.t - t0 }
        }
        assertEquals(3, at.size)
        assertTrue("500 ms: ${at[1]}", at[1] in 500..550)
        assertTrue("1500 ms: ${at[2]}", at[2] in 1500..1550)
        assertEquals(0, r.stack.stats().arpPending)
    }

    @Test fun cacheIsBoundedAndEvictsLeastRecentlyUsed() {
        val r = bound()
        for (i in 1..200) {
            r.clock.t += 1
            r.learnHost(v4("192.0.2.${i + 50}"), hex("02:00:00:00:%02x:%02x".format(i / 256, i % 256)))
        }
        assertEquals(128, r.stack.arpN.size)
        // o mais recente continua presente; o mais antigo foi removido
        assertNotNull(r.stack.arpN.find(v4("192.0.2.250"), 0))
        assertNull(r.stack.arpN.find(v4("192.0.2.51"), 0))
    }

    @Test fun inUseEntriesAreRefreshedByUnicastBeforeExpiry() {
        val r = bound()
        r.advance(3000); r.take()
        r.learnHost(HOST_IP, HOST_MAC)
        r.take()
        var arpBroadcast = 0
        var unicast = 0
        for (sec in 1..300) {
            r.advance(1000, 250)
            assertTrue("pacote deve sair sempre direto (sec=$sec)", r.stack.sendIp(outPacket(HOST_IP), 0, 40))
            for (f in r.take()) {
                if (isArp(f) && arpOp(f) == 1) {
                    if (f.copyOfRange(0, 6).contentEquals(BC)) arpBroadcast++
                    else { unicast++; assertArrayEquals(HOST_MAC, f.copyOfRange(0, 6)); r.learnHost(HOST_IP, HOST_MAC) }
                } else if (u16(f, 12) == 0x0800) assertArrayEquals(HOST_MAC, f.copyOfRange(0, 6))
            }
        }
        assertEquals(0, arpBroadcast)
        assertTrue("refresh unicast ocorreu: $unicast", unicast in 2..6)
    }

    @Test fun idleEntriesAreNotRefreshedAndJustExpire() {
        val r = bound()
        r.advance(3000); r.take()
        r.learnHost(HOST_IP, HOST_MAC)
        r.take()
        r.advance(300_000, 1000)
        assertTrue(r.take().ipv4Only().isEmpty())     // (RS IPv6 lentos continuam: não há roteador)
        assertEquals(0, r.stack.arpN.size)
    }

    @Test fun sendIpOffSubnetUsesGatewayMac() {
        val r = bound()
        r.learnGateway()
        val p = outPacket(v4("8.8.8.8"), size = 100)
        assertTrue(r.stack.sendIp(p, 0, 100))
        val f = r.take().single()
        assertArrayEquals(GW_MAC, f.copyOfRange(0, 6))
        assertEquals(14 + 100, f.size)
        assertArrayEquals(p, f.copyOfRange(14, 114))
        // com offset no buffer e lixo no fim: usa o comprimento total do IP
        val big = ByteArray(300); System.arraycopy(p, 0, big, 50, 100)
        assertTrue(r.stack.sendIp(big, 50, 250))
        assertEquals(114, r.take().single().size)
    }

    @Test fun smallPacketsArePaddedTo60() {
        val r = bound()
        r.learnGateway()
        assertTrue(r.stack.sendIp(outPacket(v4("8.8.8.8"), size = 24), 0, 24))
        val f = r.frames.single()
        assertEquals(60, f.size)
        for (i in 38 until 60) assertEquals(0, f[i].toInt())
    }

    @Test fun missingGatewayEntryParksAndArpsTheGateway() {
        val r = bound()
        assertTrue(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40))
        val f = r.take().single()
        assertTrue(isArp(f)); assertArrayEquals(GW_IP, f.copyOfRange(38, 42))
        r.learnGateway()
        val out = r.take().single()
        assertArrayEquals(GW_MAC, out.copyOfRange(0, 6))
    }

    @Test fun broadcastAndMulticastMacMapping() {
        val r = bound()
        fun dstMac(d: String): ByteArray {
            assertTrue(r.stack.sendIp(outPacket(v4(d)), 0, 40))
            return r.take().single().copyOfRange(0, 6)
        }
        assertArrayEquals(BC, dstMac("255.255.255.255"))
        assertArrayEquals(BC, dstMac("192.0.2.255"))
        assertArrayEquals(hex("01:00:5e:00:00:fb"), dstMac("224.0.0.251"))
        assertArrayEquals(hex("01:00:5e:7f:ff:fa"), dstMac("239.255.255.250"))
        assertArrayEquals(hex("01:00:5e:00:00:01"), dstMac("224.128.0.1"))
    }

    @Test fun sendIpDropsWrongSourceNoLeaseAndGarbage() {
        val r = Rig()
        assertFalse(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40))   // parado
        r.bindDhcp()
        r.learnGateway()
        assertFalse(r.stack.sendIp(outPacket(v4("8.8.8.8"), src = v4("198.51.100.1")), 0, 40))
        assertFalse(r.stack.sendIp(ByteArray(10), 0, 10))
        assertFalse(r.stack.sendIp(ByteArray(40), 0, 40))
        assertFalse(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 30))  // mais curto que o total
        assertFalse(r.stack.sendIp(outPacket(v4("8.8.8.8"), size = 3000), 0, 3000))
        assertTrue(r.take().isEmpty())
        assertTrue(r.logs.none { it.startsWith("sendIp") })
    }

    @Test fun deliversIpv4ForUsBroadcastAndMulticastTrimmed() {
        val r = bound()
        val data = ByteArray(10) { it.toByte() }
        fun frame(dstMac: ByteArray, dstIp: ByteArray) =
            eth(dstMac, GW_MAC, 0x0800, udp4Packet(v4("192.0.2.9"), dstIp, 5000, 6000, data))
        r.rx(frame(OUR_MAC, OUR_IP))
        assertEquals(1, r.delivered.size)
        assertEquals(20 + 8 + 10, r.delivered[0].size)           // sem padding Ethernet
        r.rx(frame(BC, v4("255.255.255.255")))
        r.rx(frame(BC, v4("192.0.2.255")))
        r.rx(frame(hex("01:00:5e:00:00:fb"), v4("224.0.0.251")))
        assertEquals(4, r.delivered.size)
        // não é para nós
        r.rx(frame(OUR_MAC, v4("192.0.2.77")))
        r.rx(frame(hex("02:00:00:00:00:99"), OUR_IP))              // MAC de outro
        assertEquals(4, r.delivered.size)
    }

    @Test fun truncatedAndBogusIpv4FramesAreDropped() {
        val r = bound()
        val p = udp4Packet(v4("192.0.2.9"), OUR_IP, 1, 2, ByteArray(40))
        val trunc = eth(OUR_MAC, GW_MAC, 0x0800, p).copyOf(14 + 30)    // total diz 68, só 30
        r.rx(trunc)
        r.rx(eth(OUR_MAC, GW_MAC, 0x0800, ByteArray(10)))
        r.rx(eth(OUR_MAC, GW_MAC, 0x1234, ByteArray(50)))
        assertTrue(r.delivered.isEmpty())
        assertTrue(r.stack.stats().dropped >= 3)
    }

    @Test fun deliversNothingWithoutLease() {
        val r = Rig()
        r.stack.start(null)
        r.rx(eth(OUR_MAC, GW_MAC, 0x0800, udp4Packet(v4("192.0.2.9"), OUR_IP, 1, 2, ByteArray(4))))
        assertTrue(r.delivered.isEmpty())
    }

    @Test fun gatewayGoesDownAfterThreeFailedProbesAndComesBack() {
        val r = bound()
        r.learnGateway()
        r.take()
        var probes = 0
        var downAt = -1L
        val t0 = r.clock.t
        for (i in 1..32) {
            assertTrue(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40))
            r.advance(250)
            for (f in r.take()) {
                if (isArp(f) && arpOp(f) == 1 && f.copyOfRange(0, 6).contentEquals(GW_MAC)) probes++
            }
            if (downAt < 0 && r.events.contains("gw:false")) downAt = r.clock.t - t0
        }
        assertEquals(3, probes)
        assertTrue("down em $downAt", downAt in 6500..8000)
        assertEquals(1, r.events.count { it == "gw:false" })
        // qualquer quadro do gateway significa que voltou
        r.rx(eth(OUR_MAC, GW_MAC, 0x0800, udp4Packet(GW_IP, OUR_IP, 53, 1000, ByteArray(4))))
        assertEquals("gw:true", r.events.last())
        assertEquals(1, r.events.count { it == "gw:true" })
    }

    @Test fun gatewayProbeAnsweredKeepsHealthy() {
        val r = bound()
        r.learnGateway()
        r.take()
        repeat(60) {
            assertTrue(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40))
            r.advance(500)
            for (f in r.take()) if (isArp(f) && arpOp(f) == 1 && f.copyOfRange(0, 6).contentEquals(GW_MAC)) r.learnGateway()
        }
        assertFalse(r.events.any { it.startsWith("gw:") })
    }

    @Test fun trafficFromGatewayPreventsProbes() {
        val r = bound()
        r.advance(3000)
        r.learnGateway()
        r.take()
        repeat(60) {
            r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40)
            r.rx(eth(OUR_MAC, GW_MAC, 0x0800, udp4Packet(v4("8.8.8.8"), OUR_IP, 53, 1000, ByteArray(4))))
            r.advance(500)
        }
        assertTrue(r.take().none { isArp(it) })
        assertTrue(r.events.none { it.startsWith("gw:") })
    }

    @Test fun idleNeverProbesGateway() {
        val r = bound()
        r.advance(3000)
        r.learnGateway()
        r.take()
        r.advance(200_000, 500)
        assertTrue(r.take().ipv4Only().isEmpty())
        assertTrue(r.events.none { it.startsWith("gw:") })
    }

    @Test fun nextDeadlineIsBoundedAndTracksTimers() {
        val r = Rig()
        assertEquals(r.clock.t + 30_000, r.stack.nextDeadlineMs())
        r.stack.start(null)
        val d = r.stack.nextDeadlineMs()
        assertTrue(d in r.clock.t..(r.clock.t + 2000))
    }

    @Test fun idleDeadlineIsLongWhenBoundAndQuiet() {
        val r = bound()
        r.learnGateway()
        r.advance(5000, 500)   // anúncio gratuito e RS
        val d = r.stack.nextDeadlineMs() - r.clock.t
        assertTrue("d=$d", d >= 5000)
    }

    @Test fun statsCountFramesAndBytes() {
        val r = bound()
        val before = r.stack.stats()
        r.rx(arpFrame(1, GW_MAC, GW_IP, ByteArray(6), OUR_IP, BC))
        val s = r.stack.stats()
        assertEquals(before.rxFrames + 1, s.rxFrames)
        assertEquals(before.rxBytes + 60, s.rxBytes)
        assertEquals(before.txFrames + 1, s.txFrames)
        assertEquals(before.txBytes + 60, s.txBytes)
    }
}
