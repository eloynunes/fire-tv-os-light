package com.firetvoslight.ethernet.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Driver CDC-ECM em userspace (USB Host API).
 *
 * Threads: open()/close() de qualquer thread; run() ocupa a "thread USB" (único consumidor de
 * requestWait); send() é seguro de qualquer thread (só enfileira, nunca bloqueia).
 *
 * ZLP: ECM exige pacote curto para terminar a transferência. Se o tamanho do quadro (após o
 * padding a 60) for múltiplo do maxPacket do bulk OUT, enfileiramos logo em seguida um
 * UsbRequest de comprimento zero (em vez de acrescentar um byte, que alteraria o quadro).
 */
class EcmDevice(
    private val usb: UsbManager,
    val device: UsbDevice,
    private val log: (String) -> Unit = {},
) : EcmDeviceApi {

    private class Slot(val kind: Int, val req: UsbRequest, val buf: ByteBuffer)

    private companion object {
        const val K_IN = 0
        const val K_INT = 1
        const val K_OUT = 2
        const val CTRL_TIMEOUT = 1000
        const val RX_REQUESTS = 32
        const val TX_SLOTS = 32
        const val TX_BUF = 2048
        const val MIN_FRAME = 60
        const val LINK_ASSUME_MS = 3000L
        const val FILTER = 0x0E // DIRECTED | BROADCAST | ALL_MULTICAST
    }

    @Volatile private var conn: UsbDeviceConnection? = null
    private var ctrlIf: UsbInterface? = null
    private var dataIf: UsbInterface? = null
    private var dataAltZero: UsbInterface? = null
    private var inEp: UsbEndpoint? = null
    private var outEp: UsbEndpoint? = null
    private var intEp: UsbEndpoint? = null
    private var ctrlNum = 0
    private var dataNum = 0
    private var mss = 1514
    private var outMps = 512
    private var inMps = 512
    @Volatile private var openNanos = 0L

    private val closing = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val runStarted = AtomicBoolean(false)
    private val runDone = CountDownLatch(1)

    private val txLock = Any()
    private val txFree = ArrayDeque<Slot>()
    private val txAll = ArrayList<Slot>()
    private val rxAll = ArrayList<Slot>()

    private val rxFrames = AtomicLong(); private val txFrames = AtomicLong()
    private val rxBytes = AtomicLong(); private val txBytes = AtomicLong()
    private val rxErrors = AtomicLong(); private val txErrors = AtomicLong(); private val txDropped = AtomicLong()

    // ------------------------------------------------------------------ open

    override fun open(): EcmInfo {
        if (!usb.hasPermission(device)) throw IOException("Sem permissão USB para ${device.deviceName}")
        val c = usb.openDevice(device) ?: throw IOException("openDevice falhou para ${device.deviceName}")
        conn = c
        try {
            return bringUp(c)
        } catch (e: Exception) {
            log("open falhou: ${e.message}; fechando")
            closing.set(true)
            try { releaseRequests() } catch (_: Exception) {}
            try { c.close() } catch (_: Exception) {}
            conn = null
            throw if (e is IOException) e else IOException("Falha ao abrir ECM: ${e.message}", e)
        }
    }

    private fun bringUp(c: UsbDeviceConnection): EcmInfo {
        val raw = c.rawDescriptors ?: throw IOException("getRawDescriptors devolveu null")
        val ecm = EcmDescriptors.parseEcm(raw)
            ?: throw IOException("Nenhuma configuração CDC-ECM nos descritores (${raw.size} bytes)")
        log("ECM: config=${ecm.configValue} (idx ${ecm.configIndex}) ctrl=${ecm.controlInterface} " +
            "data=${ecm.dataInterface}/alt${ecm.dataAlt} in=${ecm.bulkIn} out=${ecm.bulkOut} " +
            "notify=${ecm.notifyEp} macStr=${ecm.macStringIndex} mss=${ecm.maxSegmentSize}")

        // Configuração ativa
        val one = ByteArray(1)
        val r = c.controlTransfer(0x80, 0x08, 0, 0, one, 1, CTRL_TIMEOUT)
        val active = if (r == 1) one[0].toInt() and 0xFF else -1
        log("configuração ativa=$active")

        var cfg = (0 until device.configurationCount).map { device.getConfiguration(it) }
            .firstOrNull { it.id == ecm.configValue }
            ?: device.getConfiguration(ecm.configIndex)
        if (active != ecm.configValue) {
            log("setConfiguration(${ecm.configValue})")
            if (!c.setConfiguration(cfg)) throw IOException("setConfiguration(${ecm.configValue}) falhou")
        }

        // Re-lê interfaces do objeto UsbConfiguration
        var ctrl: UsbInterface? = null
        var data: UsbInterface? = null
        var data0: UsbInterface? = null
        for (i in 0 until cfg.interfaceCount) {
            val itf = cfg.getInterface(i)
            if (itf.id == ecm.controlInterface && ctrl == null) ctrl = itf
            if (itf.id == ecm.dataInterface) {
                if (itf.alternateSetting == ecm.dataAlt) data = itf
                if (itf.alternateSetting == 0) data0 = itf
            }
        }
        ctrl ?: throw IOException("Interface de controle ${ecm.controlInterface} ausente em UsbConfiguration")
        data ?: throw IOException("Interface de dados ${ecm.dataInterface}/alt${ecm.dataAlt} ausente em UsbConfiguration")
        ctrlIf = ctrl; dataIf = data; dataAltZero = data0
        ctrlNum = ecm.controlInterface; dataNum = ecm.dataInterface
        mss = ecm.maxSegmentSize

        for (i in 0 until data.endpointCount) {
            val e = data.getEndpoint(i)
            if (e.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (e.direction == UsbConstants.USB_DIR_IN) inEp = e else outEp = e
            }
        }
        for (i in 0 until ctrl.endpointCount) {
            val e = ctrl.getEndpoint(i)
            if (e.type == UsbConstants.USB_ENDPOINT_XFER_INT && e.direction == UsbConstants.USB_DIR_IN) intEp = e
        }
        val ein = inEp ?: throw IOException("bulk IN ausente na interface de dados")
        val eout = outEp ?: throw IOException("bulk OUT ausente na interface de dados")
        inMps = ein.maxPacketSize.coerceAtLeast(64)
        outMps = eout.maxPacketSize.coerceAtLeast(64)

        claim(c, ctrl, "controle")
        claim(c, data, "dados")
        if (!c.setInterface(data)) throw IOException("setInterface(${ecm.dataInterface}, alt ${ecm.dataAlt}) falhou")

        val mac = readMac(c, ecm.macStringIndex)

        val fr = c.controlTransfer(0x21, 0x43, FILTER, ctrlNum, null, 0, CTRL_TIMEOUT)
        if (fr < 0) log("SET_ETHERNET_PACKET_FILTER ignorado (STALL/erro $fr)") else log("packet filter=0x%02x".format(FILTER))

        // Pool de TX
        for (i in 0 until TX_SLOTS) {
            val rq = UsbRequest()
            if (!rq.initialize(c, eout)) throw IOException("UsbRequest.initialize(OUT) falhou")
            val s = Slot(K_OUT, rq, ByteBuffer.allocateDirect(TX_BUF))
            rq.clientData = s
            txAll += s; txFree.add(s)
        }
        openNanos = System.nanoTime()
        return EcmInfo(
            mac = mac, maxSegmentSize = mss, configuration = ecm.configValue,
            deviceName = device.deviceName, product = device.productName ?: "USB Ethernet",
            hasNotifications = intEp != null,
        )
    }

    private fun claim(c: UsbDeviceConnection, itf: UsbInterface, what: String) {
        // Logo após setConfiguration o kernel ainda está registrando as interfaces novas (~0,2–1 s):
        // tentar de novo por até 2 s antes de concluir que há driver do kernel ligado.
        val deadline = android.os.SystemClock.elapsedRealtime() + 2000
        var tries = 0
        while (true) {
            tries++
            if (c.claimInterface(itf, false)) {
                if (tries > 1) log("interface de $what (${itf.id}) liberada após $tries tentativas")
                return
            }
            if (android.os.SystemClock.elapsedRealtime() >= deadline) break
            Thread.sleep(100)
        }
        log("ATENÇÃO: interface de $what (${itf.id}) ocupada; forçando e desligando o driver do kernel.")
        if (!c.claimInterface(itf, true)) throw IOException("claimInterface($what ${itf.id}) falhou mesmo forçando")
    }

    private fun readMac(c: UsbDeviceConnection, strIdx: Int): ByteArray {
        if (strIdx > 0) {
            try {
                val buf = ByteArray(255)
                var lang = 0x0409
                val n0 = c.controlTransfer(0x80, 0x06, 0x0300, 0, buf, buf.size, CTRL_TIMEOUT)
                if (n0 >= 4) lang = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
                val n = c.controlTransfer(0x80, 0x06, 0x0300 or strIdx, lang, buf, buf.size, CTRL_TIMEOUT)
                if (n > 2) {
                    val m = EcmDescriptors.decodeMacString(buf, n)
                    if (m != null) { log("MAC do descritor: ${fmt(m)}"); return m }
                    log("string de MAC inválida ($n bytes)")
                } else log("leitura da string de MAC falhou ($n)")
            } catch (e: Exception) { log("erro lendo MAC: ${e.message}") }
        } else log("descritor ECM sem iMACAddress")
        val seed = try { c.serial } catch (_: Exception) { null } ?: device.deviceName
        val m = EcmDescriptors.fallbackMac("${device.vendorId}:${device.productId}:$seed")
        log("MAC de fallback (local, derivado do serial): ${fmt(m)}")
        return m
    }

    private fun fmt(m: ByteArray) = m.joinToString(":") { "%02x".format(it) }

    // ------------------------------------------------------------------- run

    // Estado de link: só a thread USB mexe.
    private var linkUp = false
    private var linkKnown = false
    private var downBps = 0L
    private var upBps = 0L

    override fun run(frames: FrameListener, link: LinkListener, tickMs: () -> Long, onTick: () -> Unit) {
        val c = conn ?: throw IllegalStateException("open() não foi chamado")
        val ein = inEp!!
        if (closing.get()) return
        runStarted.set(true)
        try {
            val cap = (maxOf(mss, 1536) + inMps - 1) / inMps * inMps
            val rx = ByteArray(cap)
            for (i in 0 until RX_REQUESTS) {
                val s = newSlot(c, K_IN, ein, cap)
                rxAll += s
                if (!s.req.queue(s.buf)) throw IOException("queue(IN) falhou")
            }
            val ie = intEp
            if (ie != null) {
                val s = newSlot(c, K_INT, ie, 16)
                rxAll += s
                if (!s.req.queue(s.buf)) throw IOException("queue(INT) falhou")
            }
            val note = ByteArray(16)
            val parser = CdcNotificationParser(object : CdcNotificationParser.Sink {
                override fun onConnection(up: Boolean) {
                    linkUp = up; linkKnown = true
                    log("NETWORK_CONNECTION up=$up")
                    link.onLink(up, downBps, upBps)
                }
                override fun onSpeed(downBps: Long, upBps: Long) {
                    this@EcmDevice.downBps = downBps; this@EcmDevice.upBps = upBps
                    log("CONNECTION_SPEED_CHANGE down=$downBps up=$upBps")
                    if (linkKnown) link.onLink(linkUp, downBps, upBps)
                }
            })

            var lastTick = System.nanoTime()
            var zeroRun = 0
            while (!closing.get()) {
                val now = System.nanoTime()
                val tick = tickMs().coerceIn(50L, 30000L)
                var wait = tick - (now - lastTick) / 1_000_000
                if (!linkKnown) {
                    val sinceOpen = (now - openNanos) / 1_000_000
                    wait = minOf(wait, if (intEp == null) 0L else LINK_ASSUME_MS - sinceOpen)
                }
                wait = wait.coerceIn(10L, 30000L)

                var req: UsbRequest? = null
                try {
                    req = c.requestWait(wait)
                } catch (_: TimeoutException) {
                    // sem atividade
                } catch (e: Exception) {
                    if (closing.get()) break
                    throw IOException("requestWait falhou: adaptador removido? ${e.message}", e)
                }
                if (closing.get()) break

                if (req != null) {
                    val s = req.clientData as? Slot
                    when (s?.kind) {
                        K_IN -> {
                            val pos = s.buf.position()
                            if (pos in 1..rx.size) {
                                s.buf.flip(); s.buf.get(rx, 0, pos)
                                rxFrames.incrementAndGet(); rxBytes.addAndGet(pos.toLong())
                                zeroRun = 0
                                frames.onFrame(rx, 0, pos)
                            } else if (pos == 0) {
                                if (++zeroRun > 2000) throw IOException("transferências IN falhando em sequência (adaptador removido?)")
                            } else rxErrors.incrementAndGet()
                            s.buf.clear()
                            if (!s.req.queue(s.buf)) {
                                if (closing.get()) break
                                throw IOException("re-queue(IN) falhou")
                            }
                        }
                        K_INT -> {
                            val pos = s.buf.position()
                            if (pos in 1..note.size) {
                                s.buf.flip(); s.buf.get(note, 0, pos)
                                parser.feed(note, pos)
                            }
                            s.buf.clear()
                            if (!s.req.queue(s.buf)) {
                                if (closing.get()) break
                                throw IOException("re-queue(INT) falhou")
                            }
                        }
                        K_OUT -> synchronized(txLock) { txFree.add(s) }
                        else -> log("requisição desconhecida ignorada")
                    }
                } else if (closing.get()) break

                val t = System.nanoTime()
                // Sem notificação: assume link ativo (alguns ECM nunca enviam NETWORK_CONNECTION).
                if (!linkKnown && (intEp == null || (t - openNanos) / 1_000_000 >= LINK_ASSUME_MS)) {
                    linkKnown = true; linkUp = true
                    log("sem notificação de link; assumindo link ativo")
                    link.onLink(true, 0L, 0L)
                }
                if ((t - lastTick) / 1_000_000 >= tick) { lastTick = t; onTick() }
            }
        } finally {
            runDone.countDown()
            releaseRequests()
        }
    }

    private fun newSlot(c: UsbDeviceConnection, kind: Int, ep: UsbEndpoint, size: Int): Slot {
        val rq = UsbRequest()
        if (!rq.initialize(c, ep)) throw IOException("UsbRequest.initialize falhou (ep 0x%02x)".format(ep.address))
        val s = Slot(kind, rq, ByteBuffer.allocateDirect(size))
        rq.clientData = s
        return s
    }

    // ------------------------------------------------------------------ send

    override fun send(frame: ByteArray, off: Int, len: Int): Boolean {
        if (closing.get() || conn == null) return false
        if (len <= 0 || off < 0 || off + len > frame.size || len > TX_BUF) { txErrors.incrementAndGet(); return false }
        val total = maxOf(len, MIN_FRAME)
        val needZlp = total % outMps == 0
        synchronized(txLock) {
            if (txFree.size < (if (needZlp) 2 else 1)) { txDropped.incrementAndGet(); return false }
            val s = txFree.poll()!!
            val b = s.buf
            b.clear()
            b.put(frame, off, len)
            while (b.position() < total) b.put(0)
            b.flip()
            if (!s.req.queue(b)) {
                txFree.add(s); txErrors.incrementAndGet(); return false
            }
            if (needZlp) {
                val z = txFree.poll()!!
                z.buf.clear(); z.buf.limit(0)
                if (!z.req.queue(z.buf)) { txFree.add(z); txErrors.incrementAndGet() }
            }
        }
        txFrames.incrementAndGet(); txBytes.addAndGet(total.toLong())
        return true
    }

    override fun stats() = EcmStats(
        rxFrames.get(), txFrames.get(), rxBytes.get(), txBytes.get(),
        rxErrors.get(), txErrors.get(), txDropped.get(),
    )

    // ----------------------------------------------------------------- close

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        val c = conn ?: return
        try {
            synchronized(txLock) { txAll.forEach { try { it.req.cancel() } catch (_: Exception) {} } }
            rxAll.toList().forEach { try { it.req.cancel() } catch (_: Exception) {} }
            try { c.controlTransfer(0x21, 0x43, 0, ctrlNum, null, 0, 300) } catch (_: Exception) {}
            dataAltZero?.let { try { c.setInterface(it) } catch (_: Exception) {} }
            ctrlIf?.let { try { c.releaseInterface(it) } catch (_: Exception) {} }
            dataIf?.let { try { c.releaseInterface(it) } catch (_: Exception) {} }
            // Deixa run() sair antes de fechar a conexão.
            if (runStarted.get()) runDone.await(1500, TimeUnit.MILLISECONDS)
            if (!runStarted.get() || runDone.count == 0L) releaseRequests()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            try { c.close() } catch (_: Exception) {}
        }
    }

    private fun releaseRequests() {
        if (!released.compareAndSet(false, true)) return
        synchronized(txLock) { txAll.forEach { try { it.req.close() } catch (_: Exception) {} } }
        rxAll.toList().forEach { try { it.req.close() } catch (_: Exception) {} }
    }
}
