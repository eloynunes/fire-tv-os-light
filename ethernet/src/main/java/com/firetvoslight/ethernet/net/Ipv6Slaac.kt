package com.firetvoslight.ethernet.net

import java.util.Arrays

/**
 * IPv6: link-local EUI-64, DAD, Router Solicitation/Advertisement (SLAAC + RDNSS + MTU) e
 * Neighbor Discovery. Todos os métodos exigem o lock da pilha.
 */
internal class Ndp6(private val c: NetStack) {
    private enum class L { NONE, TENT, PREF, FAILED }
    private enum class G { NONE, WAIT_LL, TENT, PREF }

    private companion object {
        const val DAD_WAIT_MS = 500L
        const val RS_SLOW_MS = 30_000L
        val UNSPEC = ByteArray(16)
        val ALL_NODES = byteArrayOf(0xff.toByte(), 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        val ALL_ROUTERS = byteArrayOf(0xff.toByte(), 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2)
        val ALL_NODES_MAC = byteArrayOf(0x33, 0x33, 0, 0, 0, 1)
        val ALL_ROUTERS_MAC = byteArrayOf(0x33, 0x33, 0, 0, 0, 2)
    }

    /** Endereço link-local derivado do MAC (EUI-64). */
    val ll = ByteArray(16)
    private val iid = ByteArray(8)

    private var llState = L.NONE
    private var llDoneAt = Long.MAX_VALUE
    private var rsCount = 0
    private var rsNextAt = Long.MAX_VALUE
    private var routerLl: ByteArray? = null
    private var routerExpiry = 0L
    private var global: ByteArray? = null
    private var gState = G.NONE
    private var gDoneAt = Long.MAX_VALUE
    private var validUntil = 0L
    private var dns: List<ByteArray> = emptyList()
    private var mtu: Int? = null
    private var announced = false
    private var lastCfg: Ipv6Config? = null
    var managed = false; private set
    var otherCfg = false; private set

    init {
        val m = c.mac
        iid[0] = (m[0].toInt() xor 0x02).toByte(); iid[1] = m[1]; iid[2] = m[2]
        iid[3] = 0xff.toByte(); iid[4] = 0xfe.toByte()
        iid[5] = m[3]; iid[6] = m[4]; iid[7] = m[5]
        ll[0] = 0xfe.toByte(); ll[1] = 0x80.toByte()
        System.arraycopy(iid, 0, ll, 8, 8)
    }

    fun reset() {
        llState = L.NONE; llDoneAt = Long.MAX_VALUE; rsCount = 0; rsNextAt = Long.MAX_VALUE
        routerLl = null; routerExpiry = 0; global = null; gState = G.NONE; gDoneAt = Long.MAX_VALUE
        validUntil = 0; dns = emptyList(); mtu = null; announced = false; lastCfg = null
        managed = false; otherCfg = false
    }

    fun start(now: Long) {
        reset()
        llState = L.TENT
        llDoneAt = now + DAD_WAIT_MS
        sendNs(ll, UNSPEC, false, null)          // DAD do link-local
        sendRs(now)
    }

    fun deadline(): Long {
        var d = minOf(rsNextAt, if (llState == L.TENT) llDoneAt else Long.MAX_VALUE)
        if (gState == G.TENT) d = minOf(d, gDoneAt)
        if (routerLl != null) d = minOf(d, routerExpiry)
        if (global != null) d = minOf(d, validUntil)
        return d
    }

    // ---------- montagem de mensagens ----------

    private fun solicited(t: ByteArray): ByteArray {
        val r = ByteArray(16)
        r[0] = 0xff.toByte(); r[1] = 2; r[11] = 1; r[12] = 0xff.toByte()
        r[13] = t[13]; r[14] = t[14]; r[15] = t[15]
        return r
    }

    private fun mcastMac(ip: ByteArray): ByteArray {
        val m = ByteArray(6)
        m[0] = 0x33; m[1] = 0x33
        System.arraycopy(ip, 12, m, 2, 4)
        return m
    }

    /** Escreve Ethernet+IPv6 em ctl e devolve o offset do ICMPv6 (corpo zerado). */
    private fun begin6(dstMac: ByteArray, src: ByteArray, dst: ByteArray, icmpLen: Int): Int {
        val b = c.ctl
        System.arraycopy(dstMac, 0, b, 0, 6)
        System.arraycopy(c.mac, 0, b, 6, 6)
        Pk.p16(b, 12, ET_IP6)
        val ip = ETH_HDR
        b[ip] = 0x60; b[ip + 1] = 0; b[ip + 2] = 0; b[ip + 3] = 0
        Pk.p16(b, ip + 4, icmpLen); b[ip + 6] = 58; b[ip + 7] = 255.toByte()
        System.arraycopy(src, 0, b, ip + 8, 16)
        System.arraycopy(dst, 0, b, ip + 24, 16)
        Arrays.fill(b, ip + 40, ip + 40 + icmpLen, 0)
        return ip + 40
    }

    private fun end6(icmp: Int, len: Int) {
        val b = c.ctl
        Pk.p16(b, icmp + 2, 0)
        Pk.p16(b, icmp + 2, Pk.icmp6Sum(b, ETH_HDR, icmp, len))
        c.emit(b, icmp + len)
    }

    private fun slla(icmp: Int, off: Int) {
        val b = c.ctl
        b[icmp + off] = 1; b[icmp + off + 1] = 1
        System.arraycopy(c.mac, 0, b, icmp + off + 2, 6)
    }

    /** NS para [target]. [unicastMac] != null = verificação unicast (NUD); senão vai ao solicited-node. */
    fun sendNs(target: ByteArray, src: ByteArray, withSlla: Boolean, unicastMac: ByteArray?) {
        val dst = if (unicastMac != null) target else solicited(target)
        val dmac = unicastMac ?: mcastMac(dst)
        val len = 24 + if (withSlla) 8 else 0
        val icmp = begin6(dmac, src, dst, len)
        c.ctl[icmp] = 135.toByte()
        System.arraycopy(target, 0, c.ctl, icmp + 8, 16)
        if (withSlla) slla(icmp, 24)
        end6(icmp, len)
    }

    /** Callback de [Neighbors]: resolve/verifica um vizinho. */
    fun requestNs(ip: ByteArray, mac: ByteArray?) {
        if (llState != L.PREF) return
        sendNs(ip, ll, true, mac)
    }

    private fun sendNa(dstMac: ByteArray, dstIp: ByteArray, target: ByteArray, flags: Int) {
        val icmp = begin6(dstMac, target, dstIp, 32)
        val b = c.ctl
        b[icmp] = 136.toByte(); b[icmp + 4] = flags.toByte()
        System.arraycopy(target, 0, b, icmp + 8, 16)
        b[icmp + 24] = 2; b[icmp + 25] = 1
        System.arraycopy(c.mac, 0, b, icmp + 26, 6)
        end6(icmp, 32)
    }

    private fun sendRs(now: Long) {
        val usell = llState == L.PREF
        val len = 8 + if (usell) 8 else 0
        val icmp = begin6(ALL_ROUTERS_MAC, if (usell) ll else UNSPEC, ALL_ROUTERS, len)
        c.ctl[icmp] = 133.toByte()
        if (usell) slla(icmp, 8)
        end6(icmp, len)
        rsCount++
        rsNextAt = when (rsCount) {
            1 -> now + 1000L       // retransmissões em 1 s e 4 s
            2 -> now + 3000L
            else -> now + RS_SLOW_MS
        }
    }

    // ---------- DAD / endereços ----------

    private fun startGlobalDad(now: Long) {
        val g = global ?: return
        gState = G.TENT
        gDoneAt = now + DAD_WAIT_MS
        sendNs(g, UNSPEC, false, null)
    }

    private fun isOurs(b: ByteArray, o: Int, tentativeToo: Boolean): Int {
        // 1 = link-local, 2 = global, 0 = nenhum
        if ((llState == L.PREF || (tentativeToo && llState == L.TENT)) && Pk.eq(b, o, ll, 0, 16)) return 1
        val g = global
        if (g != null && (gState == G.PREF || (tentativeToo && gState == G.TENT)) && Pk.eq(b, o, g, 0, 16)) return 2
        return 0
    }

    private fun dadFailed(which: Int, now: Long) {
        if (which == 1) {
            c.log("DAD falhou no link-local: IPv6 desativado")
            llState = L.FAILED
        } else {
            c.log("DAD falhou no endereço global")
            global = null; gState = G.NONE; gDoneAt = Long.MAX_VALUE
        }
        evaluate(now, "DAD failed")
    }

    // ---------- avaliação (eventos) ----------

    private fun evaluate(now: Long, reason: String) {
        val g = global
        val r = routerLl
        val usable = llState == L.PREF && gState == G.PREF && g != null && r != null && now < routerExpiry && now < validUntil
        if (usable) {
            val cfg = Ipv6Config(g!!.copyOf(), 64, r!!.copyOf(), dns, mtu, validUntil)
            if (!announced || cfg != lastCfg) {
                announced = true; lastCfg = cfg
                c.v6 = V6Snap(ll, cfg.address, cfg.routerLinkLocal)
                c.fire { it.onIpv6Ready(cfg) }
            }
        } else if (announced) {
            announced = false; lastCfg = null; c.v6 = null
            c.fire { it.onIpv6Lost(reason) }
        }
    }

    // ---------- tempo ----------

    fun tick(now: Long) {
        if (llState == L.TENT && now >= llDoneAt) {
            llState = L.PREF; llDoneAt = Long.MAX_VALUE
            if (gState == G.WAIT_LL) startGlobalDad(now)
        }
        if (gState == G.TENT && now >= gDoneAt) { gState = G.PREF; gDoneAt = Long.MAX_VALUE }
        if (llState != L.FAILED && llState != L.NONE && now >= rsNextAt) sendRs(now)

        var reason = ""
        if (routerLl != null && now >= routerExpiry) {
            routerLl = null; reason = "router lifetime expired"
            rsCount = 0; rsNextAt = now
        }
        if (global != null && now >= validUntil) {
            global = null; gState = G.NONE; gDoneAt = Long.MAX_VALUE; reason = "prefix expired"
        }
        evaluate(now, reason.ifEmpty { "ipv6 lost" })
    }

    // ---------- recepção ----------

    fun onIcmp(b: ByteArray, ip: Int, plen: Int, ethSrc: Int, now: Long) {
        if (llState == L.NONE || llState == L.FAILED) return
        val icmp = ip + 40
        if (plen < 8 || (b[ip + 7].toInt() and 0xff) != 255 || b[icmp + 1].toInt() != 0) { c.drop(); return }
        if (Pk.icmp6Sum(b, ip, icmp, plen) != 0) { c.drop(); return }
        when (Pk.u8(b, icmp)) {
            134 -> onRa(b, ip, icmp, plen, ethSrc, now)
            135 -> onNs(b, ip, icmp, plen, ethSrc, now)
            136 -> onNa(b, ip, icmp, plen, ethSrc, now)
            else -> {}   // RS e Redirect: ignorados
        }
    }

    private fun linkLocal(b: ByteArray, o: Int) = Pk.u8(b, o) == 0xfe && (Pk.u8(b, o + 1) and 0xc0) == 0x80

    private fun onLink(b: ByteArray, o: Int): Boolean {
        if (linkLocal(b, o)) return true
        val g = global
        return g != null && Pk.eq(b, o, g, 0, 8)
    }

    /** Procura uma opção ND do tipo [want] (len em unidades de 8). Devolve o offset ou -1; -2 = malformado. */
    private fun findOpt(b: ByteArray, from: Int, end: Int, want: Int): Int {
        var p = from
        var found = -1
        while (p < end) {
            if (p + 2 > end) return -2
            val l = Pk.u8(b, p + 1) shl 3
            if (l == 0 || p + l > end) return -2
            if (Pk.u8(b, p) == want && found < 0 && l >= 8) found = p
            p += l
        }
        return found
    }

    private fun onNs(b: ByteArray, ip: Int, icmp: Int, plen: Int, ethSrc: Int, now: Long) {
        if (plen < 24) { c.drop(); return }
        val target = icmp + 8
        if (Pk.u8(b, target) == 0xff) { c.drop(); return }
        val so = findOpt(b, icmp + 24, icmp + plen, 1)
        if (so == -2) { c.drop(); return }
        val which = isOurs(b, target, true)
        if (which == 0) return
        val src = ip + 8
        if (Pk.isZero(b, src, 16)) {
            // DAD de outro host para um endereço nosso
            val tentative = if (which == 1) llState == L.TENT else gState == G.TENT
            if (tentative) dadFailed(which, now)
            else sendNa(ALL_NODES_MAC, ALL_NODES, Pk.copy(b, target, 16), 0x20)   // defende
            return
        }
        // tentativo: não responde
        if (if (which == 1) llState != L.PREF else gState != G.PREF) return
        val srcIp = Pk.copy(b, src, 16)
        val mac = Pk.copy(b, ethSrc, 6)
        if (so >= 0 && Pk.eq(b, so + 2, b, ethSrc, 6)) {
            if (onLink(b, src)) c.learnNd(srcIp, mac, now)
        }
        sendNa(mac, srcIp, Pk.copy(b, target, 16), 0x60)   // solicited + override
    }

    private fun onNa(b: ByteArray, ip: Int, icmp: Int, plen: Int, ethSrc: Int, now: Long) {
        if (plen < 24) { c.drop(); return }
        val target = icmp + 8
        val to = findOpt(b, icmp + 24, icmp + plen, 2)
        if (to == -2) { c.drop(); return }
        val which = isOurs(b, target, true)
        if (which != 0) {
            val tentative = if (which == 1) llState == L.TENT else gState == G.TENT
            if (tentative) dadFailed(which, now)
            return
        }
        if (Pk.u8(b, target) == 0xff) return
        // anti-spoof: opção de endereço, se vier, deve bater com o MAC de origem
        if (to >= 0 && !Pk.eq(b, to + 2, b, ethSrc, 6)) return
        val t = Pk.copy(b, target, 16)
        if (c.ndN.find(t, 0) != null || c.ndN.isPending(t)) c.learnNd(t, Pk.copy(b, ethSrc, 6), now)
    }

    private fun u32l(b: ByteArray, o: Int): Long = Pk.u32(b, o)

    private fun onRa(b: ByteArray, ip: Int, icmp: Int, plen: Int, ethSrc: Int, now: Long) {
        if (plen < 16 || llState != L.PREF && llState != L.TENT) return
        if (!linkLocal(b, ip + 8)) return
        val flags = Pk.u8(b, icmp + 5)
        val rlife = Pk.u16(b, icmp + 6)
        var slla: ByteArray? = null
        var mtuV = -1L
        var rdnssSeen = false
        var rdnssLife = 0L
        val servers = ArrayList<ByteArray>(3)
        val pios = ArrayList<Int>(2)
        var p = icmp + 16
        val end = icmp + plen
        while (p < end) {
            if (p + 2 > end) return
            val t = Pk.u8(b, p)
            val l = Pk.u8(b, p + 1) shl 3
            if (l == 0 || p + l > end) return            // malformado: descarta o RA inteiro
            when (t) {
                1 -> if (l >= 8 && slla == null) slla = Pk.copy(b, p + 2, 6)
                3 -> if (l == 32) pios.add(p)
                5 -> if (l >= 8) mtuV = u32l(b, p + 4)
                25 -> if (l >= 24 && (l - 8) % 16 == 0) {
                    rdnssSeen = true; rdnssLife = u32l(b, p + 4)
                    var q = p + 8
                    while (q + 16 <= p + l && servers.size < 3) { servers.add(Pk.copy(b, q, 16)); q += 16 }
                }
            }
            p += l
        }
        val srcLl = Pk.copy(b, ip + 8, 16)
        val cur = routerLl
        if (rlife == 0) {
            if (cur != null && Arrays.equals(cur, srcLl)) {
                routerLl = null; routerExpiry = 0
                rsCount = 0; rsNextAt = now
                evaluate(now, "router lifetime 0")
            }
            return
        }
        if (cur != null && now < routerExpiry && !Arrays.equals(cur, srcLl)) return   // outro roteador: ignora
        routerLl = srcLl
        routerExpiry = now + rlife * 1000L
        val rmac = slla ?: Pk.copy(b, ethSrc, 6)
        if (!Pk.isMulticastMac(rmac, 0)) c.learnNd(srcLl, rmac, now)
        rsNextAt = Long.MAX_VALUE
        managed = (flags and 0x80) != 0; otherCfg = (flags and 0x40) != 0
        if (mtuV in 1280..65535) mtu = mtuV.toInt()
        if (rdnssSeen) dns = if (rdnssLife == 0L) emptyList() else servers.toList()
        for (po in pios) onPio(b, po, now)
        evaluate(now, "ra")
    }

    private fun onPio(b: ByteArray, p: Int, now: Long) {
        if (Pk.u8(b, p + 2) != 64 || (Pk.u8(b, p + 3) and 0x40) == 0) return     // só /64 com flag A
        val valid = u32l(b, p + 4)
        val pref = u32l(b, p + 8)
        val pfx = p + 16
        if (linkLocal(b, pfx) || Pk.u8(b, pfx) == 0xff || pref > valid) return
        val g = global
        if (g == null) {
            if (valid == 0L) return
            val ng = ByteArray(16)
            System.arraycopy(b, pfx, ng, 0, 8)
            System.arraycopy(iid, 0, ng, 8, 8)
            global = ng
            validUntil = now + valid * 1000L
            if (llState == L.PREF) startGlobalDad(now) else gState = G.WAIT_LL
        } else if (Pk.eq(b, pfx, g, 0, 8)) {
            if (valid == 0L) { validUntil = now; return }
            // RFC 4862 5.5.3(e): não encurtar o prazo por um RA possivelmente forjado
            val remaining = maxOf(0L, (validUntil - now) / 1000L)
            if (valid > 7200L || valid > remaining) validUntil = now + valid * 1000L
            else if (remaining > 7200L) validUntil = now + 7200L * 1000L
        }
    }
}
