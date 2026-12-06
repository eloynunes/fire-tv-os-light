package com.firetvoslight.ethernet.net

import org.junit.Assert.assertTrue
import java.util.Random

// Utilitários de teste. O cálculo de checksum aqui é independente do código de produção.

class FakeClock(var t: Long = 1_000_000L) : Clock {
    override fun nowMs() = t
}

fun hex(s: String): ByteArray = s.split(":").map { it.toInt(16).toByte() }.toByteArray()
fun v4(s: String): ByteArray = s.split(".").map { it.toInt().toByte() }.toByteArray()
fun v6(s: String): ByteArray = java.net.InetAddress.getByName(s).address.also { require(it.size == 16) }

fun refCsum(d: ByteArray, off: Int, len: Int, seed: Long = 0): Int {
    var s = seed
    var i = 0
    while (i < len) {
        val hi = d[off + i].toInt() and 0xff
        val lo = if (i + 1 < len) d[off + i + 1].toInt() and 0xff else 0
        s += (hi shl 8) or lo
        i += 2
    }
    while ((s shr 16) != 0L) s = (s and 0xffff) + (s shr 16)
    return (s.inv() and 0xffff).toInt()
}

fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }

val OUR_MAC = hex("02:1a:2b:3c:4d:5e")
val GW_MAC = hex("02:00:00:00:00:01")
val GW_IP = v4("192.0.2.1")
val OUR_IP = v4("192.0.2.50")
val BC = hex("ff:ff:ff:ff:ff:ff")

/** Quadro Ethernet: dst, src, tipo, payload. */
fun eth(dst: ByteArray, src: ByteArray, et: Int, payload: ByteArray): ByteArray {
    val f = ByteArray(14 + payload.size)
    System.arraycopy(dst, 0, f, 0, 6); System.arraycopy(src, 0, f, 6, 6)
    put16(f, 12, et)
    System.arraycopy(payload, 0, f, 14, payload.size)
    return if (f.size < 60) f.copyOf(60) else f
}

fun arpFrame(op: Int, sha: ByteArray, spa: ByteArray, tha: ByteArray, tpa: ByteArray, ethDst: ByteArray, ethSrc: ByteArray = sha): ByteArray {
    val a = ByteArray(28)
    put16(a, 0, 1); put16(a, 2, 0x0800); a[4] = 6; a[5] = 4; put16(a, 6, op)
    System.arraycopy(sha, 0, a, 8, 6); System.arraycopy(spa, 0, a, 14, 4)
    System.arraycopy(tha, 0, a, 18, 6); System.arraycopy(tpa, 0, a, 24, 4)
    return eth(ethDst, ethSrc, 0x0806, a)
}

fun ip4Packet(src: ByteArray, dst: ByteArray, proto: Int, payload: ByteArray): ByteArray {
    val p = ByteArray(20 + payload.size)
    p[0] = 0x45; put16(p, 2, p.size); p[8] = 64; p[9] = proto.toByte()
    System.arraycopy(src, 0, p, 12, 4); System.arraycopy(dst, 0, p, 16, 4)
    System.arraycopy(payload, 0, p, 20, payload.size)
    put16(p, 10, refCsum(p, 0, 20))
    return p
}

fun udp4Packet(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, data: ByteArray): ByteArray {
    val u = ByteArray(8 + data.size)
    put16(u, 0, sport); put16(u, 2, dport); put16(u, 4, u.size)
    System.arraycopy(data, 0, u, 8, data.size)
    val seed = refSum(src) + refSum(dst) + 17 + u.size
    var c = refCsum(u, 0, u.size, seed)
    if (c == 0) c = 0xffff
    put16(u, 6, c)
    return ip4Packet(src, dst, 17, u)
}

private fun refSum(a: ByteArray): Long {
    var s = 0L
    var i = 0
    while (i < a.size) { s += ((a[i].toInt() and 0xff) shl 8) or (a[i + 1].toInt() and 0xff); i += 2 }
    return s
}

// ---------------- DHCP ----------------

class Dhcp(val f: ByteArray) {
    val ip = 14
    val ihl = (f[ip].toInt() and 0xf) * 4
    val udp = ip + ihl
    val d = udp + 8
    val ethDst get() = f.copyOfRange(0, 6)
    val srcIp get() = f.copyOfRange(ip + 12, ip + 16)
    val dstIp get() = f.copyOfRange(ip + 16, ip + 20)
    val sport get() = u16(f, udp)
    val dport get() = u16(f, udp + 2)
    val udpLen get() = u16(f, udp + 4)
    val xid get() = ((u16(f, d + 4) shl 16) or u16(f, d + 6))
    val flags get() = u16(f, d + 10)
    val ciaddr get() = f.copyOfRange(d + 12, d + 16)
    val chaddr get() = f.copyOfRange(d + 28, d + 34)
    val options: Map<Int, ByteArray> by lazy {
        val m = HashMap<Int, ByteArray>()
        var p = d + 240
        val end = udp + udpLen
        while (p < end) {
            val t = f[p].toInt() and 0xff
            if (t == 255) break
            if (t == 0) { p++; continue }
            val l = f[p + 1].toInt() and 0xff
            m[t] = f.copyOfRange(p + 2, p + 2 + l); p += 2 + l
        }
        m
    }
    val type get() = options[53]!![0].toInt()
    fun ipCsumOk() = refCsum(f, ip, ihl) == 0
    fun udpCsumOk(): Boolean {
        val seed = refSum(srcIp) + refSum(dstIp) + 17 + udpLen
        return refCsum(f, udp, udpLen, seed) == 0 && u16(f, udp + 6) != 0
    }
}

fun isDhcp(f: ByteArray) = f.size > 42 && u16(f, 12) == 0x0800 && f[23].toInt() == 17 && u16(f, 34) == 68 && u16(f, 36) == 67

/** Monta uma resposta DHCP do "servidor". */
fun dhcpReply(
    req: Dhcp, type: Int, yiaddr: ByteArray, serverIp: ByteArray = GW_IP, serverMac: ByteArray = GW_MAC,
    mask: String? = "255.255.255.0", router: ByteArray? = GW_IP, dns: List<ByteArray> = listOf(GW_IP),
    lease: Long? = 3600, t1: Long? = null, t2: Long? = null, broadcast: Boolean = true,
    xid: Int = req.xid, chaddr: ByteArray = req.chaddr, extra: ByteArray = ByteArray(0), op: Int = 2,
    cookie: Boolean = true, mtu: Int? = null, domain: String? = null,
): ByteArray {
    val o = java.io.ByteArrayOutputStream()
    fun opt(t: Int, v: ByteArray) { o.write(t); o.write(v.size); o.write(v) }
    opt(53, byteArrayOf(type.toByte()))
    if (type != 6 || true) opt(54, serverIp)
    if (mask != null) opt(1, v4(mask))
    if (router != null) opt(3, router)
    if (dns.isNotEmpty()) opt(6, dns.fold(ByteArray(0)) { a, b -> a + b })
    if (lease != null) opt(51, intBytes(lease))
    if (t1 != null) opt(58, intBytes(t1))
    if (t2 != null) opt(59, intBytes(t2))
    if (mtu != null) opt(26, byteArrayOf((mtu shr 8).toByte(), mtu.toByte()))
    if (domain != null) opt(15, domain.toByteArray())
    o.write(extra)
    o.write(255)
    val opts = o.toByteArray()
    val b = ByteArray(240 + opts.size)
    b[0] = op.toByte(); b[1] = 1; b[2] = 6
    put16(b, 4, xid ushr 16); put16(b, 6, xid and 0xffff)
    put16(b, 10, if (broadcast) 0x8000 else 0)
    if (type != 6) System.arraycopy(yiaddr, 0, b, 16, 4)
    System.arraycopy(chaddr, 0, b, 28, 6)
    if (cookie) { b[236] = 0x63; b[237] = 0x82.toByte(); b[238] = 0x53; b[239] = 0x63 }
    System.arraycopy(opts, 0, b, 240, opts.size)
    val dstIp = if (broadcast) v4("255.255.255.255") else yiaddr
    val ipp = udp4Packet(serverIp, dstIp, 67, 68, b)
    return eth(if (broadcast) BC else OUR_MAC, serverMac, 0x0800, ipp)
}

fun intBytes(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

// ---------------- IPv6 ----------------

fun icmp6(src: ByteArray, dst: ByteArray, type: Int, body: ByteArray, code: Int = 0): ByteArray {
    val m = ByteArray(4 + body.size)
    m[0] = type.toByte(); m[1] = code.toByte()
    System.arraycopy(body, 0, m, 4, body.size)
    val seed = refSum(src) + refSum(dst) + m.size + 58
    put16(m, 2, refCsum(m, 0, m.size, seed))
    return m
}

fun ip6Packet(src: ByteArray, dst: ByteArray, nh: Int, payload: ByteArray, hop: Int = 255): ByteArray {
    val p = ByteArray(40 + payload.size)
    p[0] = 0x60; put16(p, 4, payload.size); p[6] = nh.toByte(); p[7] = hop.toByte()
    System.arraycopy(src, 0, p, 8, 16); System.arraycopy(dst, 0, p, 24, 16)
    System.arraycopy(payload, 0, p, 40, payload.size)
    return p
}

fun mcast6Mac(ip: ByteArray) = byteArrayOf(0x33, 0x33, ip[12], ip[13], ip[14], ip[15])

fun icmp6Frame(ethSrc: ByteArray, ethDst: ByteArray, src: ByteArray, dst: ByteArray, type: Int, body: ByteArray, hop: Int = 255): ByteArray =
    eth(ethDst, ethSrc, 0x86DD, ip6Packet(src, dst, 58, icmp6(src, dst, type, body), hop))

fun raFrame(
    routerLl: ByteArray, routerMac: ByteArray, prefix: String?, valid: Long = 86400, pref: Long = 14400,
    rlife: Int = 1800, rdnss: List<String> = emptyList(), mtu: Int? = null, aFlag: Boolean = true, sla: Boolean = true,
): ByteArray {
    val o = java.io.ByteArrayOutputStream()
    o.write(64); o.write(0x40); o.write(rlife shr 8); o.write(rlife and 0xff)   // hop limit, flags O, lifetime
    o.write(ByteArray(8))                                                         // reachable + retrans
    if (sla) { o.write(1); o.write(1); o.write(routerMac) }
    if (mtu != null) { o.write(5); o.write(1); o.write(ByteArray(2)); o.write(intBytes(mtu.toLong())) }
    if (prefix != null) {
        o.write(3); o.write(4); o.write(64); o.write(if (aFlag) 0xc0 else 0x80)
        o.write(intBytes(valid)); o.write(intBytes(pref)); o.write(ByteArray(4))
        o.write(v6(prefix))
    }
    if (rdnss.isNotEmpty()) {
        o.write(25); o.write(1 + 2 * rdnss.size); o.write(ByteArray(2)); o.write(intBytes(600))
        for (r in rdnss) o.write(v6(r))
    }
    return icmp6Frame(routerMac, hex("33:33:00:00:00:01"), routerLl, v6("ff02::1"), 134, o.toByteArray())
}

fun nsFrame(ethSrc: ByteArray, srcIp: ByteArray, target: ByteArray, sla: Boolean = true, dst: ByteArray? = null, hop: Int = 255): ByteArray {
    val body = ByteArray(4 + 16 + if (sla) 8 else 0)
    System.arraycopy(target, 0, body, 4, 16)
    if (sla) { body[20] = 1; body[21] = 1; System.arraycopy(ethSrc, 0, body, 22, 6) }
    val sn = v6("ff02::1:ff00:0").also { it[13] = target[13]; it[14] = target[14]; it[15] = target[15] }
    val d = dst ?: sn
    return icmp6Frame(ethSrc, if (dst == null) mcast6Mac(sn) else OUR_MAC, srcIp, d, 135, body, hop)
}

fun naFrame(ethSrc: ByteArray, srcIp: ByteArray, dstIp: ByteArray, target: ByteArray, flags: Int = 0x60, tlla: Boolean = true): ByteArray {
    val body = ByteArray(4 + 16 + if (tlla) 8 else 0)
    body[0] = flags.toByte()
    System.arraycopy(target, 0, body, 4, 16)
    if (tlla) { body[20] = 2; body[21] = 1; System.arraycopy(ethSrc, 0, body, 22, 6) }
    return icmp6Frame(ethSrc, OUR_MAC, srcIp, dstIp, 136, body)
}

fun verifyIcmp6(f: ByteArray): Boolean {
    val len = u16(f, 18)
    val seed = refSum(f.copyOfRange(22, 38)) + refSum(f.copyOfRange(38, 54)) + len + 58
    return refCsum(f, 54, len, seed) == 0
}

fun icmpType(f: ByteArray) = f[54].toInt() and 0xff
fun isIcmp6(f: ByteArray, type: Int) = f.size >= 58 && u16(f, 12) == 0x86DD && f[20].toInt() == 58 && icmpType(f) == type
fun isArp(f: ByteArray) = f.size >= 42 && u16(f, 12) == 0x0806
fun arpOp(f: ByteArray) = u16(f, 20)

// ---------------- Rig ----------------

class Rig(val mac: ByteArray = OUR_MAC) {
    val clock = FakeClock()
    val frames = ArrayList<ByteArray>()
    val delivered = ArrayList<ByteArray>()
    val events = ArrayList<String>()
    val logs = ArrayList<String>()
    val readyLeases = ArrayList<Ipv4Lease>()
    val updatedLeases = ArrayList<Ipv4Lease>()
    val ready6 = ArrayList<Ipv6Config>()
    val stack = NetStack(
        mac,
        { b, o, l -> frames.add(b.copyOfRange(o, o + l)); true },
        { b, o, l -> delivered.add(b.copyOfRange(o, o + l)) },
        clock, Random(1234), "FireTV-Cabo", { logs.add(it) },
    )

    init {
        stack.listener = object : NetListener {
            override fun onIpv4Ready(lease: Ipv4Lease) { events.add("v4ready"); readyLeases.add(lease) }
            override fun onIpv4Updated(lease: Ipv4Lease) { events.add("v4updated"); updatedLeases.add(lease) }
            override fun onIpv4Lost(reason: String) { events.add("v4lost:$reason") }
            override fun onIpv6Ready(config: Ipv6Config) { events.add("v6ready"); ready6.add(config) }
            override fun onIpv6Lost(reason: String) { events.add("v6lost:$reason") }
            override fun onGatewayHealth(healthy: Boolean) { events.add("gw:$healthy") }
        }
    }

    fun advance(ms: Long, step: Long = 100) {
        var left = ms
        while (left > 0) {
            val s = minOf(step, left)
            clock.t += s; left -= s
            stack.tick()
        }
    }

    fun rx(f: ByteArray) = stack.onFrame(f, 0, f.size)

    /** Devolve e limpa os quadros enviados (todos têm de ter >= 60 bytes). */
    fun take(): List<ByteArray> {
        val r = ArrayList(frames); frames.clear()
        for (f in r) assertTrue("quadro menor que 60: ${f.size}", f.size >= 60)
        return r
    }

    fun takeDhcp(type: Int? = null): List<Dhcp> =
        take().filter { isDhcp(it) }.map { Dhcp(it) }.filter { type == null || it.type == type }

    /** DHCP completo até IPv4 pronto. Deixa frames limpos. */
    fun bindDhcp(ip: ByteArray = OUR_IP, lease: Long = 3600, t1: Long? = null, t2: Long? = null): Ipv4Lease {
        stack.start(null)
        val disc = takeDhcp(1).single()
        rx(dhcpReply(disc, 2, ip, lease = lease, t1 = t1, t2 = t2))
        val req = takeDhcp(3).single()
        rx(dhcpReply(req, 5, ip, lease = lease, t1 = t1, t2 = t2))
        advance(1000)
        assertTrue(events.toString(), events.contains("v4ready"))
        take()
        return readyLeases.last()
    }

    /** O roteador responde ARP: aprende o MAC do gateway. */
    fun learnGateway() {
        rx(arpFrame(2, GW_MAC, GW_IP, OUR_MAC, OUR_IP, OUR_MAC))
    }

    fun learnHost(ip: ByteArray, m: ByteArray) {
        rx(arpFrame(2, m, ip, OUR_MAC, OUR_IP, OUR_MAC))
    }
}

fun outPacket(dst: ByteArray, src: ByteArray = OUR_IP, size: Int = 40): ByteArray =
    ip4Packet(src, dst, 17, ByteArray(size - 20))
