package com.firetvoslight.ethernet.net

// Helpers de bytes/checksum. Sem alocação nos caminhos quentes.

internal const val ETH_HDR = 14
internal const val MIN_FRAME = 60
internal const val TX_MAX = 2048
internal const val ET_IP4 = 0x0800
internal const val ET_ARP = 0x0806
internal const val ET_IP6 = 0x86DD
internal const val NEVER = Long.MIN_VALUE / 4

internal val BCAST_MAC = byteArrayOf(-1, -1, -1, -1, -1, -1)
internal val ZERO6 = ByteArray(6)
internal val ZERO4 = ByteArray(4)
internal val ZERO16 = ByteArray(16)

internal object Pk {
    fun u8(b: ByteArray, o: Int): Int = b[o].toInt() and 0xff
    fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
    fun i32(b: ByteArray, o: Int): Int = (u16(b, o) shl 16) or u16(b, o + 2)
    fun u32(b: ByteArray, o: Int): Long = i32(b, o).toLong() and 0xffffffffL
    fun p16(b: ByteArray, o: Int, v: Int) { b[o] = (v ushr 8).toByte(); b[o + 1] = v.toByte() }
    fun p32(b: ByteArray, o: Int, v: Int) { p16(b, o, v ushr 16); p16(b, o + 2, v) }

    fun eq(a: ByteArray, ao: Int, b: ByteArray, bo: Int, n: Int): Boolean {
        for (i in 0 until n) if (a[ao + i] != b[bo + i]) return false
        return true
    }
    fun isZero(a: ByteArray, o: Int, n: Int): Boolean {
        for (i in 0 until n) if (a[o + i].toInt() != 0) return false
        return true
    }
    fun copy(a: ByteArray, o: Int, n: Int): ByteArray = a.copyOfRange(o, o + n)

    /** Soma de palavras de 16 bits (sem complemento). */
    fun sum(b: ByteArray, off: Int, len: Int, seed: Long = 0L): Long {
        var s = seed
        var i = off
        val end = off + len
        while (i + 1 < end) {
            s += ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)
            i += 2
        }
        if (i < end) s += (b[i].toInt() and 0xff) shl 8
        return s
    }
    fun fold(s: Long): Int {
        var x = s
        while ((x ushr 16) != 0L) x = (x and 0xffff) + (x ushr 16)
        return x.toInt()
    }
    /** Checksum de Internet (complemento de 1 da soma). Dá 0 ao verificar dados válidos que incluem o checksum. */
    fun checksum(b: ByteArray, off: Int, len: Int, seed: Long = 0L): Int =
        fold(sum(b, off, len, seed)).inv() and 0xffff

    /** Soma UDP/IPv4 sobre o segmento UDP (campo checksum incluído como está). 0 = válido. */
    fun udp4Sum(b: ByteArray, ip: Int, udp: Int, udpLen: Int): Int =
        checksum(b, udp, udpLen, sum(b, ip + 12, 8) + 17 + udpLen)

    /** Calcula o checksum UDP a gravar (campo deve estar zerado); 0 vira 0xffff. */
    fun udp4Compute(b: ByteArray, ip: Int, udp: Int, udpLen: Int): Int {
        val c = udp4Sum(b, ip, udp, udpLen)
        return if (c == 0) 0xffff else c
    }

    /** Checksum ICMPv6 com pseudo-cabeçalho (src/dst do cabeçalho IPv6 em [ip]). */
    fun icmp6Sum(b: ByteArray, ip: Int, icmp: Int, len: Int): Int =
        checksum(b, icmp, len, sum(b, ip + 8, 32) + len + 58)

    /** Cabeçalho IPv4 de 20 bytes sem opções, com checksum correto. */
    fun ip4Header(b: ByteArray, o: Int, total: Int, id: Int, proto: Int, src: ByteArray, dst: ByteArray) {
        b[o] = 0x45; b[o + 1] = 0
        p16(b, o + 2, total); p16(b, o + 4, id); p16(b, o + 6, 0)
        b[o + 8] = 64; b[o + 9] = proto.toByte(); p16(b, o + 10, 0)
        System.arraycopy(src, 0, b, o + 12, 4)
        System.arraycopy(dst, 0, b, o + 16, 4)
        p16(b, o + 10, checksum(b, o, 20))
    }

    fun isMulticastMac(b: ByteArray, o: Int): Boolean = (b[o].toInt() and 1) != 0
}
