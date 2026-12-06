package com.firetvoslight.ethernet.net

/**
 * NAT 1:1 de IPv4 entre o TUN e o cabo.
 *
 * Por que existe: se o endereço do DHCP ficar no TUN e o Wi‑Fi estiver na mesma rede, o kernel
 * responde ao ARP do roteador por esse endereço também pelo Wi‑Fi (arp_ignore=0, modelo de host
 * fraco) e o roteador passa a mandar o tráfego de volta pelo Wi‑Fi. Com o NAT, o TUN recebe um
 * endereço privado fixo fora da rede do cabo (/32) e o endereço do DHCP só existe nesta pilha:
 * só ela responde ARP por ele, pelo cabo.
 *
 *  - saída (TUN → cabo): origem tunAddr → leaseIp;
 *  - entrada (cabo → TUN): destino leaseIp → tunAddr;
 *  - checksums atualizados de forma incremental (RFC 1624): cabeçalho IPv4, TCP e UDP (exceto
 *    UDP com checksum 0) com pseudo-cabeçalho; fragmentos que não são o primeiro só no IP;
 *  - erros ICMP (tipos 3, 11, 12): traduz também o cabeçalho IP interno (e seu checksum, e o
 *    checksum TCP/UDP interno quando cabe no trecho citado) e acerta o checksum ICMP externo,
 *    para PMTU e traceroute continuarem funcionando;
 *  - broadcast/multicast e todo o resto passam sem mudança. IPv6 não é tocado.
 *
 * Threads: [outbound] vem da thread do TUN e [inbound] da thread USB; o mapeamento é um objeto
 * imutável trocado por referência volátil. Tradução feita no próprio buffer, sem alocação.
 */
class Nat44 {

    private class Mapping(val lease: Int, val tun: Int)

    @Volatile private var map: Mapping? = null

    /** Ativa/atualiza o mapeamento para o lease atual (null = desliga). Devolve o endereço do TUN. */
    fun update(leaseIp: ByteArray?, prefixLength: Int): ByteArray? {
        if (leaseIp == null) { map = null; return null }
        val tun = tunAddressFor(leaseIp, prefixLength)
        map = Mapping(Pk.i32(leaseIp, 0), Pk.i32(tun, 0))
        return tun
    }

    val active: Boolean get() = map != null

    /** Pacote IP vindo dos apps (TUN). Traduz no lugar. false = não mexeu (não é IPv4 do TUN). */
    fun outbound(b: ByteArray, off: Int, len: Int): Boolean {
        val m = map ?: return false
        val ihl = header(b, off, len) ?: return false
        if (Pk.i32(b, off + 12) != m.tun) return false
        translate(b, off, ihl, off + 12, m.tun, m.lease)
        icmpError(b, off, ihl, inner = 16, from = m.tun, to = m.lease)
        return true
    }

    /** Pacote IP vindo do cabo para o TUN. Traduz no lugar. false = não era para o lease (fica como está). */
    fun inbound(b: ByteArray, off: Int, len: Int): Boolean {
        val m = map ?: return false
        val ihl = header(b, off, len) ?: return false
        if (Pk.i32(b, off + 16) != m.lease) return false
        translate(b, off, ihl, off + 16, m.lease, m.tun)
        icmpError(b, off, ihl, inner = 12, from = m.lease, to = m.tun)
        return true
    }

    // ------------------------------------------------------------------ interno

    /** Valida o cabeçalho IPv4 e devolve o IHL em bytes (null = não é IPv4 utilizável). */
    private fun header(b: ByteArray, off: Int, len: Int): Int? {
        if (off < 0 || len < 20 || off + len > b.size) return null
        if ((b[off].toInt() ushr 4) and 0xf != 4) return null
        val ihl = (b[off].toInt() and 0xf) shl 2
        val tl = Pk.u16(b, off + 2)
        if (ihl < 20 || tl < ihl || tl > len) return null
        return ihl
    }

    /** Troca o endereço em [addrAt] e acerta o checksum IP e o do TCP/UDP (pseudo-cabeçalho). */
    private fun translate(b: ByteArray, ip: Int, ihl: Int, addrAt: Int, from: Int, to: Int) {
        Pk.p32(b, addrAt, to)
        Pk.p16(b, ip + 10, adjust32(Pk.u16(b, ip + 10), from, to))
        val tl = Pk.u16(b, ip + 2)
        if (Pk.u16(b, ip + 6) and 0x1fff != 0) return   // fragmento não inicial: só o IP
        val l4 = ip + ihl
        when (b[ip + 9].toInt() and 0xff) {
            PROTO_TCP -> if (tl >= ihl + 18) Pk.p16(b, l4 + 16, adjust32(Pk.u16(b, l4 + 16), from, to))
            PROTO_UDP -> if (tl >= ihl + 8) {
                val c = Pk.u16(b, l4 + 6)
                if (c != 0) Pk.p16(b, l4 + 6, udpFix(adjust32(c, from, to)))
            }
        }
    }

    /**
     * Erro ICMP: o pacote citado é o que foi no sentido oposto, então o endereço a traduzir fica
     * em [inner] (16 = destino interno na saída; 12 = origem interna na entrada).
     */
    private fun icmpError(b: ByteArray, ip: Int, ihl: Int, inner: Int, from: Int, to: Int) {
        if (b[ip + 9].toInt() and 0xff != PROTO_ICMP) return
        if (Pk.u16(b, ip + 6) and 0x1fff != 0) return
        val tl = Pk.u16(b, ip + 2)
        val icmp = ip + ihl
        if (tl < ihl + 8 + 20) return
        val type = b[icmp].toInt() and 0xff
        if (type != 3 && type != 11 && type != 12) return
        val i = icmp + 8                                  // cabeçalho IP citado
        val end = ip + tl
        if ((b[i].toInt() ushr 4) and 0xf != 4) return
        val iihl = (b[i].toInt() and 0xf) shl 2
        if (iihl < 20 || i + iihl > end) return
        if (Pk.i32(b, i + inner) != from) return

        var icmpCs = Pk.u16(b, icmp + 2)
        // endereço interno (também entra na soma do ICMP externo)
        Pk.p32(b, i + inner, to)
        icmpCs = adjust32(icmpCs, from, to)
        // checksum do cabeçalho interno
        val oldIc = Pk.u16(b, i + 10)
        val newIc = adjust32(oldIc, from, to)
        Pk.p16(b, i + 10, newIc)
        icmpCs = adjust16(icmpCs, oldIc, newIc)
        // checksum TCP/UDP interno, se estiver no trecho citado e for o primeiro fragmento
        if (Pk.u16(b, i + 6) and 0x1fff == 0) {
            val l4 = i + iihl
            val at = when (b[i + 9].toInt() and 0xff) {
                PROTO_TCP -> if (l4 + 18 <= end) l4 + 16 else -1
                PROTO_UDP -> if (l4 + 8 <= end && Pk.u16(b, l4 + 6) != 0) l4 + 6 else -1
                else -> -1
            }
            if (at >= 0) {
                val old = Pk.u16(b, at)
                var nw = adjust32(old, from, to)
                if (b[i + 9].toInt() and 0xff == PROTO_UDP) nw = udpFix(nw)
                Pk.p16(b, at, nw)
                icmpCs = adjust16(icmpCs, old, nw)
            }
        }
        Pk.p16(b, icmp + 2, icmpCs)
    }

    companion object {
        private const val PROTO_ICMP = 1
        private const val PROTO_TCP = 6
        private const val PROTO_UDP = 17

        /** Candidatos ao endereço do TUN, em ordem: x.254.254.2 nas faixas privadas 10/8, 172.16/12 e 192.168/16. */
        private val CANDIDATES = arrayOf(
            byteArrayOf(10, 254.toByte(), 254.toByte(), 2),
            byteArrayOf(172.toByte(), 31, 254.toByte(), 2),
            byteArrayOf(192.toByte(), 168.toByte(), 254.toByte(), 2),
        )

        /** Primeiro candidato fora da rede do lease. */
        fun tunAddressFor(leaseIp: ByteArray, prefixLength: Int): ByteArray {
            val p = prefixLength.coerceIn(0, 32)
            val mask = if (p == 0) 0 else (-1 shl (32 - p))
            val net = Pk.i32(leaseIp, 0) and mask
            for (c in CANDIDATES) if (Pk.i32(c, 0) and mask != net) return c.copyOf()
            return CANDIDATES[0].copyOf() // só com prefixo /0, que não acontece com DHCP
        }

        /** RFC 1624 eq. 3: HC' = ~(~HC + ~m + m') para uma palavra de 16 bits. */
        fun adjust16(cs: Int, old: Int, new: Int): Int {
            var s = (cs.inv() and 0xffff) + (old.inv() and 0xffff) + (new and 0xffff)
            s = (s and 0xffff) + (s ushr 16)
            s = (s and 0xffff) + (s ushr 16)
            return s.inv() and 0xffff
        }

        /** Mesmo ajuste para um valor de 32 bits (duas palavras). */
        fun adjust32(cs: Int, old: Int, new: Int): Int =
            adjust16(adjust16(cs, old ushr 16, new ushr 16), old and 0xffff, new and 0xffff)

        /** No UDP, checksum calculado 0 é transmitido como 0xffff (0 significa "sem checksum"). */
        private fun udpFix(c: Int) = if (c == 0) 0xffff else c
    }
}
