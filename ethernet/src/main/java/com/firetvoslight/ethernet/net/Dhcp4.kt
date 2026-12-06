package com.firetvoslight.ethernet.net

import java.util.Arrays

/** Campos úteis de uma mensagem DHCP (opções já interpretadas). */
internal class DhcpMsg {
    var type = 0
    var serverId: ByteArray? = null
    var mask: ByteArray? = null
    val routers = ArrayList<ByteArray>(2)
    val dns = ArrayList<ByteArray>(3)
    var domain: String? = null
    var mtu = -1
    var lease = -1L
    var t1 = -1L
    var t2 = -1L
}

internal object DhcpCodec {
    /**
     * Lê opções em [off, end). Pad (0) e End (255) tratados; opção truncada encerra a leitura
     * mantendo o que já foi lido. Nunca lança.
     */
    fun parseOptions(b: ByteArray, off: Int, end: Int, m: DhcpMsg) {
        var p = off
        val lim = minOf(end, b.size)
        while (p < lim) {
            val tag = Pk.u8(b, p)
            if (tag == 0) { p++; continue }
            if (tag == 255) break
            if (p + 1 >= lim) break
            val l = Pk.u8(b, p + 1)
            val v = p + 2
            if (v + l > lim) break
            when (tag) {
                53 -> if (l >= 1) m.type = Pk.u8(b, v)
                54 -> if (l >= 4) m.serverId = Pk.copy(b, v, 4)
                1 -> if (l >= 4) m.mask = Pk.copy(b, v, 4)
                3 -> { var i = 0; while (i + 4 <= l) { m.routers.add(Pk.copy(b, v + i, 4)); i += 4 } }
                6 -> { var i = 0; while (i + 4 <= l) { m.dns.add(Pk.copy(b, v + i, 4)); i += 4 } }
                15 -> {
                    var n = l
                    while (n > 0 && b[v + n - 1].toInt() == 0) n--
                    var ok = n > 0
                    for (i in 0 until n) { val ch = Pk.u8(b, v + i); if (ch < 0x20 || ch > 0x7e) ok = false }
                    if (ok) m.domain = String(b, v, n, Charsets.US_ASCII)
                }
                26 -> if (l >= 2) m.mtu = Pk.u16(b, v)
                51 -> if (l >= 4) m.lease = Pk.u32(b, v)
                58 -> if (l >= 4) m.t1 = Pk.u32(b, v)
                59 -> if (l >= 4) m.t2 = Pk.u32(b, v)
            }
            p = v + l
        }
    }
}

/**
 * Cliente DHCPv4 (RFC 2131). Todos os métodos exigem o lock da pilha.
 * Depois do ACK há uma sondagem ARP rápida (~0,8 s) antes de anunciar o IP ao serviço.
 */
internal class Dhcp4(private val c: NetStack, hostname: String) {
    enum class State { IDLE, INIT, SELECTING, REQUESTING, INIT_REBOOT, REBOOTING, PROBING, BOUND, RENEWING, REBINDING }

    private companion object {
        const val DISCOVER = 1; const val OFFER = 2; const val REQUEST = 3; const val DECLINE = 4
        const val ACK = 5; const val NAK = 6; const val RELEASE = 7
        const val BOOTP_MIN = 300
        const val DECLINE_WAIT_MS = 10_000L
        const val MAX_LEASE_S = 30L * 24 * 3600
        val PRL = byteArrayOf(1, 3, 6, 15, 26, 28, 51, 54, 58, 59, 119)
        val VENDOR = "android-dhcp-9".toByteArray(Charsets.US_ASCII)
    }

    var state = State.IDLE
        private set
    private val host: ByteArray = hostname.filter { it.code in 0x21..0x7e }.take(63).toByteArray(Charsets.US_ASCII)

    private var xid = 0
    private var txStart = 0L
    private var nextAt = Long.MAX_VALUE
    private var attempt = 0
    private var offerIp: ByteArray? = null
    private var offerServer: ByteArray? = null
    private var reqStart = 0L
    private var lease: Ipv4Lease? = null
    private var probing: Ipv4Lease? = null
    private var announced = false
    private var t1At = 0L
    private var t2At = 0L
    private var expAt = 0L
    private var nakStreak = 0
    private var ipId = 1

    fun reset() {
        state = State.IDLE; nextAt = Long.MAX_VALUE; attempt = 0
        offerIp = null; offerServer = null; lease = null; probing = null; announced = false; nakStreak = 0
    }

    fun deadline(): Long = nextAt

    // ---------- início / fim ----------

    fun start(prev: Ipv4Lease?, now: Long) {
        reset()
        if (prev != null && prev.address.size == 4 && prev.leaseSeconds > 0 &&
            now < prev.obtainedAtMs + prev.leaseSeconds * 1000L
        ) {
            offerIp = prev.address.copyOf()
            newXid(now)
            attempt = 0
            reqStart = now
            sendReboot(now)
        } else beginInit(now)
    }

    fun stop(release: Boolean, now: Long) {
        val l = lease
        val cfg = c.v4
        if (release && announced && l != null && cfg != null) {
            val len = build(RELEASE, l.address, l.serverId, l.address, false, null, l.serverId, false, now)
            val server = l.serverId
            val si = Pk.i32(server, 0)
            val nh: ByteArray? = if ((si and cfg.mask) == cfg.net) server else cfg.gw
            val m = nh?.let { c.arpN.find(it, 0)?.mac } ?: BCAST_MAC
            c.emitCtl(m, ET_IP4, len)
        }
        reset()
    }

    private fun newXid(now: Long) { xid = c.rnd.nextInt(); txStart = now }

    private fun backoff(n: Int): Long {
        val base = minOf(1000L shl minOf(n, 4), 16000L)
        return maxOf(base + c.rnd.nextInt(1001) - 500, 250L)
    }

    // ---------- transmissões ----------

    private fun beginInit(now: Long) {
        newXid(now); attempt = 0; offerIp = null; offerServer = null
        sendDiscover(now)
    }

    private fun sendDiscover(now: Long) {
        state = State.SELECTING
        attempt++
        val len = build(DISCOVER, ZERO4, BCAST4, null, true, null, null, true, now)
        c.emitCtl(BCAST_MAC, ET_IP4, len)
        nextAt = now + backoff(attempt - 1)
    }

    private fun sendReboot(now: Long) {
        state = State.REBOOTING
        attempt++
        val len = build(REQUEST, ZERO4, BCAST4, null, true, offerIp, null, true, now)
        c.emitCtl(BCAST_MAC, ET_IP4, len)
        nextAt = now + backoff(attempt - 1)
    }

    private fun sendRequesting(now: Long) {
        state = State.REQUESTING
        attempt++
        val len = build(REQUEST, ZERO4, BCAST4, null, true, offerIp, offerServer, true, now)
        c.emitCtl(BCAST_MAC, ET_IP4, len)
        nextAt = now + backoff(attempt - 1)
    }

    private fun startRenew(now: Long) {
        state = State.RENEWING
        newXid(now); reqStart = now; attempt = 0
        sendRenew(now)
    }

    private fun sendRenew(now: Long) {
        val l = lease ?: return
        attempt++
        val len = build(REQUEST, l.address, l.serverId, l.address, false, null, null, true, now)
        c.transmitV4Locked(c.ctl, ETH_HDR, len, now)
        nextAt = minOf(now + maxOf(60_000L, (t2At - now) / 2), t2At)
    }

    private fun startRebind(now: Long) {
        state = State.REBINDING
        newXid(now); reqStart = now; attempt = 0
        sendRebind(now)
    }

    private fun sendRebind(now: Long) {
        val l = lease ?: return
        attempt++
        val len = build(REQUEST, l.address, BCAST4, l.address, false, null, null, true, now)
        c.emitCtl(BCAST_MAC, ET_IP4, len)
        nextAt = minOf(now + maxOf(60_000L, (expAt - now) / 2), expAt)
    }

    private fun sendDecline(l: Ipv4Lease, now: Long) {
        val len = build(DECLINE, ZERO4, BCAST4, null, false, l.address, l.serverId, false, now)
        c.emitCtl(BCAST_MAC, ET_IP4, len)
    }

    private val BCAST4 = byteArrayOf(-1, -1, -1, -1)

    /** Monta IP+UDP+BOOTP+opções em ctl[14..]; devolve o tamanho do pacote IP. */
    private fun build(
        type: Int, src: ByteArray, dst: ByteArray, ciaddr: ByteArray?, bcastFlag: Boolean,
        reqIp: ByteArray?, serverId: ByteArray?, full: Boolean, now: Long,
    ): Int {
        val b = c.ctl
        val ip = ETH_HDR
        val udp = ip + 20
        val d = udp + 8
        Arrays.fill(b, ip, d + BOOTP_MIN, 0)
        b[d] = 1; b[d + 1] = 1; b[d + 2] = 6
        Pk.p32(b, d + 4, xid)
        Pk.p16(b, d + 8, minOf(65535L, maxOf(0L, (now - txStart) / 1000L)).toInt())
        Pk.p16(b, d + 10, if (bcastFlag) 0x8000 else 0)
        if (ciaddr != null) System.arraycopy(ciaddr, 0, b, d + 12, 4)
        System.arraycopy(c.mac, 0, b, d + 28, 6)
        b[d + 236] = 0x63; b[d + 237] = 0x82.toByte(); b[d + 238] = 0x53; b[d + 239] = 0x63
        var p = d + 240
        b[p++] = 53; b[p++] = 1; b[p++] = type.toByte()
        b[p++] = 61; b[p++] = 7; b[p++] = 1; System.arraycopy(c.mac, 0, b, p, 6); p += 6
        if (reqIp != null) { b[p++] = 50; b[p++] = 4; System.arraycopy(reqIp, 0, b, p, 4); p += 4 }
        if (serverId != null) { b[p++] = 54; b[p++] = 4; System.arraycopy(serverId, 0, b, p, 4); p += 4 }
        if (full) {
            if (host.isNotEmpty()) { b[p++] = 12; b[p++] = host.size.toByte(); System.arraycopy(host, 0, b, p, host.size); p += host.size }
            b[p++] = 60; b[p++] = VENDOR.size.toByte(); System.arraycopy(VENDOR, 0, b, p, VENDOR.size); p += VENDOR.size
            b[p++] = 55; b[p++] = PRL.size.toByte(); System.arraycopy(PRL, 0, b, p, PRL.size); p += PRL.size
            b[p++] = 57; b[p++] = 2; Pk.p16(b, p, 1500); p += 2
        }
        b[p++] = 255.toByte()
        val payload = maxOf(p - d, BOOTP_MIN)
        val udpLen = 8 + payload
        Pk.p16(b, udp, 68); Pk.p16(b, udp + 2, 67); Pk.p16(b, udp + 4, udpLen); Pk.p16(b, udp + 6, 0)
        Pk.ip4Header(b, ip, 20 + udpLen, ipId++ and 0xffff, 17, src, dst)
        Pk.p16(b, udp + 6, Pk.udp4Compute(b, ip, udp, udpLen))
        return 20 + udpLen
    }

    // ---------- recepção ----------

    fun onPacket(b: ByteArray, ip: Int, tl: Int, now: Long) {
        when (state) {
            State.SELECTING, State.REQUESTING, State.REBOOTING, State.RENEWING, State.REBINDING -> {}
            else -> return
        }
        val ihl = (b[ip].toInt() and 0xf) shl 2
        if (ihl < 20 || ihl + 8 + 240 > tl) { c.drop(); return }
        if (Pk.checksum(b, ip, ihl) != 0) { c.drop(); return }
        val udp = ip + ihl
        val udpLen = Pk.u16(b, udp + 4)
        if (Pk.u16(b, udp) != 67 || Pk.u16(b, udp + 2) != 68 || udpLen < 8 + 240 || ihl + udpLen > tl) { c.drop(); return }
        if (Pk.u16(b, udp + 6) != 0 && Pk.udp4Sum(b, ip, udp, udpLen) != 0) { c.drop(); return }
        val d = udp + 8
        if (b[d].toInt() != 2 || b[d + 1].toInt() != 1 || b[d + 2].toInt() != 6) { c.drop(); return }
        if (Pk.i32(b, d + 4) != xid) return
        if (!Pk.eq(b, d + 28, c.mac, 0, 6)) { c.drop(); return }
        if (Pk.i32(b, d + 236) != 0x63825363) { c.drop(); return }
        // destino: broadcast, ou unicast para o IP oferecido/atual
        val dst = Pk.i32(b, ip + 16)
        val yi = Pk.i32(b, d + 16)
        val cur = c.v4?.addrI
        if (dst != -1 && dst != yi && (cur == null || dst != cur)) { c.drop(); return }

        val m = DhcpMsg()
        DhcpCodec.parseOptions(b, d + 240, udp + udpLen, m)
        when (m.type) {
            OFFER -> if (state == State.SELECTING) onOffer(b, ip, d, m, now)
            ACK -> if (state != State.SELECTING) onAck(b, ip, d, m, now)
            NAK -> if (state != State.SELECTING) onNak(now)
            else -> c.drop()
        }
    }

    private fun onOffer(b: ByteArray, ip: Int, d: Int, m: DhcpMsg, now: Long) {
        if (Pk.isZero(b, d + 16, 4)) { c.drop(); return }
        offerIp = Pk.copy(b, d + 16, 4)
        offerServer = m.serverId ?: Pk.copy(b, ip + 12, 4)
        attempt = 0
        reqStart = now
        sendRequesting(now)
    }

    private fun classful(addr: Int): Int = when {
        addr >= 0 && (addr ushr 24) < 128 -> 0xff000000.toInt()
        (addr ushr 30) == 2 -> 0xffff0000.toInt()
        else -> 0xffffff00.toInt()
    }

    private fun makeLease(b: ByteArray, ip: Int, d: Int, m: DhcpMsg, now: Long): Ipv4Lease? {
        val yi = Pk.copy(b, d + 16, 4)
        if (Pk.isZero(yi, 0, 4)) return null
        val mask = if (m.mask != null) Pk.i32(m.mask!!, 0) else classful(Pk.i32(yi, 0))
        val inv = mask.inv()
        if ((inv and (inv + 1)) != 0) return null            // máscara não contígua
        val prefix = Integer.bitCount(mask)
        if (prefix !in 1..30) return null
        var ls = if (m.lease > 0) m.lease else 3600L
        ls = ls.coerceIn(30L, MAX_LEASE_S)
        var t1 = if (m.t1 > 0) m.t1 else ls / 2
        var t2 = if (m.t2 > 0) m.t2 else ls * 7 / 8
        if (t1 >= t2 || t2 >= ls) { t1 = ls / 2; t2 = ls * 7 / 8 }
        val gw = m.routers.firstOrNull { !Pk.isZero(it, 0, 4) }
        return Ipv4Lease(
            address = yi, prefixLength = prefix, gateway = gw, dns = m.dns.toList(),
            serverId = m.serverId ?: Pk.copy(b, ip + 12, 4),
            leaseSeconds = ls, renewSeconds = t1, rebindSeconds = t2,
            mtu = if (m.mtu >= 576) m.mtu else null, domain = m.domain, obtainedAtMs = now,
        )
    }

    private fun setTimers(l: Ipv4Lease, t0: Long) {
        t1At = t0 + l.renewSeconds * 1000L
        t2At = t0 + l.rebindSeconds * 1000L
        expAt = t0 + l.leaseSeconds * 1000L
    }

    private fun onAck(b: ByteArray, ip: Int, d: Int, m: DhcpMsg, now: Long) {
        val nl = makeLease(b, ip, d, m, now)
        if (nl == null) { c.drop(); return }
        nakStreak = 0
        val old = lease
        if ((state == State.RENEWING || state == State.REBINDING) && old != null && announced) {
            if (nl.sameAddressing(old)) {
                lease = nl; setTimers(nl, reqStart); state = State.BOUND; nextAt = t1At
                c.fire { it.onIpv4Updated(nl) }
                return
            }
            lose("address changed")
        }
        // ACK em REQUESTING/REBOOTING (ou endereço novo): sonda ARP antes de usar
        probing = nl
        setTimers(nl, reqStart)
        state = State.PROBING
        nextAt = Long.MAX_VALUE
        c.arp.startProbe(nl.address, now)
    }

    private fun onNak(now: Long) {
        c.log("DHCPNAK em $state")
        lose("DHCPNAK")
        nakStreak++
        if (nakStreak >= 3) { state = State.INIT; nextAt = now + 5000L } else beginInit(now)
    }

    /** Remove a configuração IPv4 ativa e avisa o serviço (se já tinha sido anunciada). */
    private fun lose(reason: String) {
        val was = announced
        announced = false; lease = null; probing = null
        c.unbindV4()
        if (was) c.fire { it.onIpv4Lost(reason) }
    }

    // ---------- resultado da sondagem ARP / conflito ----------

    fun onProbeOk(now: Long) {
        val l = probing ?: return
        probing = null
        lease = l; announced = true; state = State.BOUND; nextAt = t1At
        c.bindV4(V4Cfg(l.address, l.prefixLength, l.gateway))
        c.fire { it.onIpv4Ready(l) }
        c.arp.startAnnounce(now)
    }

    fun onProbeConflict(now: Long) {
        val l = probing ?: return
        c.log("conflito de endereço na sondagem")
        sendDecline(l, now)
        probing = null; lease = null
        state = State.INIT; nextAt = now + DECLINE_WAIT_MS
    }

    /** Conflito repetido com o endereço já em uso. */
    fun onConflictBound(now: Long) {
        val l = lease ?: return
        c.log("conflito de endereço em uso: DECLINE")
        sendDecline(l, now)
        lose("address conflict")
        state = State.INIT; nextAt = now + DECLINE_WAIT_MS
    }

    // ---------- tempo ----------

    fun tick(now: Long) {
        when (state) {
            State.INIT -> if (now >= nextAt) beginInit(now)
            State.SELECTING -> if (now >= nextAt) sendDiscover(now)
            State.REQUESTING -> if (now >= nextAt) { if (attempt >= 4) beginInit(now) else sendRequesting(now) }
            State.REBOOTING -> if (now >= nextAt) { if (attempt >= 2) beginInit(now) else sendReboot(now) }
            State.BOUND -> when {
                now >= expAt -> expire(now)
                now >= t2At -> startRebind(now)
                now >= t1At -> startRenew(now)
            }
            State.RENEWING -> when {
                now >= expAt -> expire(now)
                now >= t2At -> startRebind(now)
                now >= nextAt -> sendRenew(now)
            }
            State.REBINDING -> when {
                now >= expAt -> expire(now)
                now >= nextAt -> sendRebind(now)
            }
            else -> {}
        }
    }

    private fun expire(now: Long) {
        c.log("lease expirou")
        lose("lease expired")
        beginInit(now)
    }
}
