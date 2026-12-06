package com.firetvoslight.ethernet.usb

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random

class EcmDescriptorsTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun cat(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(); parts.forEach { o.write(it) }; return o.toByteArray()
    }

    private val device = b(18, 1, 0x00, 0x02, 0, 0, 0, 0x40, 0xDA, 0x0B, 0x53, 0x81, 0x00, 0x31, 1, 2, 3, 2)

    private fun config(value: Int, numIf: Int, vararg body: ByteArray): ByteArray {
        val rest = cat(*body)
        val total = 9 + rest.size
        return cat(b(9, 2, total and 0xFF, total shr 8, numIf, value, 0, 0xA0, 50), rest)
    }

    private val cfg1 = config(
        1, 1,
        b(9, 4, 0, 0, 3, 0xFF, 0xFF, 0, 0),
        b(7, 5, 0x81, 2, 0, 2, 0), b(7, 5, 0x02, 2, 0, 2, 0), b(7, 5, 0x83, 3, 2, 0, 8),
    )

    private fun cfg2(iad: Boolean, mss: Int = 1514) = config(
        2, 2,
        if (iad) b(8, 0x0B, 0, 2, 2, 6, 0, 0) else ByteArray(0),
        b(9, 4, 0, 0, 1, 2, 6, 0, 4),
        b(5, 0x24, 0, 0x10, 1),
        b(5, 0x24, 6, 0, 1),
        b(13, 0x24, 0x0F, 4, 0, 0, 0, 0, mss and 0xFF, mss shr 8, 0, 0, 0),
        b(7, 5, 0x83, 3, 0x10, 0, 16),
        b(9, 4, 1, 0, 0, 0x0A, 0, 0, 0),
        b(9, 4, 1, 1, 2, 0x0A, 0, 0, 0),
        b(7, 5, 0x81, 2, 0, 2, 0), b(7, 5, 0x02, 2, 0, 2, 0),
    )

    private fun check(raw: ByteArray) {
        val e = EcmDescriptors.parseEcm(raw)!!
        assertEquals(2, e.configValue)
        assertEquals(1, e.configIndex)
        assertEquals(0, e.controlInterface)
        assertEquals(1, e.dataInterface)
        assertEquals(1, e.dataAlt)
        assertEquals(0x81, e.bulkIn.address)
        assertEquals(0x02, e.bulkOut.address)
        assertEquals(512, e.bulkIn.maxPacket)
        assertEquals(0x83, e.notifyEp!!.address)
        assertEquals(4, e.macStringIndex)
        assertEquals(1514, e.maxSegmentSize)
    }

    @Test fun findsEcmConfigWithoutIad() = check(cat(device, cfg1, cfg2(false)))
    @Test fun findsEcmConfigWithIad() = check(cat(device, cfg1, cfg2(true)))

    @Test fun ecmFirstThenVendor() {
        val e = EcmDescriptors.parseEcm(cat(device, cfg2(false), cfg1))!!
        assertEquals(0, e.configIndex)
        assertEquals(2, e.configValue)
    }

    @Test fun vendorOnlyIsNull() = assertNull(EcmDescriptors.parseEcm(cat(device, cfg1)))

    @Test fun badMssFallsBackTo1514() {
        assertEquals(1514, EcmDescriptors.parseEcm(cat(device, cfg2(false, 0)))!!.maxSegmentSize)
    }

    @Test fun garbageAndTruncationNeverThrow() {
        assertNull(EcmDescriptors.parseEcm(ByteArray(0)))
        assertNull(EcmDescriptors.parseEcm(ByteArray(64)))
        assertNull(EcmDescriptors.parseEcm(ByteArray(64) { 0xFF.toByte() }))
        val full = cat(device, cfg1, cfg2(true))
        for (n in 0..full.size) EcmDescriptors.parseEcm(full.copyOf(n))
        // Truncado no meio do endpoint bulk OUT: sem par bulk completo, não há ECM utilizável.
        assertNull(EcmDescriptors.parseEcm(full.copyOf(full.size - 3)))
        val r = Random(42)
        repeat(500) {
            val g = ByteArray(r.nextInt(200)); r.nextBytes(g)
            EcmDescriptors.parseEcm(g)
        }
    }

    @Test fun macDecodingFromString() {
        val hex = "00E04C680001"
        val d = cat(b(2 + 24, 3), hex.toByteArray(Charsets.UTF_16LE))
        assertArrayEquals(b(0x00, 0xE0, 0x4C, 0x68, 0x00, 0x01), EcmDescriptors.decodeMacString(d))
        // buffer maior que o descritor (lixo depois do bLength)
        assertNotNull(EcmDescriptors.decodeMacString(d.copyOf(255), 255))
        assertArrayEquals(b(0x00, 0xE0, 0x4C, 0x68, 0x00, 0x01), EcmDescriptors.macFromHex("00e04c680001"))
    }

    @Test fun invalidMacs() {
        assertNull(EcmDescriptors.macFromHex("00E04C68000"))
        assertNull(EcmDescriptors.macFromHex("00E04C68000G"))
        assertNull(EcmDescriptors.macFromHex("000000000000"))
        assertNull(EcmDescriptors.macFromHex("01E04C680001")) // multicast
        assertNull(EcmDescriptors.decodeMacString(b(4, 3, 0x30, 0)))
        assertNull(EcmDescriptors.decodeMacString(b(26, 4) + ByteArray(24))) // não é string
        assertNull(EcmDescriptors.decodeMacString(ByteArray(0)))
    }

    @Test fun fallbackMacIsLocalUnicast() {
        val m = EcmDescriptors.fallbackMac("SERIE-TESTE-01")
        assertEquals(6, m.size)
        assertEquals(0x02, m[0].toInt() and 0x03)
        assertArrayEquals(m, EcmDescriptors.fallbackMac("SERIE-TESTE-01"))
    }
}
