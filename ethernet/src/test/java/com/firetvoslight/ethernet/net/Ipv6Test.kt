package com.firetvoslight.ethernet.net

import org.junit.Assert.*
import org.junit.Test

class Ipv6Test {
    private val ROUTER_LL = v6("fe80::1")
    private val PREFIX = "2001:db8:5:5900::"
    private val OUR_GLOBAL = v6("2001:db8:5:5900:1a:2bff:fe3c:4d5e")
    private val OUR_LL = v6("fe80::1a:2bff:fe3c:4d5e")
    private val HOST_MAC = hex("02:11:22:33:44:55")

    private fun started(): Rig = Rig().also { it.stack.start(null); it.take() }

    /** Start + RA + DAD completos; deixa frames limpos. */
    private fun ready(rdnss: List<String> = listOf("2001:4860:4860::8888", "2001:4860:4860::8844"), mtu: Int? = 1492): Rig {
        val r = started()
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, rdnss = rdnss, mtu = mtu))
        r.advance(700)
        assertEquals(listOf("v6ready"), r.events)
        r.take()
        return r
    }

    @Test fun linkLocalFromEui64() {
        val r = Rig()
        assertArrayEquals(OUR_LL, r.stack.ndp.ll)
        assertArrayEquals(v6("fe80::1a:2bff:fe3c:4d5e"), r.stack.ndp.ll)
    }

    @Test fun startSendsDadAndRouterSolicitation() {
        val r = Rig()
        r.stack.start(null)
        val fr = r.take().filter { u16(it, 12) == 0x86DD }
        val ns = fr.single { isIcmp6(it, 135) }
        assertTrue(verifyIcmp6(ns))
        assertArrayEquals(ZERO16, ns.copyOfRange(22, 38))                         // origem ::
        assertArrayEquals(v6("ff02::1:ff3c:4d5e"), ns.copyOfRange(38, 54))          // solicited-node
        assertArrayEquals(OUR_LL, ns.copyOfRange(62, 78))
        val rs = fr.single { isIcmp6(it, 133) }
        assertTrue(verifyIcmp6(rs))
        assertArrayEquals(v6("ff02::2"), rs.copyOfRange(38, 54))
        assertArrayEquals(hex("33:33:00:00:00:02"), rs.copyOfRange(0, 6))
        assertEquals(255, rs[21].toInt() and 0xff)
        assertArrayEquals(ZERO16, rs.copyOfRange(22, 38))
    }

    @Test fun routerSolicitationRetriesAtOneAndFourSeconds() {
        val r = Rig()
        r.stack.start(null)
        val t0 = r.clock.t
        val at = ArrayList<Long>()
        repeat(100) {
            for (f in r.take()) if (isIcmp6(f, 133)) at += r.clock.t - t0
            r.advance(100)
        }
        for (f in r.take()) if (isIcmp6(f, 133)) at += r.clock.t - t0
        assertEquals(3, at.size)
        assertTrue(at[0] == 0L)
        assertTrue("${at[1]}", at[1] in 1000..1100)
        assertTrue("${at[2]}", at[2] in 4000..4100)
        // 2ª RS já usa link-local + SLLA (DAD do link-local passou)
    }

    @Test fun raProducesGlobalAddressAfterDadWithRdnss() {
        val r = started()
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, rdnss = listOf("2001:4860:4860::8888", "2001:4860:4860::8844"), mtu = 1492))
        // DAD do global
        val dad = r.take().single { isIcmp6(it, 135) }
        assertArrayEquals(OUR_GLOBAL, dad.copyOfRange(62, 78))
        assertArrayEquals(ZERO16, dad.copyOfRange(22, 38))
        assertTrue(verifyIcmp6(dad))
        assertTrue(r.events.isEmpty())
        r.advance(600)
        assertEquals(listOf("v6ready"), r.events)
        val c = r.ready6.single()
        assertArrayEquals(OUR_GLOBAL, c.address)
        assertEquals(64, c.prefixLength)
        assertArrayEquals(ROUTER_LL, c.routerLinkLocal)
        assertEquals(2, c.dns.size)
        assertArrayEquals(v6("2001:4860:4860::8888"), c.dns[0]); assertArrayEquals(v6("2001:4860:4860::8844"), c.dns[1])
        assertEquals(1492, c.mtu)
        assertTrue(c.validUntilMs > r.clock.t)
        // RA periódico idêntico não repete o evento
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, rdnss = listOf("2001:4860:4860::8888", "2001:4860:4860::8844"), mtu = 1492))
        r.advance(2000)
        assertEquals(1, r.ready6.size)
    }

    private fun raBody(slla: Boolean = true, extra: ByteArray = ByteArray(0)): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        o.write(64); o.write(0x40); o.write(1800 shr 8); o.write(1800 and 0xff); o.write(ByteArray(8))
        if (slla) { o.write(1); o.write(1); o.write(GW_MAC) }
        o.write(extra)
        return o.toByteArray()
    }
    private val ALLN_MAC = hex("33:33:00:00:00:01")

    @Test fun raWithoutAFlagDoesNotCreateAddress() {
        val r = started()
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, aFlag = false))
        r.advance(2000)
        assertTrue(r.events.isEmpty())
        assertTrue(r.take().none { isIcmp6(it, 135) && it.copyOfRange(62, 78).contentEquals(OUR_GLOBAL) })
    }

    @Test fun raWithBadHopLimitOrNonLinkLocalSourceIsIgnored() {
        val r = started()
        r.advance(600)
        r.rx(icmp6Frame(GW_MAC, ALLN_MAC, ROUTER_LL, v6("ff02::1"), 134, raBody(), hop = 64))
        r.rx(icmp6Frame(GW_MAC, ALLN_MAC, v6("2001:db8::1"), v6("ff02::1"), 134, raBody()))
        assertEquals(0, r.stack.ndN.size)
        r.rx(icmp6Frame(GW_MAC, ALLN_MAC, ROUTER_LL, v6("ff02::1"), 134, raBody()))    // controle: válido
        assertEquals(1, r.stack.ndN.size)
    }

    @Test fun raWithZeroLengthOptionIsDiscarded() {
        val r = started()
        r.advance(600)
        r.rx(icmp6Frame(GW_MAC, ALLN_MAC, ROUTER_LL, v6("ff02::1"), 134, raBody(extra = byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0))))
        // opção que ultrapassa o fim
        r.rx(icmp6Frame(GW_MAC, ALLN_MAC, ROUTER_LL, v6("ff02::1"), 134, raBody(extra = byteArrayOf(3, 4, 64, 0xc0.toByte()))))
        assertEquals(0, r.stack.ndN.size)
        assertTrue(r.events.isEmpty())
    }

    @Test fun badIcmpChecksumIsRejected() {
        val r = started()
        r.advance(600)
        val f = raFrame(ROUTER_LL, GW_MAC, PREFIX)
        f[56] = (f[56] + 1).toByte()
        r.rx(f)
        r.advance(2000)
        assertTrue(r.events.isEmpty())
    }

    @Test fun neighborSolicitationForOurAddressesGetsValidNa() {
        val r = ready()
        for (target in listOf(OUR_GLOBAL, OUR_LL)) {
            r.rx(nsFrame(GW_MAC, ROUTER_LL, target))
            val na = r.take().single { isIcmp6(it, 136) }
            assertTrue(verifyIcmp6(na))
            assertArrayEquals(GW_MAC, na.copyOfRange(0, 6))
            assertArrayEquals(target, na.copyOfRange(22, 38))            // origem = alvo
            assertArrayEquals(ROUTER_LL, na.copyOfRange(38, 54))
            assertEquals(255, na[21].toInt() and 0xff)
            assertEquals(0x60, na[58].toInt() and 0xff)                  // solicited + override
            assertArrayEquals(target, na.copyOfRange(62, 78))
            assertEquals(2, na[78].toInt()); assertEquals(1, na[79].toInt())
            assertArrayEquals(OUR_MAC, na.copyOfRange(80, 86))
        }
    }

    @Test fun nsForOtherTargetOrWithBadHopLimitOrTentativeGetsNoReply() {
        val r = ready()
        r.rx(nsFrame(GW_MAC, ROUTER_LL, v6("fe80::dead:beef")))
        r.rx(nsFrame(GW_MAC, ROUTER_LL, OUR_GLOBAL, hop = 10))
        assertTrue(r.take().none { isIcmp6(it, 136) })
    }

    @Test fun nsLearnsNeighborAndUnicastNsAlsoAnswered() {
        val r = ready()
        val host = v6("fe80::211:22ff:fe33:4455")
        r.rx(nsFrame(HOST_MAC, host, OUR_LL, dst = OUR_LL))
        val na = r.take().single { isIcmp6(it, 136) }
        assertArrayEquals(HOST_MAC, na.copyOfRange(0, 6))
        // vizinho aprendido: pacote sai direto
        val p = ip6Packet(OUR_GLOBAL.copyOf(), host, 17, ByteArray(20))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        assertArrayEquals(HOST_MAC, r.take().single().copyOfRange(0, 6))
    }

    @Test fun nsLearningRequiresMatchingLinkLayerOption() {
        val r = ready()
        val host = v6("fe80::211:22ff:fe33:4455")
        // SLLA diz um MAC, a origem Ethernet é outra
        val body = ByteArray(4 + 16 + 8)
        System.arraycopy(OUR_LL, 0, body, 4, 16); body[20] = 1; body[21] = 1; System.arraycopy(hex("02:aa:aa:aa:aa:aa"), 0, body, 22, 6)
        r.rx(icmp6Frame(HOST_MAC, OUR_MAC, host, OUR_LL, 135, body))
        r.take()
        val p = ip6Packet(OUR_GLOBAL.copyOf(), host, 17, ByteArray(20))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        assertTrue("deve resolver por NS", isIcmp6(r.take().single(), 135))
    }

    @Test fun dadConflictOnLinkLocalDisablesIpv6() {
        val r = started()
        r.rx(naFrame(HOST_MAC, v6("fe80::9"), v6("ff02::1"), OUR_LL))
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX))
        r.advance(2000)
        assertTrue(r.events.isEmpty())
    }

    @Test fun dadConflictOnGlobalPreventsReady() {
        val r = started()
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX))
        r.take()
        r.rx(naFrame(HOST_MAC, OUR_GLOBAL, v6("ff02::1"), OUR_GLOBAL))
        r.advance(2000)
        assertTrue(r.events.isEmpty())
    }

    @Test fun otherHostDadForOurAddressIsDefended() {
        val r = ready()
        r.rx(nsFrame(HOST_MAC, ZERO16, OUR_GLOBAL, sla = false))
        val na = r.take().single { isIcmp6(it, 136) }
        assertArrayEquals(v6("ff02::1"), na.copyOfRange(38, 54))
        assertEquals(0x20, na[58].toInt() and 0xff)
        assertTrue(verifyIcmp6(na))
    }

    @Test fun routerLifetimeZeroReportsLost() {
        val r = ready()
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, rlife = 0))
        assertEquals(listOf("v6ready", "v6lost:router lifetime 0"), r.events)
        // v6 deixa de passar
        val p = ip6Packet(OUR_GLOBAL.copyOf(), v6("2001:db8::1"), 17, ByteArray(20))
        assertFalse(r.stack.sendIp(p, 0, p.size))
    }

    @Test fun routerLifetimeExpiryReportsLostAndRecovers() {
        val r = ready()
        r.advance(1_801_000, 1000)
        assertEquals("v6lost:router lifetime expired", r.events.last())
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX))
        assertEquals("v6ready", r.events.last())       // prefixo ainda válido: sem novo DAD
        assertEquals(2, r.ready6.size)
    }

    @Test fun prefixExpiryReportsLost() {
        val r = started()
        r.advance(600)
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX, valid = 100, pref = 50))
        r.advance(1000)
        assertEquals(listOf("v6ready"), r.events)
        r.advance(100_000, 1000)
        assertEquals(listOf("v6ready", "v6lost:prefix expired"), r.events)
    }

    @Test fun sendIpV6ToOffLinkUsesRouterMacFromRa() {
        val r = ready()
        val p = ip6Packet(OUR_GLOBAL.copyOf(), v6("2001:4860:4860::8888"), 17, ByteArray(30))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        val f = r.take().single()
        assertArrayEquals(GW_MAC, f.copyOfRange(0, 6))
        assertEquals(0x86DD, u16(f, 12))
        assertArrayEquals(p, f.copyOfRange(14, 14 + p.size))
    }

    @Test fun sendIpV6ResolvesOnLinkNeighborWithNsAndFlushesOnNa() {
        val r = ready()
        val host = v6("2001:db8:5:5900::abcd")
        val p = ip6Packet(OUR_GLOBAL.copyOf(), host, 17, ByteArray(30))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        val ns = r.take().single()
        assertTrue(isIcmp6(ns, 135)); assertTrue(verifyIcmp6(ns))
        assertArrayEquals(v6("ff02::1:ff00:abcd"), ns.copyOfRange(38, 54))
        assertArrayEquals(hex("33:33:ff:00:ab:cd"), ns.copyOfRange(0, 6))
        assertArrayEquals(host, ns.copyOfRange(62, 78))
        assertArrayEquals(OUR_LL, ns.copyOfRange(22, 38))
        assertEquals(1, ns[78].toInt()); assertArrayEquals(OUR_MAC, ns.copyOfRange(80, 86))
        assertEquals(2, r.stack.stats().arpPending)
        r.rx(naFrame(HOST_MAC, host, OUR_GLOBAL, host))
        val out = r.take()
        assertEquals(2, out.size)
        for (f in out) { assertArrayEquals(HOST_MAC, f.copyOfRange(0, 6)); assertArrayEquals(p, f.copyOfRange(14, 14 + p.size)) }
        assertEquals(0, r.stack.stats().arpPending)
    }

    @Test fun unsolicitedNaForUnknownNeighborIsNotCached() {
        val r = ready()
        val host = v6("2001:db8:5:5900::abcd")
        r.rx(naFrame(HOST_MAC, host, OUR_GLOBAL, host))
        val p = ip6Packet(OUR_GLOBAL.copyOf(), host, 17, ByteArray(30))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        assertTrue(isIcmp6(r.take().single(), 135))
    }

    @Test fun sendIpV6ParkedPacketsDropAfterRetries() {
        val r = ready()
        val p = ip6Packet(OUR_GLOBAL.copyOf(), v6("2001:db8:5:5900::77"), 17, ByteArray(30))
        assertTrue(r.stack.sendIp(p, 0, p.size))
        r.advance(4000, 50)
        assertEquals(3, r.take().count { isIcmp6(it, 135) })
        assertEquals(0, r.stack.stats().arpPending)
    }

    @Test fun sendIpV6MulticastMappingAndSourceRules() {
        val r = ready()
        val mc = ip6Packet(OUR_GLOBAL.copyOf(), v6("ff02::fb"), 17, ByteArray(30))
        assertTrue(r.stack.sendIp(mc, 0, mc.size))
        assertArrayEquals(hex("33:33:00:00:00:fb"), r.take().single().copyOfRange(0, 6))
        // origem link-local é permitida
        val ll = ip6Packet(v6("fe80::1234"), v6("ff02::fb"), 17, ByteArray(30))
        assertTrue(r.stack.sendIp(ll, 0, ll.size))
        r.take()
        // origem desconhecida e :: são descartadas
        assertFalse(r.stack.sendIp(ip6Packet(v6("2001:db8::5"), v6("ff02::fb"), 17, ByteArray(30)).let { it }, 0, 70))
        assertFalse(r.stack.sendIp(ip6Packet(ZERO16, v6("ff02::fb"), 17, ByteArray(30)), 0, 70))
        // comprimento do payload maior que o buffer
        assertFalse(r.stack.sendIp(mc, 0, 50))
        assertTrue(r.take().isEmpty())
    }

    @Test fun sendIpV6WithoutIpv6ConfigIsDropped() {
        val r = started()
        val p = ip6Packet(OUR_GLOBAL.copyOf(), v6("2001:db8::1"), 17, ByteArray(30))
        assertFalse(r.stack.sendIp(p, 0, p.size))
    }

    @Test fun deliversIpv6ForUsAndMulticastButNotNdp() {
        val r = ready()
        fun frame(dstMac: ByteArray, dst: ByteArray, src: ByteArray = v6("2001:db8::9")) =
            eth(dstMac, GW_MAC, 0x86DD, ip6Packet(src, dst, 17, ByteArray(4), hop = 64))
        r.rx(frame(OUR_MAC, OUR_GLOBAL))
        r.rx(frame(OUR_MAC, OUR_LL))
        r.rx(frame(hex("33:33:00:00:00:01"), v6("ff02::1")))
        r.rx(frame(hex("33:33:ff:3c:4d:5e"), v6("ff02::1:ff3c:4d5e")))
        assertEquals(4, r.delivered.size)
        assertEquals(44, r.delivered[0].size)               // 40 + 4, sem o padding Ethernet
        r.rx(frame(OUR_MAC, v6("2001:db8:5:5900::99")))
        r.rx(frame(hex("02:00:00:00:00:99"), OUR_GLOBAL))
        assertEquals(4, r.delivered.size)
        // NDP nunca vai para o TUN, mesmo para nós
        r.rx(nsFrame(GW_MAC, ROUTER_LL, OUR_GLOBAL))
        r.rx(raFrame(ROUTER_LL, GW_MAC, PREFIX))
        r.rx(naFrame(GW_MAC, ROUTER_LL, OUR_GLOBAL, ROUTER_LL))
        assertEquals(4, r.delivered.size)
    }

    @Test fun truncatedIpv6AndIcmpFramesDoNotThrow() {
        val r = ready()
        val ra = raFrame(ROUTER_LL, GW_MAC, PREFIX, rdnss = listOf("2001:db8::1"), mtu = 1500)
        for (n in 14..ra.size) r.rx(ra.copyOf(n))
        val ns = nsFrame(GW_MAC, ROUTER_LL, OUR_GLOBAL)
        for (n in 14..ns.size) r.rx(ns.copyOf(n))
        assertTrue(r.logs.toString(), r.logs.none { it.startsWith("onFrame") })
    }
}
