package com.firetvoslight.ethernet.net

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger

class RobustnessTest {

    @Test fun ipv4HeaderChecksumKnownVector() {
        // exemplo clássico: 4500 0073 0000 4000 4011 [b861] c0a8 0001 c0a8 00c7
        val h = hex("45:00:00:73:00:00:40:00:40:11:00:00:c0:a8:00:01:c0:a8:00:c7")
        assertEquals(0xb861, Pk.checksum(h, 0, 20))
        h[10] = 0xb8.toByte(); h[11] = 0x61
        assertEquals(0, Pk.checksum(h, 0, 20))
        assertEquals(0xb861, refCsum(hex("45:00:00:73:00:00:40:00:40:11:00:00:c0:a8:00:01:c0:a8:00:c7"), 0, 20))
    }

    @Test fun checksumHandlesOddLengthAndOffsets() {
        val d = ByteArray(33) { (it * 7).toByte() }
        for (off in 0..3) for (len in 0..20) {
            assertEquals(refCsum(d, off, len), Pk.checksum(d, off, len))
        }
    }

    @Test fun producedUdpAndIcmp6ChecksumsMatchReference() {
        val r = Rig()
        r.stack.start(null)
        for (f in r.take()) {
            if (isDhcp(f)) { val d = Dhcp(f); assertTrue(d.ipCsumOk()); assertTrue(d.udpCsumOk()) }
            else if (u16(f, 12) == 0x86DD) assertTrue(verifyIcmp6(f))
        }
    }

    @Test fun randomGarbageNeverThrows() {
        val r = Rig()
        r.bindDhcp()
        r.learnGateway()
        val rnd = Random(99)
        val dsts = listOf(OUR_MAC, BC, hex("33:33:00:00:00:01"), hex("01:00:5e:00:00:fb"), hex("33:33:ff:3c:4d:5e"))
        val types = intArrayOf(0x0800, 0x0806, 0x86DD, 0x1234)
        repeat(30_000) {
            val len = rnd.nextInt(200)
            val f = ByteArray(len).also { rnd.nextBytes(it) }
            if (len >= 14 && rnd.nextInt(4) != 0) {
                System.arraycopy(dsts[rnd.nextInt(dsts.size)], 0, f, 0, 6)
                put16(f, 12, types[rnd.nextInt(types.size)])
                if (rnd.nextBoolean()) f[6] = (f[6].toInt() and 0xfe).toByte()
                if (u16(f, 12) == 0x0800 && len > 14 && rnd.nextBoolean()) f[14] = 0x45
                if (u16(f, 12) == 0x86DD && len > 14 && rnd.nextBoolean()) { f[14] = 0x60; if (len > 20) f[20] = 58 }
                if (u16(f, 12) == 0x0806 && len > 20 && rnd.nextBoolean()) { put16(f, 14, 1); put16(f, 16, 0x0800); f[18] = 6; f[19] = 4 }
            }
            r.stack.onFrame(f, 0, len)
            r.stack.sendIp(f, 0, len)
            if (len > 0) r.stack.onFrame(f, rnd.nextInt(len), rnd.nextInt(300) - 50)
            if (it % 500 == 0) r.advance(100)
        }
        assertTrue(r.logs.toString(), r.logs.none { it.startsWith("onFrame") || it.startsWith("sendIp") || it.startsWith("tick") })
    }

    @Test fun mutatedValidFramesNeverThrow() {
        val r = Rig()
        r.stack.start(null)
        val disc = r.takeDhcp(1).single()
        val seeds = listOf(
            dhcpReply(disc, 2, OUR_IP), dhcpReply(disc, 5, OUR_IP), dhcpReply(disc, 6, OUR_IP),
            raFrame(v6("fe80::1"), GW_MAC, "2001:db8:5:5900::", rdnss = listOf("2001:4860:4860::8888"), mtu = 1500),
            nsFrame(GW_MAC, v6("fe80::1"), v6("fe80::1a:2bff:fe3c:4d5e")),
            naFrame(GW_MAC, v6("fe80::1"), v6("ff02::1"), v6("fe80::1a:2bff:fe3c:4d5e")),
            arpFrame(1, GW_MAC, GW_IP, ByteArray(6), OUR_IP, BC),
            arpFrame(2, GW_MAC, GW_IP, OUR_MAC, OUR_IP, OUR_MAC),
        )
        val rnd = Random(5)
        repeat(40_000) {
            val f = seeds[rnd.nextInt(seeds.size)].copyOf(if (rnd.nextInt(5) == 0) rnd.nextInt(300) else seeds[0].size.coerceAtLeast(0))
            repeat(1 + rnd.nextInt(4)) { if (f.isNotEmpty()) f[rnd.nextInt(f.size)] = rnd.nextInt().toByte() }
            val n = if (rnd.nextInt(3) == 0) rnd.nextInt(f.size + 1) else f.size
            r.stack.onFrame(f, 0, n)
            if (it % 200 == 0) { r.advance(500); r.frames.clear() }
        }
        assertTrue(r.logs.toString(), r.logs.none { it.startsWith("onFrame") || it.startsWith("tick") })
    }

    @Test fun invalidArgumentsAreHandled() {
        val r = Rig()
        r.stack.start(null)
        r.stack.onFrame(ByteArray(10), 5, 100)
        r.stack.onFrame(ByteArray(10), -1, 5)
        r.stack.onFrame(ByteArray(0), 0, 0)
        assertFalse(r.stack.sendIp(ByteArray(10), 5, 100))
        assertFalse(r.stack.sendIp(ByteArray(10), -1, 5))
        r.stack.stop(true)
        r.stack.stop(false)
        r.stack.tick()
        r.stack.onFrame(ByteArray(60), 0, 60)
    }

    @Test fun restartAfterStopWorks() {
        val r = Rig()
        r.bindDhcp()
        r.stack.stop(false)
        r.events.clear()
        r.bindDhcp()
        assertEquals(listOf("v4ready"), r.events)
    }

    private class Light {
        @Volatile var capture = true
        val cap = ArrayList<ByteArray>()
        val sent = java.util.concurrent.atomic.AtomicLong()
        val got = java.util.concurrent.atomic.AtomicLong()
    }

    /** Pilha com sinks que não alocam (depois do handshake), já com IPv4 e IPv6 prontos. */
    private fun lightStack(clock: FakeClock, l: Light): NetStack {
        val s = NetStack(
            OUR_MAC,
            { b, o, n -> if (l.capture) synchronized(l.cap) { l.cap.add(b.copyOfRange(o, o + n)) }; l.sent.addAndGet(n.toLong()); true },
            { _, _, n -> l.got.addAndGet(n.toLong()) },
            clock, Random(1),
        )
        s.start(null)
        val disc = Dhcp(l.cap.first { isDhcp(it) }); l.cap.clear()
        val offer = dhcpReply(disc, 2, OUR_IP); s.onFrame(offer, 0, offer.size)
        val req = Dhcp(l.cap.first { isDhcp(it) && Dhcp(it).type == 3 })
        val ack = dhcpReply(req, 5, OUR_IP); s.onFrame(ack, 0, ack.size)
        repeat(12) { clock.t += 100; s.tick() }
        val arp = arpFrame(2, GW_MAC, GW_IP, OUR_MAC, OUR_IP, OUR_MAC); s.onFrame(arp, 0, arp.size)
        val ra = raFrame(v6("fe80::1"), GW_MAC, "2001:db8:5:5900::"); s.onFrame(ra, 0, ra.size)
        repeat(12) { clock.t += 100; s.tick() }
        l.capture = false
        assertNotNull(s.v4); assertNotNull(s.v6)
        return s
    }

    /** O caminho quente (sendIp resolvido e entrega de IPv4/IPv6) não deve alocar por pacote. */
    @Test fun hotPathDoesNotAllocate() {
        // java.lang.management não está no classpath de compilação (android.jar): reflexão
        val bean: Any
        val m: java.lang.reflect.Method
        try {
            bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)!!
            m = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", java.lang.Long.TYPE)
        } catch (e: Exception) { org.junit.Assume.assumeNoException(e); return }
        fun alloc(id: Long): Long = m.invoke(bean, id) as Long
        val l = Light()
        val s = lightStack(FakeClock(), l)
        val mine = v6("2001:db8:5:5900:1a:2bff:fe3c:4d5e")
        val out4 = outPacket(v4("8.8.8.8"), size = 1200)
        val out6 = ip6Packet(mine, v6("2001:4860:4860::8888"), 17, ByteArray(1000))
        val mc4 = outPacket(v4("224.0.0.251"), size = 100)
        val in4 = eth(OUR_MAC, GW_MAC, 0x0800, udp4Packet(v4("8.8.8.8"), OUR_IP, 53, 1000, ByteArray(1000)))
        val in6 = eth(OUR_MAC, GW_MAC, 0x86DD, ip6Packet(v6("2001:4860:4860::8888"), mine, 17, ByteArray(1000), hop = 60))
        fun round() {
            s.sendIp(out4, 0, out4.size); s.sendIp(out6, 0, out6.size); s.sendIp(mc4, 0, mc4.size)
            s.onFrame(in4, 0, in4.size); s.onFrame(in6, 0, in6.size)
        }
        repeat(30_000) { round() }          // aquece JIT
        val id = Thread.currentThread().id
        val before = alloc(id)
        repeat(20_000) { round() }
        val used = alloc(id) - before
        assertTrue("alocou $used bytes em 100000 pacotes", used < 20_000)
        assertTrue(l.sent.get() > 0 && l.got.get() > 0)
    }

    /** sendIp (TUN) e onFrame/tick (USB) em paralelo: sem exceções nem deadlock. */
    @Test fun concurrentThreadsAreSafe() {
        val clock = FakeClock()
        val l = Light()
        val s = lightStack(clock, l)
        val errors = AtomicInteger()
        val usb = Thread {
            val rnd = Random(3)
            try {
                for (i in 1..20_000) {
                    val host = v4("192.0.2.${100 + rnd.nextInt(100)}")
                    val f = arpFrame(2, hex("02:00:00:00:00:%02x".format(host[3].toInt() and 0xff)), host, OUR_MAC, OUR_IP, OUR_MAC)
                    clock.t += 20
                    s.onFrame(f, 0, f.size)
                    if (i % 5 == 0) s.tick()
                    s.nextDeadlineMs()
                    s.stats()
                }
            } catch (e: Throwable) { errors.incrementAndGet() }
        }
        val tun = Thread {
            val rnd = Random(4)
            try {
                for (i in 0 until 40_000) {
                    val dst = if (rnd.nextBoolean()) v4("192.0.2.${100 + rnd.nextInt(100)}") else v4("8.8.8.8")
                    s.sendIp(outPacket(dst), 0, 40)
                }
            } catch (e: Throwable) { errors.incrementAndGet() }
        }
        usb.start(); tun.start()
        usb.join(60_000); tun.join(60_000)
        assertFalse(usb.isAlive || tun.isAlive)
        assertEquals(0, errors.get())
        assertTrue(l.sent.get() > 0)
    }
}
