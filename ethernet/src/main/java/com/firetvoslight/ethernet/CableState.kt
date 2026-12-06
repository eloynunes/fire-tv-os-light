package com.firetvoslight.ethernet

import java.util.concurrent.CopyOnWriteArrayList

/** Estado público do cabo, lido pela tela de status. Só o CableService escreve. */
object CableState {
    enum class Phase {
        /** Nenhum adaptador conectado. */
        NO_ADAPTER,
        /** Adaptador presente, falta autorização (só acontece se a instalação não pré-autorizou). */
        NEEDS_PERMISSION,
        /** Abrindo o adaptador. */
        STARTING,
        /** Adaptador pronto, cabo de rede desconectado: o sistema usa o Wi‑Fi. */
        CABLE_UNPLUGGED,
        /** Cabo conectado, pedindo endereço ao roteador. */
        ADDRESSING,
        /** Tudo pelo cabo. */
        ONLINE,
        /** Cabo conectado mas o roteador não responde: usando Wi‑Fi enquanto tenta de novo. */
        GATEWAY_DOWN,
        /** Falha inesperada; tentando de novo sozinho. */
        RETRYING,
    }

    data class Snapshot(
        val phase: Phase = Phase.NO_ADAPTER,
        val ipv4: String? = null,
        val ipv6: String? = null,
        val gateway: String? = null,
        val linkMbps: Long = 0,
        val adapter: String? = null,
        val detail: String? = null,
        val rxBytes: Long = 0,
        val txBytes: Long = 0,
        val sinceMs: Long = 0,
    )

    @Volatile var current = Snapshot()
        private set

    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

    fun update(f: (Snapshot) -> Snapshot) {
        synchronized(this) { current = f(current) }
        val s = current
        listeners.forEach { it(s) }
    }

    fun addListener(l: (Snapshot) -> Unit) { listeners += l }
    fun removeListener(l: (Snapshot) -> Unit) { listeners -= l }
}
