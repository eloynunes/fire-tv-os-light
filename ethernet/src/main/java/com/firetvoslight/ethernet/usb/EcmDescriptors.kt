package com.firetvoslight.ethernet.usb

/**
 * Parser puro (sem tipos Android) dos descritores brutos devolvidos por
 * UsbDeviceConnection.getRawDescriptors(): descritor de dispositivo + todas as configurações.
 */
object EcmDescriptors {
    class Ep(val address: Int, val attributes: Int, val maxPacket: Int, val interval: Int) {
        val isIn: Boolean get() = address and 0x80 != 0
        val type: Int get() = attributes and 3          // 2 = bulk, 3 = interrupt
        override fun toString() = "Ep(0x%02x type=%d mps=%d)".format(address, type, maxPacket)
    }

    class EcmConfig(
        val configValue: Int,        // bConfigurationValue
        val configIndex: Int,        // posição entre as configurações (índice de UsbDevice.getConfiguration)
        val controlInterface: Int,
        val notifyEp: Ep?,
        val dataInterface: Int,
        val dataAlt: Int,
        val bulkIn: Ep,
        val bulkOut: Ep,
        val macStringIndex: Int,
        val maxSegmentSize: Int,
    )

    private class IfAlt(val number: Int, val alt: Int, val cls: Int, val sub: Int) {
        val eps = ArrayList<Ep>()
        var macIdx = -1
        var mss = 0
        var unionSub = -1
        fun bulk(inDir: Boolean) = eps.firstOrNull { it.type == 2 && it.isIn == inDir }
    }

    private class Cfg(val value: Int, val index: Int) { val ifs = ArrayList<IfAlt>() }

    /** Procura, pela estrutura, a primeira configuração CDC-ECM utilizável. Nunca lança; null se não achar. */
    fun parseEcm(raw: ByteArray): EcmConfig? = try { parse(raw) } catch (_: RuntimeException) { null }

    private fun parse(raw: ByteArray): EcmConfig? {
        fun u8(i: Int) = raw[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        val cfgs = ArrayList<Cfg>()
        var cur: Cfg? = null
        var curIf: IfAlt? = null
        var idx = -1
        var p = 0
        while (p + 2 <= raw.size) {
            val len = u8(p)
            val type = u8(p + 1)
            if (len < 2 || p + len > raw.size) break
            when (type) {
                0x02 -> if (len >= 9) { idx++; cur = Cfg(u8(p + 5), idx).also { cfgs += it }; curIf = null }
                0x04 -> if (len >= 9 && cur != null) {
                    curIf = IfAlt(u8(p + 2), u8(p + 3), u8(p + 5), u8(p + 6)).also { cur.ifs += it }
                }
                0x05 -> if (len >= 7 && curIf != null) curIf.eps += Ep(u8(p + 2), u8(p + 3), u16(p + 4), u8(p + 6))
                0x24 -> if (curIf != null && len >= 3) {
                    val sub = u8(p + 2)
                    if (sub == 0x0F && len >= 13) { curIf.macIdx = u8(p + 3); curIf.mss = u16(p + 8) }
                    else if (sub == 0x06 && len >= 5) curIf.unionSub = u8(p + 4)
                }
            }
            p += len
        }
        for (cfg in cfgs) {
            val ctrls = cfg.ifs.filter { it.cls == 2 && it.sub == 6 }
            val ctrl = ctrls.firstOrNull { it.macIdx >= 0 } ?: ctrls.firstOrNull() ?: continue
            fun usable(i: IfAlt) = i.bulk(true) != null && i.bulk(false) != null
            var data = if (ctrl.unionSub >= 0) cfg.ifs.firstOrNull { it.number == ctrl.unionSub && usable(it) } else null
            if (data == null) data = cfg.ifs.firstOrNull { it.cls == 0x0A && usable(it) }
            if (data == null) continue
            val notify = ctrl.eps.firstOrNull { it.type == 3 && it.isIn }
            val mss = if (ctrl.mss in 64..16000) ctrl.mss else 1514
            return EcmConfig(
                cfg.value, cfg.index, ctrl.number, notify, data.number, data.alt,
                data.bulk(true)!!, data.bulk(false)!!, ctrl.macIdx, mss,
            )
        }
        return null
    }

    /** "00E04C680001" -> 6 bytes. Rejeita tamanho/dígitos inválidos, tudo-zero e multicast. */
    fun macFromHex(s: String): ByteArray? {
        val t = s.trim()
        if (t.length != 12) return null
        val out = ByteArray(6)
        for (i in 0 until 6) {
            val hi = Character.digit(t[2 * i], 16)
            val lo = Character.digit(t[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        if (out.all { it.toInt() == 0 }) return null
        if (out[0].toInt() and 0x01 != 0) return null
        return out
    }

    /** Descritor de string USB (len, 3, UTF-16LE...) com os 12 dígitos hex do MAC. */
    fun decodeMacString(desc: ByteArray, n: Int = desc.size): ByteArray? {
        val size = minOf(n, desc.size)
        if (size < 2 + 24) return null
        if ((desc[1].toInt() and 0xFF) != 3) return null
        val declared = desc[0].toInt() and 0xFF
        val end = minOf(size, declared)
        if (end < 2 + 24) return null
        val s = String(desc, 2, end - 2, Charsets.UTF_16LE)
        return macFromHex(s)
    }

    /** MAC localmente administrado (bit 0x02 ligado, 0x01 desligado) derivado de um texto. */
    fun fallbackMac(seed: String): ByteArray {
        var h = 0xcbf29ce484222325uL.toLong()
        for (c in seed) { h = (h xor c.code.toLong()) * 0x100000001b3L }
        val out = ByteArray(6) { ((h ushr (8 * it)) and 0xFF).toByte() }
        out[0] = ((out[0].toInt() or 0x02) and 0xFE).toByte()
        return out
    }
}

/** Interpreta notificações CDC (classe, bmRequestType 0xA1). Aceita notificações divididas entre transferências. */
class CdcNotificationParser(private val sink: Sink) {
    interface Sink {
        fun onConnection(up: Boolean)
        fun onSpeed(downBps: Long, upBps: Long)
    }

    private val pend = ByteArray(64)
    private var n = 0

    fun reset() { n = 0 }

    fun feed(b: ByteArray, len: Int) {
        val l = minOf(len, b.size)
        if (l <= 0) return
        if (l > pend.size - n) n = 0
        System.arraycopy(b, 0, pend, n, minOf(l, pend.size))
        n += minOf(l, pend.size)
        while (n >= 8) {
            if ((pend[0].toInt() and 0xFF) != 0xA1) { drop(1); continue }   // ressincroniza
            val code = pend[1].toInt() and 0xFF
            val wValue = u16(2)
            val wLength = u16(6)
            val total = 8 + wLength
            if (total > pend.size) { drop(8); continue }
            if (n < total) break
            when (code) {
                0x00 -> sink.onConnection(wValue != 0)
                0x2A -> if (wLength >= 8) sink.onSpeed(u32(8), u32(12))
            }
            drop(total)
        }
    }

    private fun drop(k: Int) {
        System.arraycopy(pend, k, pend, 0, n - k)
        n -= k
    }

    private fun u16(i: Int) = (pend[i].toInt() and 0xFF) or ((pend[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(i: Int) = (u16(i).toLong()) or (u16(i + 2).toLong() shl 16)
}
