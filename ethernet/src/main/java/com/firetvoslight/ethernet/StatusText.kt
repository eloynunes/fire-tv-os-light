package com.firetvoslight.ethernet

import com.firetvoslight.ethernet.CableState.Phase

/** Textos de status em português, usados pela tela e pelo resumo lido pelo TV Light. */
object StatusText {
    /** Frase principal e se é um estado "bom". */
    fun headline(s: CableState.Snapshot): Pair<String, Boolean> = when (s.phase) {
        Phase.ONLINE -> "Conectado pelo cabo" to true
        Phase.NO_ADAPTER -> "Adaptador não encontrado · usando Wi‑Fi" to false
        Phase.NEEDS_PERMISSION -> "Falta autorizar o adaptador · usando Wi‑Fi" to false
        Phase.STARTING -> "Preparando o adaptador…" to true
        Phase.CABLE_UNPLUGGED -> "Cabo de rede desconectado · usando Wi‑Fi" to false
        Phase.ADDRESSING -> "Cabo conectado · obtendo endereço…" to true
        Phase.GATEWAY_DOWN -> "Roteador sem resposta pelo cabo · usando Wi‑Fi" to false
        Phase.RETRYING -> "Reconectando o adaptador · usando Wi‑Fi" to false
    }

    fun details(s: CableState.Snapshot): List<String> = buildList {
        s.adapter?.let { add("Adaptador: $it") }
        if (s.linkMbps > 0) add("Velocidade do cabo: ${s.linkMbps} Mb/s")
        s.ipv4?.let { add("Endereço IPv4: $it") }
        s.ipv6?.let { add("Endereço IPv6: $it") }
        s.gateway?.let { add("Roteador: $it") }
        if (s.phase == Phase.ONLINE && (s.rxBytes > 0 || s.txBytes > 0)) {
            add("Recebido: ${mb(s.rxBytes)} · Enviado: ${mb(s.txBytes)}")
        }
        s.detail?.let { add(it) }
    }

    private fun mb(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "%.0f MB".format(b / 1e6)
}
