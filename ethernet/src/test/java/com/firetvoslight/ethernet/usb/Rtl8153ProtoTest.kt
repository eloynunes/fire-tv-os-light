package com.firetvoslight.ethernet.usb

import com.firetvoslight.ethernet.usb.Rtl8153Proto as P
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class Rtl8153ProtoTest {

    // ---------------------------------------------------------------- registradores

    @Test fun write4UsaDwordInteiroLittleEndian() {
        val w = P.write4(P.PLA_RCR, P.MCU_PLA, 0x0A0B0C0D)
        assertEquals(0xc010, w.addr)
        assertEquals(0x01ff, w.index)
        assertArrayEquals(byteArrayOf(0x0D, 0x0C, 0x0B, 0x0A), w.data)
    }

    @Test fun write2AlinhadoEDeslocado() {
        val a = P.write2(0xe610, P.MCU_PLA, 0xBEEF)
        assertEquals(0xe610, a.addr)
        assertEquals(0x0133, a.index)
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBE.toByte(), 0, 0), a.data)

        val b = P.write2(0xe612, P.MCU_USB, 0xBEEF)
        assertEquals(0xe610, b.addr)
        assertEquals(0x00cc, b.index)
        assertArrayEquals(byteArrayOf(0, 0, 0xEF.toByte(), 0xBE.toByte()), b.data)
    }

    @Test fun write1EmCadaByteDoDword() {
        val expectEn = intArrayOf(0x11, 0x22, 0x44, 0x88)
        for (k in 0..3) {
            val w = P.write1(0xe810 + k, P.MCU_PLA, 0x1A5) // só o byte baixo vale
            assertEquals(0xe810, w.addr)
            assertEquals(0x0100 or expectEn[k], w.index)
            val d = ByteArray(4); d[k] = 0xA5.toByte()
            assertArrayEquals(d, w.data)
        }
    }

    @Test fun extraiLeituras() {
        val dword = P.le32(byteArrayOf(0x11, 0x22, 0x33, 0x44))
        assertEquals(0x44332211, dword)
        assertEquals(0x11, P.extract1(0xe813 - 3, dword))
        assertEquals(0x44, P.extract1(0xe813, dword))
        assertEquals(0x2211, P.extract2(0xe610, dword))
        assertEquals(0x4433, P.extract2(0xe612, dword))
        assertEquals(0xe610, P.alignedAddr(0xe612))
        assertEquals(0xe814, P.alignedAddr(0xe815))
    }

    @Test fun janelaOcp() {
        assertEquals(0xa000, P.ocpPage(0xa420))
        assertEquals(0xb420, P.ocpWindow(0xa420))
        assertEquals(0xb400, P.ocpWindow(P.OCP_BASE_MII))
    }

    @Test fun versoesEVelocidade() {
        assertEquals("RTL8153B", P.chipName(0x6000))
        assertEquals("RTL8153B", P.chipName(0x6010))
        assertEquals("RTL8153", P.chipName(0x5c20))
        assertNull(P.chipName(0x1234))
        assertTrue(P.isSupported(0x6010))
        assertFalse(P.isSupported(0x5c30))
        assertEquals(1_000_000_000L, P.linkSpeed(0x0013))
        assertTrue(P.linkUp(0x0013))
        assertEquals(100_000_000L, P.linkSpeed(0x000b))
        assertFalse(P.linkUp(0x0000))
        assertEquals(0L, P.linkSpeed(0x0000))
    }

    @Test fun earlySizeDoBufferDe16k() {
        // (16384 - (1522 + 24 + 8)) / 8
        assertEquals(1853, P.rxEarlySize(16384))
    }

    // ---------------------------------------------------------------- TX

    @Test fun descritorDeTx() {
        val d = ByteArray(10)
        P.putTxDesc(d, 2, 60)
        assertEquals(60 or (1 shl 31) or (1 shl 30), P.le32(d, 2))
        assertEquals(0, P.le32(d, 6))
        assertEquals(0x3C, d[2].toInt())
        assertEquals(0xC0, d[5].toInt() and 0xFF)
    }

    @Test(expected = IllegalArgumentException::class)
    fun descritorDeTxRecusaZero() { P.putTxDesc(ByteArray(8), 0, 0) }

    // ---------------------------------------------------------------- RX

    private fun frame(len: Int, seed: Int) = ByteArray(len) { (seed + it).toByte() }

    /** Monta um registro: descritor de 24 bytes + quadro + CRC (4) + padding até múltiplo de 8. */
    private fun record(out: ByteArrayOutputStream, f: ByteArray, lenField: Int = f.size + 4, pad: Boolean = true) {
        val d = ByteArray(24)
        P.putLe32(d, 0, lenField or (0x5 shl 16)) // bits altos (flags) devem ser ignorados
        P.putLe32(d, 4, 0x00180000)
        out.write(d)
        out.write(f)
        out.write(byteArrayOf(1, 2, 3, 4)) // CRC
        if (pad) { val n = f.size + 4; out.write(ByteArray((n + 7) / 8 * 8 - n)) }
    }

    private class Got(val off: Int, val len: Int)

    private fun parse(b: ByteArray, len: Int = b.size): Pair<P.RxResult, List<Got>> {
        val got = ArrayList<Got>()
        val r = P.parseRx(b, len) { o, l -> got += Got(o, l) }
        return r to got
    }

    @Test fun agregadoComVariosQuadrosEAlinhamento() {
        val f1 = frame(42, 1)   // 46 com CRC → 48
        val f2 = frame(60, 50)  // 64 → 64
        val f3 = frame(1514, 9) // 1518 → 1520
        val o = ByteArrayOutputStream()
        record(o, f1); record(o, f2); record(o, f3)
        val b = o.toByteArray()
        val (r, got) = parse(b)
        assertEquals(3, r.frames); assertEquals(0, r.errors); assertEquals(0, r.dropped)
        assertEquals(listOf(24, 24 + 48 + 24, 24 + 48 + 24 + 64 + 24), got.map { it.off })
        assertEquals(listOf(42, 60, 1514), got.map { it.len })
        assertArrayEquals(f1, b.copyOfRange(got[0].off, got[0].off + 42))
        assertArrayEquals(f2, b.copyOfRange(got[1].off, got[1].off + 60))
        assertArrayEquals(f3, b.copyOfRange(got[2].off, got[2].off + 1514))
    }

    @Test fun ultimoRegistroSemPaddingAindaEntrega() {
        val o = ByteArrayOutputStream()
        record(o, frame(42, 1)); record(o, frame(43, 7), pad = false)
        val (r, got) = parse(o.toByteArray())
        assertEquals(2, r.frames); assertEquals(0, r.errors)
        assertEquals(43, got[1].len)
    }

    @Test fun descritorTruncadoNoFimContaErro() {
        val o = ByteArrayOutputStream()
        record(o, frame(42, 1))
        o.write(ByteArray(10)) // pedaço de descritor
        val (r, got) = parse(o.toByteArray())
        assertEquals(1, r.frames); assertEquals(1, r.errors); assertEquals(1, got.size)
    }

    @Test fun comprimentoMaiorQueORestanteDescartaOResto() {
        val o = ByteArrayOutputStream()
        record(o, frame(42, 1))
        record(o, frame(60, 2), lenField = 4000)
        record(o, frame(60, 3))
        val (r, got) = parse(o.toByteArray())
        assertEquals(1, r.frames); assertEquals(1, r.errors); assertEquals(1, got.size)
    }

    @Test fun comprimentoNoLimiteDaMascaraEhLixo() {
        val b = ByteArray(40000)
        P.putLe32(b, 0, 0x7fff)
        val (r, got) = parse(b)
        assertEquals(0, r.frames); assertEquals(1, r.errors); assertTrue(got.isEmpty())
    }

    @Test fun quadroCurtoDemaisEhDescartadoSemPerderOsSeguintes() {
        val o = ByteArrayOutputStream()
        record(o, frame(10, 1)) // 14 com CRC < 18
        record(o, frame(42, 2))
        val (r, got) = parse(o.toByteArray())
        assertEquals(1, r.frames); assertEquals(1, r.dropped); assertEquals(0, r.errors)
        assertEquals(42, got[0].len)
    }

    @Test fun lenMenorQueOBufferEhRespeitado() {
        val o = ByteArrayOutputStream()
        record(o, frame(42, 1)); record(o, frame(42, 2))
        val b = o.toByteArray()
        val (r, _) = parse(b.copyOf(b.size + 100), 72) // só o primeiro registro conta
        assertEquals(1, r.frames); assertEquals(0, r.errors)
    }

    @Test fun lixoAleatorioNuncaSaiDoBuffer() {
        val rnd = java.util.Random(7)
        repeat(2000) {
            val b = ByteArray(rnd.nextInt(200))
            rnd.nextBytes(b)
            P.parseRx(b, b.size) { off, len ->
                assertTrue(off >= 0 && len >= 14 && off + len <= b.size)
            }
        }
    }
}
