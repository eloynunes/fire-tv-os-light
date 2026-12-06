package com.firetvoslight.ethernet.usb

import org.junit.Assert.assertEquals
import org.junit.Test

class CdcNotificationParserTest {
    private val ev = ArrayList<String>()
    private val p = CdcNotificationParser(object : CdcNotificationParser.Sink {
        override fun onConnection(up: Boolean) { ev += "conn:$up" }
        override fun onSpeed(downBps: Long, upBps: Long) { ev += "speed:$downBps/$upBps" }
    })

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun conn(up: Boolean) = b(0xA1, 0x00, if (up) 1 else 0, 0, 1, 0, 0, 0)
    private fun speedHdr() = b(0xA1, 0x2A, 0, 0, 1, 0, 8, 0)
    private fun le32(v: Long) = b((v and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), ((v shr 16) and 0xFF).toInt(), ((v shr 24) and 0xFF).toInt())
    private fun speed(d: Long, u: Long) = speedHdr() + le32(d) + le32(u)
    private fun feed(x: ByteArray) = p.feed(x, x.size)

    @Test fun connectionUpAndDown() {
        feed(conn(true)); feed(conn(false))
        assertEquals(listOf("conn:true", "conn:false"), ev)
    }

    @Test fun speedAlone() {
        feed(speed(1_000_000_000L, 1_000_000_000L))
        assertEquals(listOf("speed:1000000000/1000000000"), ev)
    }

    @Test fun speedUnsigned32() {
        feed(speed(0xFFFFFFFFL, 100_000_000L))
        assertEquals(listOf("speed:4294967295/100000000"), ev)
    }

    @Test fun combinedInOneBuffer() {
        feed(conn(true) + speed(100_000_000L, 100_000_000L))
        assertEquals(listOf("conn:true", "speed:100000000/100000000"), ev)
    }

    @Test fun connectionThenSpeedSplitAcrossTransfers() {
        val s = speed(1000L, 2000L)
        feed(conn(true) + s.copyOfRange(0, 8))   // 16 bytes: NC + cabeçalho
        assertEquals(listOf("conn:true"), ev)
        feed(s.copyOfRange(8, 16))
        assertEquals(listOf("conn:true", "speed:1000/2000"), ev)
    }

    @Test fun truncatedProducesNothing() {
        feed(conn(true).copyOf(5))
        feed(speedHdr())
        assertEquals(emptyList<String>(), ev)
        p.reset(); feed(conn(false))
        assertEquals(listOf("conn:false"), ev)
    }

    @Test fun garbageResyncs() {
        feed(b(0x55, 0x66) + conn(true))
        assertEquals(listOf("conn:true"), ev)
    }

    @Test fun unknownNotificationSkipped() {
        feed(b(0xA1, 0x01, 0, 0, 1, 0, 0, 0) + conn(false))
        assertEquals(listOf("conn:false"), ev)
    }
}
