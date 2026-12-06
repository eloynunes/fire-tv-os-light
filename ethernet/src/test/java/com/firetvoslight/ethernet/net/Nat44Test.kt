package com.firetvoslight.ethernet.net

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class Nat44Test {
    private fun ip(vararg o: Int) = ByteArray(4) { o[it].toByte() }

    private val lease = OUR_IP                 // 192.0.2.50/24 (documentação)
    private val remote = v4("203.0.113.9")
    private val tunA = ip(10, 254, 254, 2)

    private fun nat(): Nat44 = Nat44().also { assertArrayEquals(tunA, it.update(lease, 24)) }

    // ---------------------------------------------------------------- referência independente

    private fun sum(a: ByteArray, o: Int, n: Int): Long {
        var s = 0L; var i = 0
        while (i < n) {
            val hi = a[o + i].toInt() and 0xff
            val lo = if (i + 1 < n) a[o + i + 1].toInt() and 0xff else 0
            s += (hi shl 8) or lo; i += 2
        }
        return s
    }

    private fun ipOk(p: ByteArray, o: Int = 0) = refCsum(p, o, (p[o].toInt() and 0xf) * 4) == 0

    /** Checksum TCP/UDP com pseudo-cabeçalho; 0 = válido. */
    private fun l4Ok(p: ByteArray, o: Int = 0, len: Int = u16(p, o + 2)): Boolean {
        val ihl = (p[o].toInt() and 0xf) * 4
        val l4len = len - ihl
        val seed = sum(p, o + 12, 8) + (p[o + 9].toInt() and 0xff) + l4len
        return refCsum(p, o + ihl, l4len, seed) == 0
    }

    private fun tcpPacket(src: ByteArray, dst: ByteArray, payload: Int = 37): ByteArray {
        val t = ByteArray(20 + payload)
        put16(t, 0, 40000); put16(t, 2, 443); t[12] = 0x50; t[13] = 0x18
        for (i in 0 until payload) t[20 + i] = (i * 7).toByte()
        val p = ip4Packet(src, dst, 6, t)
        val seed = sum(p, 12, 8) + 6 + t.size
        put16(p, 36, refCsum(p, 20, t.size, seed))
        assertTrue(l4Ok(p))
        return p
    }

    private fun icmpPacket(src: ByteArray, dst: ByteArray, type: Int, code: Int, body: ByteArray): ByteArray {
        val m = ByteArray(8 + body.size)
        m[0] = type.toByte(); m[1] = code.toByte()
        if (type == 3 && code == 4) put16(m, 6, 1400) // MTU sugerido
        System.arraycopy(body, 0, m, 8, body.size)
        put16(m, 2, refCsum(m, 0, m.size))
        return ip4Packet(src, dst, 1, m)
    }

    private fun icmpOk(p: ByteArray) = refCsum(p, 20, u16(p, 2) - 20) == 0

    // ---------------------------------------------------------------- endereço do TUN

    @Test fun escolheEnderecoForaDaRedeDoLease() {
        assertArrayEquals(tunA, Nat44.tunAddressFor(lease, 24))
        assertArrayEquals(ip(172, 31, 254, 2), Nat44.tunAddressFor(ip(10, 1, 2, 3), 8))
        assertArrayEquals(ip(172, 31, 254, 2), Nat44.tunAddressFor(ip(10, 254, 254, 7), 24))
        assertArrayEquals(tunA, Nat44.tunAddressFor(ip(172, 31, 254, 9), 24))
        assertArrayEquals(tunA, Nat44.tunAddressFor(ip(192, 168, 254, 9), 24))
    }

    // ---------------------------------------------------------------- TCP/UDP

    @Test fun saidaTcpTrocaOrigemEMantemChecksums() {
        val n = nat()
        val p = tcpPacket(tunA, remote)
        assertTrue(n.outbound(p, 0, p.size))
        assertArrayEquals(lease, p.copyOfRange(12, 16))
        assertArrayEquals(remote, p.copyOfRange(16, 20))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p))
    }

    @Test fun entradaTcpTrocaDestinoEMantemChecksums() {
        val n = nat()
        val p = tcpPacket(remote, lease, payload = 1400)
        assertTrue(n.inbound(p, 0, p.size))
        assertArrayEquals(tunA, p.copyOfRange(16, 20))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p))
    }

    @Test fun udpComChecksumEUdpSemChecksum() {
        val n = nat()
        val p = udp4Packet(remote, lease, 53, 5353, ByteArray(33) { it.toByte() })
        assertTrue(n.inbound(p, 0, p.size))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p)); assertNotEquals(0, u16(p, 26))

        val z = udp4Packet(tunA, remote, 5353, 53, ByteArray(10))
        put16(z, 26, 0)
        assertTrue(n.outbound(z, 0, z.size))
        assertEquals(0, u16(z, 26))
        assertTrue(ipOk(z))
        assertArrayEquals(lease, z.copyOfRange(12, 16))
    }

    @Test fun udpCujaSomaResultaZeroViraFfff() {
        // Procura um payload em que o checksum UDP depois do NAT dê 0 (precisa ser 0xffff).
        val n = nat()
        val rnd = Random(3)
        var seen = false
        repeat(200_000) {
            if (seen) return@repeat
            val d = ByteArray(4); rnd.nextBytes(d)
            val p = udp4Packet(remote, lease, 1, 2, d)
            n.inbound(p, 0, p.size)
            assertNotEquals(0, u16(p, 26))
            assertTrue(l4Ok(p))
            if (u16(p, 26) == 0xffff) seen = true
        }
        assertTrue("caso 0xffff não exercitado", seen)
    }

    @Test fun fragmentoNaoInicialSoMexeNoIp() {
        val n = nat()
        val p = tcpPacket(remote, lease)
        put16(p, 6, 185) // offset != 0
        put16(p, 10, 0); put16(p, 10, refCsum(p, 0, 20))
        val l4Before = p.copyOfRange(20, p.size)
        assertTrue(n.inbound(p, 0, p.size))
        assertTrue(ipOk(p))
        assertArrayEquals(l4Before, p.copyOfRange(20, p.size))
    }

    @Test fun primeiroFragmentoComMaisFragmentosAcertaOL4() {
        val n = nat()
        val p = tcpPacket(tunA, remote)
        val before = Pk.u16(p, 36)
        put16(p, 6, 0x2000) // MF, offset 0
        put16(p, 10, 0); put16(p, 10, refCsum(p, 0, 20))
        assertTrue(n.outbound(p, 0, p.size))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p)); assertNotEquals(before, u16(p, 36))
    }

    @Test fun cabecalhoComOpcoes() {
        val n = nat()
        val base = tcpPacket(remote, lease)
        val p = ByteArray(base.size + 4)
        System.arraycopy(base, 0, p, 0, 20)
        p[20] = 1; p[21] = 1; p[22] = 1; p[23] = 0 // NOP NOP NOP EOL
        System.arraycopy(base, 20, p, 24, base.size - 20)
        p[0] = 0x46; put16(p, 2, p.size); put16(p, 10, 0); put16(p, 10, refCsum(p, 0, 24))
        assertTrue(l4Ok(p))
        assertTrue(n.inbound(p, 0, p.size))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p))
    }

    @Test fun traduzEmDeslocamento() {
        val n = nat()
        val p = tcpPacket(tunA, remote)
        val buf = ByteArray(p.size + 30)
        System.arraycopy(p, 0, buf, 14, p.size)
        assertTrue(n.outbound(buf, 14, p.size + 5)) // len pode ser maior que o total do IP
        val q = buf.copyOfRange(14, 14 + p.size)
        assertTrue(ipOk(q)); assertTrue(l4Ok(q))
        assertArrayEquals(lease, q.copyOfRange(12, 16))
    }

    // ---------------------------------------------------------------- ICMP

    @Test fun ecoIcmpSoTrocaOIp() {
        val n = nat()
        val p = icmpPacket(tunA, remote, 8, 0, ByteArray(56) { it.toByte() })
        val icmpBefore = p.copyOfRange(20, p.size)
        assertTrue(n.outbound(p, 0, p.size))
        assertTrue(ipOk(p)); assertTrue(icmpOk(p))
        assertArrayEquals(icmpBefore, p.copyOfRange(20, p.size))
    }

    @Test fun erroIcmpDeEntradaTraduzOPacoteCitado() {
        // Roteador avisa "fragmentação necessária" sobre um TCP que saiu do lease.
        for (cut in listOf(28, 40, 1000)) { // 8 bytes de TCP, 20 (com checksum) e o pacote inteiro
            val n = nat()
            val orig = tcpPacket(lease, remote)
            val quoted = orig.copyOf(minOf(cut, orig.size))
            val p = icmpPacket(v4("198.51.100.1"), lease, 3, 4, quoted)
            assertTrue(n.inbound(p, 0, p.size))
            assertArrayEquals(tunA, p.copyOfRange(16, 20))      // destino externo
            assertTrue(ipOk(p)); assertTrue("ICMP externo (cut=$cut)", icmpOk(p))
            val inner = p.copyOfRange(28, p.size)
            assertArrayEquals(tunA, inner.copyOfRange(12, 16))  // origem interna
            assertTrue(ipOk(inner))
            if (cut >= orig.size) assertTrue(l4Ok(inner, 0, inner.size))
            assertEquals(1400, u16(p, 26))
        }
    }

    @Test fun erroIcmpDeEntradaComUdpCitado() {
        val n = nat()
        val orig = udp4Packet(lease, remote, 33434, 33435, ByteArray(12))
        val p = icmpPacket(v4("198.51.100.7"), lease, 11, 0, orig) // traceroute: TTL excedido
        assertTrue(n.inbound(p, 0, p.size))
        val inner = p.copyOfRange(28, p.size)
        assertTrue(ipOk(p)); assertTrue(icmpOk(p)); assertTrue(ipOk(inner)); assertTrue(l4Ok(inner))
        assertArrayEquals(tunA, inner.copyOfRange(12, 16))
    }

    @Test fun erroIcmpDeSaidaTraduzDestinoCitado() {
        // O sistema responde "porta inalcançável" a um UDP que chegou (já traduzido) para o TUN.
        val n = nat()
        val orig = udp4Packet(remote, tunA, 53, 40000, ByteArray(20))
        val p = icmpPacket(tunA, remote, 3, 3, orig)
        assertTrue(n.outbound(p, 0, p.size))
        assertArrayEquals(lease, p.copyOfRange(12, 16))
        val inner = p.copyOfRange(28, p.size)
        assertArrayEquals(lease, inner.copyOfRange(16, 20))
        assertTrue(ipOk(p)); assertTrue(icmpOk(p)); assertTrue(ipOk(inner)); assertTrue(l4Ok(inner))
    }

    @Test fun erroIcmpCitandoOutroEnderecoNaoMexeNoInterno() {
        val n = nat()
        val orig = tcpPacket(v4("192.0.2.77"), remote)
        val p = icmpPacket(v4("198.51.100.1"), lease, 3, 1, orig)
        assertTrue(n.inbound(p, 0, p.size))
        assertArrayEquals(orig, p.copyOfRange(28, p.size))
        assertTrue(ipOk(p)); assertTrue(icmpOk(p))
    }

    // ---------------------------------------------------------------- passa sem mudar

    @Test fun broadcastMulticastEOutrosDestinosPassamIntactos() {
        val n = nat()
        for (dst in listOf(ip(255, 255, 255, 255), v4("192.0.2.255"), ip(224, 0, 0, 251), v4("192.0.2.77"))) {
            val p = udp4Packet(remote, dst, 1, 2, ByteArray(8))
            val c = p.copyOf()
            assertFalse(n.inbound(p, 0, p.size))
            assertArrayEquals(c, p)
        }
        val o = tcpPacket(v4("192.0.2.77"), remote) // origem que não é o TUN
        val oc = o.copyOf()
        assertFalse(n.outbound(o, 0, o.size)); assertArrayEquals(oc, o)
    }

    @Test fun ipv6ELixoPassamIntactos() {
        val n = nat()
        val six = ByteArray(60); six[0] = 0x60
        val c6 = six.copyOf()
        assertFalse(n.inbound(six, 0, six.size)); assertFalse(n.outbound(six, 0, six.size))
        assertArrayEquals(c6, six)
        val rnd = Random(11)
        repeat(5000) {
            val b = ByteArray(rnd.nextInt(80)); rnd.nextBytes(b)
            if (b.isNotEmpty()) b[0] = (0x40 or (b[0].toInt() and 0x0f)).toByte()
            n.inbound(b, 0, b.size); n.outbound(b, 0, b.size) // nunca lança
        }
    }

    @Test fun semMapeamentoNadaMuda() {
        val n = Nat44()
        val p = tcpPacket(remote, lease); val c = p.copyOf()
        assertFalse(n.inbound(p, 0, p.size)); assertArrayEquals(c, p)
        assertFalse(n.active)
    }

    @Test fun renovacaoComNovoEnderecoAtualizaOMapeamento() {
        val n = nat()
        val novo = v4("192.0.2.51")
        assertArrayEquals(tunA, n.update(novo, 24))
        val velho = tcpPacket(remote, lease)
        assertFalse(n.inbound(velho, 0, velho.size))
        val p = tcpPacket(remote, novo)
        assertTrue(n.inbound(p, 0, p.size))
        assertTrue(ipOk(p)); assertTrue(l4Ok(p))
        val o = tcpPacket(tunA, remote)
        assertTrue(n.outbound(o, 0, o.size))
        assertArrayEquals(novo, o.copyOfRange(12, 16))
        assertNull(n.update(null, 0)); assertFalse(n.active)
    }

    @Test fun ajusteIncrementalIgualAoRecalculo() {
        val rnd = Random(5)
        repeat(20_000) {
            val d = ByteArray(2 + rnd.nextInt(40) * 2); rnd.nextBytes(d)
            val cs = refCsum(d, 0, d.size)
            val nw = rnd.nextInt()
            if (d.size < 4) return@repeat
            val oldW = Pk.i32(d, 0)
            Pk.p32(d, 0, nw)
            val full = refCsum(d, 0, d.size)
            val inc = Nat44.adjust32(cs, oldW, nw)
            // 0x0000 e 0xffff são o mesmo valor em complemento de 1
            assertTrue(inc == full || (inc xor full) == 0xffff && (inc == 0 || full == 0))
        }
    }
}
