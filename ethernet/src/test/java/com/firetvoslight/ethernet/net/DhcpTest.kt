package com.firetvoslight.ethernet.net

import org.junit.Assert.*
import org.junit.Test

class DhcpTest {

    @Test fun fullHandshakeProducesValidPacketsAndLease() {
        val r = Rig()
        r.stack.start(null)
        // DISCOVER sai imediatamente
        val fr = r.take()
        assertEquals(1, fr.count { isDhcp(it) })
        val disc = Dhcp(fr.first { isDhcp(it) })
        assertEquals(1, disc.type)
        assertArrayEquals(BC, disc.ethDst)
        assertArrayEquals(v4("0.0.0.0"), disc.srcIp)
        assertArrayEquals(v4("255.255.255.255"), disc.dstIp)
        assertEquals(68, disc.sport); assertEquals(67, disc.dport)
        assertTrue("checksum IP", disc.ipCsumOk())
        assertTrue("checksum UDP", disc.udpCsumOk())
        assertArrayEquals(OUR_MAC, disc.chaddr)
        assertEquals(0x8000, disc.flags)
        assertArrayEquals(byteArrayOf(1) + OUR_MAC, disc.options[61])
        assertEquals("FireTV-Cabo", String(disc.options[12]!!))
        assertEquals("android-dhcp-9", String(disc.options[60]!!))
        assertArrayEquals(byteArrayOf(1, 3, 6, 15, 26, 28, 51, 54, 58, 59, 119), disc.options[55])
        assertArrayEquals(byteArrayOf(0x05, 0xdc.toByte()), disc.options[57])
        assertNull(disc.options[50]); assertNull(disc.options[54])
        assertTrue("BOOTP >= 300", disc.udpLen - 8 >= 300)

        r.rx(dhcpReply(disc, 2, OUR_IP))
        val req = r.takeDhcp(3).single()
        assertEquals(disc.xid, req.xid)
        assertArrayEquals(OUR_IP, req.options[50]); assertArrayEquals(GW_IP, req.options[54])
        assertTrue(req.ipCsumOk() && req.udpCsumOk())

        r.rx(dhcpReply(req, 5, OUR_IP, mtu = 1492, domain = "lan", t1 = 1000, t2 = 2000))
        // sondagem ARP: sender 0.0.0.0, alvo = IP oferecido; ainda não anuncia
        val probes = r.take().filter { isArp(it) }
        assertEquals(1, probes.size)
        assertArrayEquals(v4("0.0.0.0"), probes[0].copyOfRange(28, 32))
        assertArrayEquals(OUR_IP, probes[0].copyOfRange(38, 42))
        assertFalse(r.events.contains("v4ready"))
        r.advance(1000)
        assertEquals(listOf("v4ready"), r.events)
        val l = r.readyLeases.single()
        assertArrayEquals(OUR_IP, l.address); assertEquals(24, l.prefixLength)
        assertArrayEquals(GW_IP, l.gateway); assertEquals(3600, l.leaseSeconds)
        assertEquals(1000, l.renewSeconds); assertEquals(2000, l.rebindSeconds)
        assertEquals(1492, l.mtu); assertEquals("lan", l.domain)
        assertArrayEquals(GW_IP, l.serverId)
        assertEquals(1, l.dns.size)
        // anúncio gratuito: 1 já saiu na ativação, outro 1 s depois
        val garp = r.take().filter { isArp(it) && it.copyOfRange(28, 32).contentEquals(OUR_IP) }
        assertEquals(1, garp.size)
        assertArrayEquals(OUR_IP, garp[0].copyOfRange(28, 32)); assertArrayEquals(OUR_IP, garp[0].copyOfRange(38, 42))
        r.advance(1100)
        assertEquals(1, r.take().count { isArp(it) && it.copyOfRange(28, 32).contentEquals(OUR_IP) })
        assertEquals(Dhcp4.State.BOUND, r.stack.dhcpState())
    }

    @Test fun defaultT1T2AndProbeIsFast() {
        val r = Rig()
        r.bindDhcp(lease = 800)
        val l = r.readyLeases.single()
        assertEquals(400, l.renewSeconds); assertEquals(700, l.rebindSeconds)
    }

    @Test fun readyWithinAboutOneSecondOfAck() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        r.rx(dhcpReply(disc, 2, OUR_IP)); val req = r.takeDhcp(3).single()
        r.rx(dhcpReply(req, 5, OUR_IP))
        r.advance(700); assertTrue(r.events.isEmpty())
        r.advance(300); assertEquals(listOf("v4ready"), r.events)
    }

    @Test fun offerCanBeUnicastToOfferedIp() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        r.rx(dhcpReply(disc, 2, OUR_IP, broadcast = false))
        assertEquals(1, r.takeDhcp(3).size)
    }

    @Test fun initRebootSuccessSendsRequestWithOption50Only() {
        val r = Rig()
        val prev = Ipv4Lease(OUR_IP, 24, GW_IP, listOf(GW_IP), GW_IP, 3600, 1800, 3150, null, null, r.clock.t - 10_000)
        r.stack.start(prev)
        val fr = r.takeDhcp()
        assertEquals(1, fr.size)
        val req = fr[0]
        assertEquals(3, req.type)
        assertArrayEquals(OUR_IP, req.options[50]); assertNull(req.options[54])
        assertArrayEquals(v4("0.0.0.0"), req.ciaddr)
        assertArrayEquals(BC, req.ethDst)
        assertEquals(Dhcp4.State.REBOOTING, r.stack.dhcpState())
        r.rx(dhcpReply(req, 5, OUR_IP))
        r.advance(1000)
        assertEquals(listOf("v4ready"), r.events)
    }

    @Test fun initRebootNakFallsBackToDiscover() {
        val r = Rig()
        val prev = Ipv4Lease(OUR_IP, 24, GW_IP, emptyList(), GW_IP, 3600, 1800, 3150, null, null, r.clock.t)
        r.stack.start(prev)
        val req = r.takeDhcp(3).single()
        r.rx(dhcpReply(req, 6, OUR_IP))
        val disc = r.takeDhcp(1)
        assertEquals(1, disc.size)
        assertTrue(r.events.isEmpty())
        assertNotEquals(req.xid, disc[0].xid)
    }

    @Test fun initRebootTwoTimeoutsFallBack() {
        val r = Rig()
        val prev = Ipv4Lease(OUR_IP, 24, GW_IP, emptyList(), GW_IP, 3600, 1800, 3150, null, null, r.clock.t)
        r.stack.start(prev)
        val seq = ArrayList<Int>()
        seq += r.takeDhcp().map { it.type }
        repeat(60) { r.advance(100); seq += r.takeDhcp().map { it.type } }
        assertEquals(listOf(3, 3, 1), seq.take(3))
    }

    @Test fun expiredPreviousLeaseGoesStraightToDiscover() {
        val r = Rig()
        val prev = Ipv4Lease(OUR_IP, 24, GW_IP, emptyList(), GW_IP, 100, 50, 87, null, null, r.clock.t - 200_000)
        r.stack.start(prev)
        assertEquals(listOf(1), r.takeDhcp().map { it.type })
    }

    @Test fun discoverBackoffIsExponentialWithJitter() {
        val r = Rig()
        r.stack.start(null)
        r.take()
        val times = ArrayList<Long>()
        val t0 = r.clock.t
        times += 0
        repeat(400) { r.advance(100); if (r.takeDhcp(1).isNotEmpty()) times += r.clock.t - t0 }
        val gaps = times.zipWithNext { a, b -> b - a }
        assertTrue(gaps.toString(), gaps.size >= 4)
        val exp = listOf(1000L, 2000L, 4000L, 8000L, 16000L)
        for (i in gaps.indices.take(5)) assertTrue("gap $i = ${gaps[i]}", gaps[i] in (exp[i] - 600)..(exp[i] + 600))
    }

    @Test fun repliesWithBadHeaderAreIgnored() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        val good = dhcpReply(disc, 2, OUR_IP)
        // xid errado
        r.rx(dhcpReply(disc, 2, OUR_IP, xid = disc.xid + 1))
        // chaddr errado
        r.rx(dhcpReply(disc, 2, OUR_IP, chaddr = hex("02:99:88:77:66:55")))
        // op = 1
        r.rx(dhcpReply(disc, 2, OUR_IP, op = 1))
        // sem magic cookie
        r.rx(dhcpReply(disc, 2, OUR_IP, cookie = false))
        // checksum IP corrompido
        r.rx(good.copyOf().also { it[24] = (it[24] + 1).toByte() })
        // checksum UDP corrompido
        r.rx(good.copyOf().also { it[300] = (it[300] + 1).toByte() })
        // porta de origem errada
        r.rx(good.copyOf().also { it[35] = 99 })
        // destino IP que não é nosso nem broadcast
        r.rx(dhcpReply(disc, 2, OUR_IP, broadcast = false).copyOf().also { it[33] = 99 })
        assertTrue(r.takeDhcp(3).isEmpty())
        assertEquals(Dhcp4.State.SELECTING, r.stack.dhcpState())
        r.rx(good)
        assertEquals(1, r.takeDhcp(3).size)
    }

    @Test fun truncatedOrMalformedOptionsNeverThrow() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        // OFFER sem opção 53 e com opção truncada no fim: ignorado
        r.rx(dhcpReply(disc, 2, OUR_IP, extra = byteArrayOf(51, 4, 0)))   // truncada, mas tem 53: ainda vale a oferta
        assertEquals(1, r.takeDhcp(3).size)
        assertTrue(r.logs.none { it.startsWith("onFrame") })
    }

    @Test fun parseOptionsHandlesPadEndAndTruncation() {
        val m = DhcpMsg()
        val o = byteArrayOf(0, 0, 53, 1, 5, 1, 4, -1, -1, -1, 0, 51, 4, 0, 0, 14, 16, 3, 8, 1, 2, 3, 4, 5, 6, 7, 8, 255.toByte(), 6, 4, 9, 9, 9, 9)
        DhcpCodec.parseOptions(o, 0, o.size, m)
        assertEquals(5, m.type)
        assertEquals(3600L, m.lease)
        assertEquals(2, m.routers.size)
        assertTrue(m.dns.isEmpty())    // depois do END
        // truncado no meio do valor
        val m2 = DhcpMsg()
        val t = byteArrayOf(53, 1, 5, 51, 4, 0, 0)
        DhcpCodec.parseOptions(t, 0, t.size, m2)
        assertEquals(5, m2.type); assertEquals(-1L, m2.lease)
        // tag sem byte de tamanho
        val m3 = DhcpMsg()
        DhcpCodec.parseOptions(byteArrayOf(53, 1, 2, 54), 0, 4, m3)
        assertEquals(2, m3.type); assertNull(m3.serverId)
        // opção de tamanho zero e router com 6 bytes (só 1 endereço)
        val m4 = DhcpMsg()
        val z = byteArrayOf(53, 0, 3, 6, 1, 2, 3, 4, 5, 6, 15, 3, 'a'.code.toByte(), 'b'.code.toByte(), 0, 255.toByte())
        DhcpCodec.parseOptions(z, 0, z.size, m4)
        assertEquals(0, m4.type); assertEquals(1, m4.routers.size); assertEquals("ab", m4.domain)
        // domínio com lixo é descartado
        val m5 = DhcpMsg()
        DhcpCodec.parseOptions(byteArrayOf(15, 2, 1, 2), 0, 4, m5)
        assertNull(m5.domain)
        // limites inválidos nunca lançam
        DhcpCodec.parseOptions(byteArrayOf(), 0, 0, DhcpMsg())
        DhcpCodec.parseOptions(byteArrayOf(1, 100), 0, 50, DhcpMsg())
    }

    @Test fun ackWithoutValidMaskOrAddressIsRejected() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        r.rx(dhcpReply(disc, 2, OUR_IP))
        val req = r.takeDhcp(3).single()
        r.rx(dhcpReply(req, 5, OUR_IP, mask = "255.0.255.0"))
        r.rx(dhcpReply(req, 5, v4("0.0.0.0")))
        r.advance(1500)
        assertTrue(r.events.isEmpty())
    }

    @Test fun renewAtT1IsUnicastToServerAndAckUpdatesWithoutTeardown() {
        val r = Rig()
        r.bindDhcp(t1 = 1000, t2 = 2000)
        r.advance(990_000, 1000)
        r.take()
        r.learnGateway()           // MAC do servidor/gateway no cache
        r.advance(10_000, 500)
        val req = r.takeDhcp(3)
        assertTrue(req.isNotEmpty())
        val q = req[0]
        assertArrayEquals(GW_MAC, q.ethDst)
        assertArrayEquals(GW_IP, q.dstIp); assertArrayEquals(OUR_IP, q.srcIp)
        assertArrayEquals(OUR_IP, q.ciaddr)
        assertNull(q.options[50]); assertNull(q.options[54])
        assertEquals(0, q.flags)
        assertTrue(q.ipCsumOk() && q.udpCsumOk())
        assertEquals(Dhcp4.State.RENEWING, r.stack.dhcpState())
        r.rx(dhcpReply(q, 5, OUR_IP, broadcast = false, lease = 7200, dns = listOf(v4("1.1.1.1"))))
        assertEquals(listOf("v4ready", "v4updated"), r.events)
        assertEquals(Dhcp4.State.BOUND, r.stack.dhcpState())
        assertArrayEquals(v4("1.1.1.1"), r.updatedLeases.single().dns[0])
    }

    @Test fun renewWithoutCachedServerMacResolvesViaArp() {
        val r = Rig()
        r.bindDhcp(t1 = 1000, t2 = 2000)
        r.advance(990_000, 1000)
        r.take()
        repeat(40) { if (r.frames.none { isArp(it) }) r.advance(500) }
        val fr = r.take()
        val arp = fr.filter { isArp(it) && arpOp(it) == 1 && it.copyOfRange(38, 42).contentEquals(GW_IP) }
        assertTrue(arp.isNotEmpty())
        assertTrue(fr.none { isDhcp(it) })
        // resposta ARP libera o DHCPREQUEST parqueado
        r.learnGateway()
        val req = r.takeDhcp(3)
        assertEquals(1, req.size)
        assertArrayEquals(GW_MAC, req[0].ethDst)
    }

    @Test fun rebindAfterT2IsBroadcastAndNewAddressTearsDown() {
        val r = Rig()
        r.bindDhcp(t1 = 1000, t2 = 2000)
        r.advance(2_005_000, 1000)
        val fr = r.takeDhcp(3)
        val rb = fr.last { it.ethDst.contentEquals(BC) }
        assertArrayEquals(BC, rb.ethDst); assertArrayEquals(v4("255.255.255.255"), rb.dstIp)
        assertArrayEquals(OUR_IP, rb.ciaddr); assertArrayEquals(OUR_IP, rb.srcIp)
        assertNull(rb.options[50]); assertNull(rb.options[54])
        assertEquals(Dhcp4.State.REBINDING, r.stack.dhcpState())
        val newIp = v4("192.0.2.77")
        r.rx(dhcpReply(rb, 5, newIp))
        assertEquals(listOf("v4ready", "v4lost:address changed"), r.events)
        r.advance(1000)
        assertEquals(listOf("v4ready", "v4lost:address changed", "v4ready"), r.events)
        assertArrayEquals(newIp, r.readyLeases.last().address)
    }

    @Test fun rebindAckWithSameAddressingJustUpdates() {
        val r = Rig()
        r.bindDhcp(t1 = 1000, t2 = 2000)
        r.advance(2_005_000, 1000)
        val rb = r.takeDhcp(3).last()
        r.rx(dhcpReply(rb, 5, OUR_IP))
        assertEquals(listOf("v4ready", "v4updated"), r.events)
    }

    @Test fun leaseExpiryReportsLostAndRestartsDiscover() {
        val r = Rig()
        r.bindDhcp(lease = 600)
        r.advance(590_000, 1000)
        r.take()
        assertEquals(listOf("v4ready"), r.events)
        r.advance(20_000, 500)
        assertEquals(listOf("v4ready", "v4lost:lease expired"), r.events)
        assertTrue(r.takeDhcp(1).isNotEmpty())
        // sem configuração: sendIp descarta
        assertFalse(r.stack.sendIp(outPacket(v4("8.8.8.8")), 0, 40))
    }

    @Test fun nakWhileRenewingTearsDownAndRestarts() {
        val r = Rig()
        r.bindDhcp(t1 = 1000, t2 = 2000)
        r.advance(990_000, 1000)
        r.take()
        r.learnGateway()
        r.advance(10_000, 500)
        val q = r.takeDhcp(3).first()
        r.rx(dhcpReply(q, 6, OUR_IP, broadcast = false))
        assertEquals(listOf("v4ready", "v4lost:DHCPNAK"), r.events)
        assertTrue(r.takeDhcp(1).isNotEmpty())
    }

    @Test fun stopWithReleaseSendsUnicastRelease() {
        val r = Rig()
        r.bindDhcp()
        r.learnGateway()
        r.take()
        r.stack.stop(true)
        val rel = r.takeDhcp(7).single()
        assertArrayEquals(GW_MAC, rel.ethDst)
        assertArrayEquals(GW_IP, rel.dstIp); assertArrayEquals(OUR_IP, rel.ciaddr)
        assertArrayEquals(GW_IP, rel.options[54])
        assertTrue(rel.ipCsumOk() && rel.udpCsumOk())
    }

    @Test fun stopWithoutReleaseSendsNothing() {
        val r = Rig()
        r.bindDhcp()
        r.stack.stop(false)
        assertTrue(r.take().isEmpty())
    }

    @Test fun duplicateAddressDuringProbeSendsDeclineAndRetriesLater() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        r.rx(dhcpReply(disc, 2, OUR_IP)); val req = r.takeDhcp(3).single()
        r.rx(dhcpReply(req, 5, OUR_IP))
        r.take()
        // outro host responde à sondagem
        val other = hex("02:aa:bb:cc:dd:ee")
        r.rx(arpFrame(2, other, OUR_IP, OUR_MAC, OUR_IP, OUR_MAC))
        val dec = r.takeDhcp(4).single()
        assertArrayEquals(OUR_IP, dec.options[50]); assertArrayEquals(GW_IP, dec.options[54])
        r.advance(2000)
        assertTrue(r.events.isEmpty())
        r.advance(9000)
        assertTrue(r.takeDhcp(1).isNotEmpty())
    }

    @Test fun passiveConflictDefendsOnceThenDeclines() {
        val r = Rig()
        r.bindDhcp()
        val other = hex("02:aa:bb:cc:dd:ee")
        r.rx(arpFrame(1, other, OUR_IP, ZERO6, OUR_IP, BC))     // gratuito de outro host com o nosso IP
        val d1 = r.take()
        assertEquals(1, d1.size)
        assertTrue(isArp(d1[0]) && d1[0].copyOfRange(28, 32).contentEquals(OUR_IP) && d1[0].copyOfRange(0, 6).contentEquals(BC))
        assertEquals(listOf("v4ready"), r.events)
        r.advance(1000)
        r.take()
        r.rx(arpFrame(1, other, OUR_IP, ZERO6, OUR_IP, BC))
        assertEquals(1, r.takeDhcp(4).size)
        assertEquals(listOf("v4ready", "v4lost:address conflict"), r.events)
    }
}
