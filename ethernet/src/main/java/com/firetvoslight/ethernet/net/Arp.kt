package com.firetvoslight.ethernet.net

/**
 * ARP: resposta, aprendizado com anti-spoof, sondagem/anúncio de endereço (RFC 5227 resumido),
 * detecção passiva de conflito e saúde do gateway. Todos os métodos exigem o lock da pilha.
 */
internal class ArpModule(private val c: NetStack) {
    companion object {
        const val PROBE_GAP_MS = 400L          // 2 sondas, a 2ª em +400 ms; pronto em ~800 ms
        const val ANNOUNCE_GAP_MS = 1000L
        const val DEFEND_INTERVAL_MS = 10_000L
        const val GW_SILENCE_MS = 4000L        // sem ouvir o gateway com tráfego saindo
        const val GW_PROBE_GAP_MS = 1000L
        const val GW_CYCLE_MIN_MS = 10_000L    // ciclos de sondagem com gateway saudável
        const val GW_DOWN_RETRY_MS = 2000L
    }

    private var probeIp: ByteArray? = null
    private var probeSent = 0
    private var probeNextAt = Long.MAX_VALUE
    private var annLeft = 0
    private var annNextAt = Long.MAX_VALUE
    private var lastDefend = NEVER

    private var hpActive = false
    private var hpStart = 0L
    private var hpCount = 0
    private var hpNextAt = Long.MAX_VALUE
    private var lastCycle = NEVER
    private var downNextAt = Long.MAX_VALUE

    fun reset() {
        probeIp = null; probeSent = 0; probeNextAt = Long.MAX_VALUE
        annLeft = 0; annNextAt = Long.MAX_VALUE; lastDefend = NEVER
        hpActive = false; hpCount = 0; hpNextAt = Long.MAX_VALUE; lastCycle = NEVER; downNextAt = Long.MAX_VALUE
    }

    private fun ourIp(): ByteArray = c.v4?.addr ?: ZERO4

    private fun sendArp(op: Int, dstMac: ByteArray, spa: ByteArray, tha: ByteArray, tpa: ByteArray) {
        val b = c.ctl
        System.arraycopy(dstMac, 0, b, 0, 6)
        System.arraycopy(c.mac, 0, b, 6, 6)
        Pk.p16(b, 12, ET_ARP)
        Pk.p16(b, 14, 1); Pk.p16(b, 16, ET_IP4); b[18] = 6; b[19] = 4; Pk.p16(b, 20, op)
        System.arraycopy(c.mac, 0, b, 22, 6)
        System.arraycopy(spa, 0, b, 28, 4)
        System.arraycopy(tha, 0, b, 32, 6)
        System.arraycopy(tpa, 0, b, 38, 4)
        c.emit(b, 42)
    }

    /** Requisição de resolução (broadcast) ou de refresh/sonda de saúde (unicast, [mac] != null). */
    fun request(ip: ByteArray, mac: ByteArray?) {
        sendArp(1, mac ?: BCAST_MAC, ourIp(), mac ?: ZERO6, ip)
    }

    private fun sendGratuitous() {
        val ip = ourIp()
        sendArp(1, BCAST_MAC, ip, ZERO6, ip)
    }

    // ---------- sondagem / anúncio ----------

    fun startProbe(ip: ByteArray, now: Long) {
        probeIp = ip.copyOf()
        sendArp(1, BCAST_MAC, ZERO4, ZERO6, ip)
        probeSent = 1
        probeNextAt = now + PROBE_GAP_MS
    }

    fun startAnnounce(now: Long) {
        sendGratuitous()
        annLeft = 1
        annNextAt = now + ANNOUNCE_GAP_MS
    }

    // ---------- recepção ----------

    fun onArp(buf: ByteArray, off: Int, len: Int, now: Long) {
        val a = off + ETH_HDR
        if (len - ETH_HDR < 28) { c.drop(); return }
        if (Pk.u16(buf, a) != 1 || Pk.u16(buf, a + 2) != ET_IP4 || buf[a + 4].toInt() != 6 || buf[a + 5].toInt() != 4) { c.drop(); return }
        val op = Pk.u16(buf, a + 6)
        if (op != 1 && op != 2) { c.drop(); return }
        val sm = a + 8
        val sip = a + 14
        val tip = a + 24
        // anti-spoof básico: MAC do ARP igual ao da origem Ethernet, e não multicast/zero
        if (!Pk.eq(buf, sm, buf, off + 6, 6) || Pk.isMulticastMac(buf, sm) || Pk.isZero(buf, sm, 6)) { c.drop(); return }
        if (Pk.eq(buf, sm, c.mac, 0, 6)) return

        val sipZero = Pk.isZero(buf, sip, 4)

        // conflito durante a sondagem
        val pIp = probeIp
        if (pIp != null) {
            val clash = if (sipZero) Pk.eq(buf, tip, pIp, 0, 4) else Pk.eq(buf, sip, pIp, 0, 4)
            if (clash) { probeIp = null; probeNextAt = Long.MAX_VALUE; c.dhcp.onProbeConflict(now) }
            return
        }

        val cfg = c.v4 ?: return
        val spaI = Pk.i32(buf, sip)
        val tpaI = Pk.i32(buf, tip)

        if (spaI == cfg.addrI) {
            // outro dispositivo usa o nosso IP: defende uma vez; se repetir, DECLINE e recomeça
            if (now - lastDefend >= DEFEND_INTERVAL_MS) { lastDefend = now; sendGratuitous() }
            else c.dhcp.onConflictBound(now)
            return
        }

        if (op == 1 && tpaI == cfg.addrI) {
            val ip = Pk.copy(buf, sip, 4)
            val m = Pk.copy(buf, sm, 6)
            if (sipZero) sendArp(2, BCAST_MAC, cfg.addr, m, ZERO4)     // sonda de outro host: defende
            else sendArp(2, m, cfg.addr, m, ip)
        }

        // aprendizado: só IPs da nossa sub-rede; cria entrada se for conosco, esperada ou já existente
        if (sipZero || spaI == cfg.bcast || (spaI and cfg.mask) != cfg.net) return
        val ip = Pk.copy(buf, sip, 4)
        val wanted = tpaI == cfg.addrI || c.arpN.find(ip, 0) != null || c.arpN.isPending(ip)
        if (wanted) c.learnArp(ip, Pk.copy(buf, sm, 6), now)
    }

    // ---------- saúde do gateway ----------

    /** Chamado quando se ouve o gateway de novo estando marcado como fora. */
    fun gatewayBack(now: Long) {
        if (c.gwHealthy) return
        c.gwHealthy = true
        hpActive = false; lastCycle = now; downNextAt = Long.MAX_VALUE
        c.log("gateway voltou")
        c.fire { it.onGatewayHealth(true) }
    }

    private fun startCycle(now: Long, gm: ByteArray, gw: ByteArray) {
        hpActive = true; hpStart = now; hpCount = 1; hpNextAt = now + GW_PROBE_GAP_MS; lastCycle = now
        request(gw, gm)
    }

    private fun healthTick(now: Long) {
        val cfg = c.v4
        val gw = cfg?.gw
        val gm = c.gwMac
        if (gw == null || gm == null) { hpActive = false; return }
        if (hpActive) {
            if (c.gwHeard >= hpStart) {      // respondeu (ou qualquer coisa vinda dele)
                hpActive = false
                gatewayBack(now)
                return
            }
            if (now >= hpNextAt) {
                if (hpCount < 3) { hpCount++; hpNextAt = now + GW_PROBE_GAP_MS; request(gw, gm) }
                else {
                    hpActive = false
                    downNextAt = now + GW_DOWN_RETRY_MS
                    if (c.gwHealthy) {
                        c.gwHealthy = false
                        c.log("gateway sem resposta")
                        c.fire { it.onGatewayHealth(false) }
                    }
                }
            }
            return
        }
        if (!c.gwHealthy) {
            if (now >= downNextAt) startCycle(now, gm, gw)
            return
        }
        val heard = c.gwHeard
        val out = c.lastOutbound
        if (now - heard >= GW_SILENCE_MS && out > heard && now - out <= GW_SILENCE_MS && now - lastCycle >= GW_CYCLE_MIN_MS) {
            startCycle(now, gm, gw)
        }
    }

    // ---------- tempo ----------

    fun tick(now: Long) {
        if (probeIp != null && now >= probeNextAt) {
            val ip = probeIp!!
            if (probeSent < 2) {
                sendArp(1, BCAST_MAC, ZERO4, ZERO6, ip); probeSent = 2; probeNextAt = now + PROBE_GAP_MS
            } else {
                probeIp = null; probeNextAt = Long.MAX_VALUE
                c.dhcp.onProbeOk(now)
            }
        }
        if (annLeft > 0 && now >= annNextAt) {
            annLeft = 0; annNextAt = Long.MAX_VALUE
            if (c.v4 != null) sendGratuitous()
        }
        healthTick(now)
    }

    fun deadline(now: Long): Long {
        var d = minOf(probeNextAt, annNextAt)
        val cfg = c.v4
        if (cfg?.gw != null && c.gwMac != null) {
            d = if (hpActive) minOf(d, hpNextAt)
            else if (!c.gwHealthy) minOf(d, downNextAt)
            else if (c.lastOutbound > c.gwHeard) minOf(d, maxOf(c.gwHeard + GW_SILENCE_MS, now + 500L))
            else d
        }
        return d
    }
}
