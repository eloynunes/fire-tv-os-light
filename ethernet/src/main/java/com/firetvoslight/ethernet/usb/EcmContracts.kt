package com.firetvoslight.ethernet.usb

/** Estado do cabo informado pelo próprio adaptador (notificação CDC NETWORK_CONNECTION / SPEED_CHANGE). */
fun interface LinkListener {
    fun onLink(up: Boolean, downBps: Long, upBps: Long)
}

/** Quadro Ethernet recebido. [buf] é reutilizado depois do retorno: copiar se precisar guardar. */
fun interface FrameListener {
    fun onFrame(buf: ByteArray, off: Int, len: Int)
}

/** Resultado da abertura do adaptador. */
data class EcmInfo(
    val mac: ByteArray,          // 6 bytes, do iMACAddress do descritor funcional Ethernet
    val maxSegmentSize: Int,     // wMaxSegmentSize (normalmente 1514)
    val configuration: Int,      // bConfigurationValue em uso (2 no RTL8153)
    val deviceName: String,      // /dev/bus/usb/001/002
    val product: String,         // "USB 10/100/1000 LAN"
    val hasNotifications: Boolean,
)

data class EcmStats(
    val rxFrames: Long, val txFrames: Long,
    val rxBytes: Long, val txBytes: Long,
    val rxErrors: Long, val txErrors: Long, val txDropped: Long,
)

/**
 * Driver do adaptador em modo CDC-ECM. Implementação em [EcmDevice].
 *
 * Fluxo: open() → run(...) bloqueia na "thread USB" até close() ou erro fatal (adaptador removido).
 * send() pode ser chamado de qualquer thread a qualquer momento depois de open().
 */
interface EcmDeviceApi {
    fun open(): EcmInfo

    /**
     * Laço da thread USB. Recebe quadros, notificações de link, completa envios.
     * Chama [onTick] quando não há atividade, no máximo a cada [tickMs] ms.
     * Retorna normalmente após close(); lança IOException se o adaptador sumir.
     */
    fun run(frames: FrameListener, link: LinkListener, tickMs: () -> Long, onTick: () -> Unit)

    fun send(frame: ByteArray, off: Int, len: Int): Boolean

    fun stats(): EcmStats

    /** Seguro de qualquer thread e idempotente. Desbloqueia run(). */
    fun close()
}
