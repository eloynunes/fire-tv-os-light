package com.firetvoslight.ethernet.net

import java.util.ArrayDeque
import java.util.Arrays
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

/** Configuração IPv4 ativa (imutável; trocada por referência volátil). */
internal class V4Cfg(val addr: ByteArray, val prefix: Int, val gw: ByteArray?) {
    val addrI = Pk.i32(addr, 0)
    val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
    val net = addrI and mask
    val bcast = net or mask.inv()
}

/** Instantâneo IPv6 usável (global pronto + roteador). */
internal class V6Snap(val ll: ByteArray, val global: ByteArray, val router: ByteArray)

/**
 * Pilha de rede em espaço de usuário: Ethernet <-> pacotes IP, com ARP, DHCPv4 e SLAAC/NDP.
 *
 * Threads: onFrame/tick/start/stop mexem em estado de controle sob [lock]; os caminhos quentes
 * (sendIp com próximo salto resolvido e onFrame de dados) só leem instantâneos voláteis e não
 * alocam. Eventos do [NetListener] são disparados fora do lock.
 */
class NetStack(
    mac: ByteArray,
    private val frameOut: FrameSink,
    private val packetOut: PacketSink,
    private val clock: Clock,
    random: Random = java.security.SecureRandom(),
    hostname: String = "FireTV-Cabo",
    internal val log: (String) -> Unit = {},
) : NetStackApi {

    init { require(mac.size == 6) { "MAC deve ter 6 bytes" } }

    @Volatile override var listener: NetListener? = null

    internal val mac: ByteArray = mac.copyOf()
    internal val rnd: Random = random
    internal val lock = Any()

    // ----- estado compartilhado (instantâneos voláteis) -----
    @Volatile internal var v4: V4Cfg? = null
    @Volatile internal var v6: V6Snap? = null
    @Volatile internal var gwMac: ByteArray? = null
    @Volatile internal var gwHeard: Long = NEVER
    @Volatile internal var gwHealthy: Boolean = true
    @Volatile internal var lastOutbound: Long = NEVER
    @Volatile private var running = false

    // ----- contadores -----
    private val rxFrames = AtomicLong()
    private val txFrames = AtomicLong()
    private val rxBytes = AtomicLong()
    private val txBytes = AtomicLong()
    private val dropped = AtomicLong()

    /** Buffer de montagem de quadros de controle; só usar com [lock]. */
    internal val ctl = ByteArray(TX_MAX)
    private val txTl: ThreadLocal<ByteArray> = ThreadLocal.withInitial { ByteArray(TX_MAX) }

    private val events = ArrayDeque<(NetListener) -> Unit>()
    private val evLock = Any()
    @Volatile private var evPending = false

    internal val arpN = Neighbors(4, { ip, m -> arp.request(ip, m) }, { n -> dropped.addAndGet(n.toLong()) })
    internal val ndN = Neighbors(16, { ip, m -> ndp.requestNs(ip, m) }, { n -> dropped.addAndGet(n.toLong()) })
    internal val arp = ArpModule(this)
    internal val dhcp = Dhcp4(this, hostname)
    internal val ndp = Ndp6(this)

    internal fun now(): Long = clock.nowMs()
    internal fun drop(): Boolean { dropped.incrementAndGet(); return false }

    // =====================================================================
    // API
    // =====================================================================

    override fun start(previous: Ipv4Lease?) {
        synchronized(lock) {
            val now = clock.nowMs()
            resetLocked()
            running = true
            gwHeard = now
            dhcp.start(previous, now)
            ndp.start(now)
        }
        drain()
    }

    override fun stop(release: Boolean) {
        synchronized(lock) {
            if (!running) return
            dhcp.stop(release, clock.nowMs())
            running = false
            resetLocked()
            events.clear()
        }
    }

    private fun resetLocked() {
        v4 = null; v6 = null; gwMac = null; gwHealthy = true; lastOutbound = NEVER
        arpN.dropPending(); arpN.clear(); ndN.dropPending(); ndN.clear()
        arp.reset(); dhcp.reset(); ndp.reset()
    }

    override fun tick() {
        try {
            synchronized(lock) {
                if (running) {
                    val now = clock.nowMs()
                    dhcp.tick(now)
                    arp.tick(now)
                    ndp.tick(now)
                    arpN.tick(now)
                    ndN.tick(now)
                }
            }
        } catch (e: Exception) {
            dropped.incrementAndGet()
            log("tick: $e")
        }
        drain()
    }

    override fun nextDeadlineMs(): Long {
        val now = clock.nowMs()
        var d = now + IDLE_MS
        synchronized(lock) {
            if (!running) return d
            d = minOf(d, dhcp.deadline(), arp.deadline(now), ndp.deadline(), arpN.nextDeadline(now), ndN.nextDeadline(now))
        }
        return maxOf(d, now)
    }

    override fun stats(): NetStats = NetStats(
        rxFrames.get(), txFrames.get(), rxBytes.get(), txBytes.get(), dropped.get(),
        arpN.parkedTotal + ndN.parkedTotal,
    )

    // =====================================================================
    // Recepção
    // =====================================================================

    override fun onFrame(buf: ByteArray, off: Int, len: Int) {
        try {
            if (!running) return
            if (off < 0 || len < ETH_HDR || off + len > buf.size) { dropped.incrementAndGet(); return }
            rxFrames.incrementAndGet(); rxBytes.addAndGet(len.toLong())

            // filtro de MAC de destino
            if (!Pk.eq(buf, off, mac, 0, 6)) {
                val b0 = buf[off].toInt() and 0xff
                if ((b0 and 1) == 0) { dropped.incrementAndGet(); return }       // unicast de outro
                val ok = isBroadcast(buf, off) ||
                    (b0 == 0x33 && buf[off + 1].toInt() == 0x33) ||                 // IPv6 multicast
                    (b0 == 0x01 && buf[off + 1].toInt() == 0 && buf[off + 2].toInt() == 0x5e) // IPv4 multicast
                if (!ok) { dropped.incrementAndGet(); return }
            }
            // origem inválida (multicast) ou eco do nosso próprio quadro
            if (Pk.isMulticastMac(buf, off + 6) || Pk.eq(buf, off + 6, mac, 0, 6)) { dropped.incrementAndGet(); return }

            val gm = gwMac
            if (gm != null && Pk.eq(buf, off + 6, gm, 0, 6)) {
                gwHeard = clock.nowMs()
                if (!gwHealthy) synchronized(lock) { arp.gatewayBack(clock.nowMs()) }
            }

            when (Pk.u16(buf, off + 12)) {
                ET_IP4 -> rxIp4(buf, off, len)
                ET_IP6 -> rxIp6(buf, off, len)
                ET_ARP -> synchronized(lock) { arp.onArp(buf, off, len, clock.nowMs()) }
                else -> dropped.incrementAndGet()
            }
        } catch (e: Exception) {
            dropped.incrementAndGet()
            log("onFrame: $e")
        }
        if (evPending) drain()
    }

    private fun isBroadcast(b: ByteArray, o: Int): Boolean {
        for (i in 0 until 6) if (b[o + i].toInt() != -1) return false
        return true
    }

    private fun rxIp4(buf: ByteArray, off: Int, len: Int) {
        val ip = off + ETH_HDR
        val avail = len - ETH_HDR
        if (avail < 20 || ((buf[ip].toInt() ushr 4) and 0xf) != 4) { dropped.incrementAndGet(); return }
        val ihl = (buf[ip].toInt() and 0xf) shl 2
        val tl = Pk.u16(buf, ip + 2)
        if (ihl < 20 || tl < ihl || tl > avail) { dropped.incrementAndGet(); return }
        // resposta DHCP (UDP 67 -> 68): consumida pela pilha
        if (buf[ip + 9].toInt() == 17 && tl >= ihl + 8 && (Pk.u16(buf, ip + 6) and 0x1fff) == 0 &&
            Pk.u16(buf, ip + ihl) == 67 && Pk.u16(buf, ip + ihl + 2) == 68
        ) {
            synchronized(lock) { dhcp.onPacket(buf, ip, tl, clock.nowMs()) }
            return
        }
        val cfg = v4
        if (cfg == null) { dropped.incrementAndGet(); return }
        val dst = Pk.i32(buf, ip + 16)
        if (dst == cfg.addrI || dst == -1 || dst == cfg.bcast || (dst ushr 28) == 0xE) {
            packetOut.deliver(buf, ip, tl)
        } else dropped.incrementAndGet()
    }

    private fun rxIp6(buf: ByteArray, off: Int, len: Int) {
        val ip = off + ETH_HDR
        val avail = len - ETH_HDR
        if (avail < 40 || ((buf[ip].toInt() ushr 4) and 0xf) != 6) { dropped.incrementAndGet(); return }
        val pl = Pk.u16(buf, ip + 4)
        if (40 + pl > avail) { dropped.incrementAndGet(); return }
        if (buf[ip + 6].toInt() == 58 && pl >= 4) {
            val t = buf[ip + 40].toInt() and 0xff
            if (t in 133..137) {   // NDP: consumido, nunca vai ao TUN
                synchronized(lock) { ndp.onIcmp(buf, ip, pl, off + 6, clock.nowMs()) }
                return
            }
        }
        val s = v6
        if (s == null) { dropped.incrementAndGet(); return }
        val d = ip + 24
        if ((buf[d].toInt() and 0xff) == 0xff || Pk.eq(buf, d, s.global, 0, 16) || Pk.eq(buf, d, s.ll, 0, 16)) {
            packetOut.deliver(buf, ip, 40 + pl)
        } else dropped.incrementAndGet()
    }

    // =====================================================================
    // Envio (TUN -> rede)
    // =====================================================================

    override fun sendIp(buf: ByteArray, off: Int, len: Int): Boolean {
        try {
            if (!running || off < 0 || len < 20 || off + len > buf.size) return drop()
            return when ((buf[off].toInt() ushr 4) and 0xf) {
                4 -> sendV4(buf, off, len)
                6 -> sendV6(buf, off, len)
                else -> drop()
            }
        } catch (e: Exception) {
            log("sendIp: $e")
            return drop()
        }
    }

    private fun sendV4(buf: ByteArray, off: Int, len: Int): Boolean {
        val cfg = v4 ?: return drop()
        val ihl = (buf[off].toInt() and 0xf) shl 2
        val tl = Pk.u16(buf, off + 2)
        if (ihl < 20 || tl < ihl || tl > len || tl + ETH_HDR > TX_MAX) return drop()
        if (Pk.i32(buf, off + 12) != cfg.addrI) return drop()
        val dst = Pk.i32(buf, off + 16)
        val now = clock.nowMs()
        lastOutbound = now
        if (dst == -1 || dst == cfg.bcast) return txRaw(KIND_BCAST, null, ET_IP4, buf, off, tl, 0)
        if ((dst ushr 28) == 0xE) return txRaw(KIND_MC4, null, ET_IP4, buf, off, tl, off + 16)
        val key: ByteArray
        val ko: Int
        if ((dst and cfg.mask) == cfg.net) { key = buf; ko = off + 16 } else { key = cfg.gw ?: return drop(); ko = 0 }
        val n = arpN.lookup(key, ko, now)
        if (n != null) return txRaw(KIND_UNI, n.mac, ET_IP4, buf, off, tl, 0)
        return parkSend(arpN, ET_IP4, key, ko, buf, off, tl, now)
    }

    private fun sendV6(buf: ByteArray, off: Int, len: Int): Boolean {
        val s = v6 ?: return drop()
        if (len < 40) return drop()
        val tl = 40 + Pk.u16(buf, off + 4)
        if (tl > len || tl + ETH_HDR > TX_MAX) return drop()
        val so = off + 8
        val linkLocalSrc = (buf[so].toInt() and 0xff) == 0xfe && (buf[so + 1].toInt() and 0xc0) == 0x80
        if (!linkLocalSrc && !Pk.eq(buf, so, s.global, 0, 16)) return drop()
        val now = clock.nowMs()
        lastOutbound = now
        val d = off + 24
        val b0 = buf[d].toInt() and 0xff
        if (b0 == 0xff) return txRaw(KIND_MC6, null, ET_IP6, buf, off, tl, d)
        val onLink = (b0 == 0xfe && (buf[d + 1].toInt() and 0xc0) == 0x80) || Pk.eq(buf, d, s.global, 0, 8)
        val key: ByteArray
        val ko: Int
        if (onLink) { key = buf; ko = d } else { key = s.router; ko = 0 }
        val n = ndN.lookup(key, ko, now)
        if (n != null) return txRaw(KIND_UNI, n.mac, ET_IP6, buf, off, tl, 0)
        return parkSend(ndN, ET_IP6, key, ko, buf, off, tl, now)
    }

    /** Caminho de miss (raro): guarda o pacote e dispara a resolução. */
    private fun parkSend(nb: Neighbors, et: Int, key: ByteArray, ko: Int, buf: ByteArray, off: Int, len: Int, now: Long): Boolean {
        synchronized(lock) {
            val n = nb.lookup(key, ko, now)
            if (n != null) return txRaw(KIND_UNI, n.mac, et, buf, off, len, 0)
            val k = key.copyOfRange(ko, ko + nb.keyLen)
            return when (nb.park(k, buf.copyOfRange(off, off + len), now)) {
                Neighbors.PARK_NEW -> { nb.requestFor(k); true }
                Neighbors.PARK_QUEUED -> true
                else -> false
            }
        }
    }

    /** Monta o quadro no buffer da thread chamadora e envia. Sem alocação. */
    private fun txRaw(kind: Int, dmac: ByteArray?, et: Int, src: ByteArray, off: Int, len: Int, dOff: Int): Boolean {
        val b = txTl.get()!!
        when (kind) {
            KIND_UNI -> System.arraycopy(dmac!!, 0, b, 0, 6)
            KIND_BCAST -> Arrays.fill(b, 0, 6, (-1).toByte())
            KIND_MC4 -> {
                b[0] = 0x01; b[1] = 0; b[2] = 0x5e
                b[3] = (src[dOff + 1].toInt() and 0x7f).toByte(); b[4] = src[dOff + 2]; b[5] = src[dOff + 3]
            }
            else -> { b[0] = 0x33; b[1] = 0x33; System.arraycopy(src, dOff + 12, b, 2, 4) }
        }
        System.arraycopy(mac, 0, b, 6, 6)
        Pk.p16(b, 12, et)
        System.arraycopy(src, off, b, ETH_HDR, len)
        return emit(b, ETH_HDR + len)
    }

    // =====================================================================
    // Utilitários para os módulos (sempre sob lock)
    // =====================================================================

    /** Completa para 60 bytes e envia. */
    internal fun emit(buf: ByteArray, len0: Int): Boolean {
        var len = len0
        if (len < MIN_FRAME) { Arrays.fill(buf, len, MIN_FRAME, 0); len = MIN_FRAME }
        val ok = frameOut.send(buf, 0, len)
        if (ok) { txFrames.incrementAndGet(); txBytes.addAndGet(len.toLong()) } else dropped.incrementAndGet()
        return ok
    }

    /** Cabeçalho Ethernet em [ctl] + payload já posicionado em ctl[14..]. */
    internal fun emitCtl(dstMac: ByteArray, et: Int, payloadLen: Int): Boolean {
        System.arraycopy(dstMac, 0, ctl, 0, 6)
        System.arraycopy(mac, 0, ctl, 6, 6)
        Pk.p16(ctl, 12, et)
        return emit(ctl, ETH_HDR + payloadLen)
    }

    /** Envia um pacote IP já pronto para um MAC conhecido (usa [ctl]; src pode ser o próprio ctl na posição 14). */
    internal fun frameLocked(dstMac: ByteArray, et: Int, pkt: ByteArray, off: Int, len: Int): Boolean {
        if (len + ETH_HDR > TX_MAX) return drop()
        if (pkt !== ctl || off != ETH_HDR) System.arraycopy(pkt, off, ctl, ETH_HDR, len)
        return emitCtl(dstMac, et, len)
    }

    /**
     * Envia IPv4 unicast com resolução de próximo salto (usado pelo DHCP em RENEWING).
     * O pacote pode estar em ctl[14..]; se precisar esperar ARP, uma cópia é guardada.
     */
    internal fun transmitV4Locked(pkt: ByteArray, off: Int, len: Int, now: Long) {
        val cfg = v4 ?: return
        val dst = Pk.i32(pkt, off + 16)
        val key: ByteArray
        val ko: Int
        if ((dst and cfg.mask) == cfg.net) { key = pkt; ko = off + 16 } else { key = cfg.gw ?: return; ko = 0 }
        val n = arpN.lookup(key, ko, now)
        if (n != null) { frameLocked(n.mac, ET_IP4, pkt, off, len); return }
        val k = key.copyOfRange(ko, ko + 4)
        if (arpN.park(k, pkt.copyOfRange(off, off + len), now) == Neighbors.PARK_NEW) arpN.requestFor(k)
    }

    internal fun learnArp(ip: ByteArray, m: ByteArray, now: Long) {
        arpN.put(ip, m, now)
        val gw = v4?.gw
        if (gw != null && Arrays.equals(gw, ip)) {
            val nm = arpN.find(ip, 0)!!.mac
            if (gwMac == null || !Arrays.equals(gwMac, nm)) gwHeard = now
            gwMac = nm
        }
        val q = arpN.takePending(ip) ?: return
        for (p in q) frameLocked(m, ET_IP4, p, 0, p.size)
    }

    internal fun learnNd(ip: ByteArray, m: ByteArray, now: Long) {
        ndN.put(ip, m, now)
        val q = ndN.takePending(ip) ?: return
        for (p in q) frameLocked(m, ET_IP6, p, 0, p.size)
    }

    internal fun bindV4(cfg: V4Cfg) { arpN.clear(); gwMac = null; gwHealthy = true; gwHeard = clock.nowMs(); v4 = cfg }
    internal fun unbindV4() { v4 = null; gwMac = null; arpN.dropPending(); arpN.clear(); gwHealthy = true }

    /** Enfileira evento; é entregue depois de soltar o lock. */
    internal fun fire(e: (NetListener) -> Unit) { events.add(e); evPending = true }

    private fun drain() {
        if (!evPending) return
        synchronized(evLock) {
            while (true) {
                val e = synchronized(lock) { events.poll().also { if (it == null) evPending = false } } ?: break
                try { listener?.let(e) } catch (t: Exception) { log("listener: $t") }
            }
        }
    }

    // para testes
    internal fun dhcpState(): Dhcp4.State = synchronized(lock) { dhcp.state }

    private companion object {
        const val IDLE_MS = 30_000L
        const val KIND_UNI = 0
        const val KIND_BCAST = 1
        const val KIND_MC4 = 2
        const val KIND_MC6 = 3
    }
}
