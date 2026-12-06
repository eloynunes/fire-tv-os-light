package com.firetvoslight.ethernet

import com.firetvoslight.ethernet.CableState.Phase
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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

    /** Linha curta sob a frase principal. */
    fun subline(s: CableState.Snapshot): String = when (s.phase) {
        Phase.ONLINE -> if (s.linkMbps > 0) "Cabo a ${link(s.linkMbps)} · Wi‑Fi de reserva" else "Wi‑Fi de reserva"
        else -> s.detail ?: when (s.phase) {
            Phase.NO_ADAPTER -> "Ligue o adaptador USB de rede na TV"
            Phase.CABLE_UNPLUGGED -> "Ligue o cabo de rede no adaptador"
            else -> "Tenta de novo sozinho"
        }
    }

    /** Velocidade do cabo (negociada com o roteador): "1 Gb/s", "2,5 Gb/s", "100 Mb/s". */
    fun link(mbps: Long): String = when {
        mbps >= 1000 && mbps % 1000 == 0L -> "${mbps / 1000} Gb/s"
        mbps >= 1000 -> String.format(Locale.forLanguageTag("pt-BR"), "%.1f Gb/s", mbps / 1000.0)
        else -> "$mbps Mb/s"
    }

    /** Pares rótulo/valor da tela "Detalhes técnicos" (só o que existe agora). */
    fun detailRows(s: CableState.Snapshot): List<Pair<String, String>> = buildList {
        s.adapter?.let { add("Adaptador" to it) }
        if (s.linkMbps > 0) add("Velocidade do cabo" to link(s.linkMbps))
        s.ipv4?.let { add("Endereço IPv4" to it) }
        s.gateway?.let { add("Roteador" to it) }
        s.ipv6?.let { add("Endereço IPv6" to it) }
    }

    /** Linha inteira dos detalhes: total de dados que passaram pelo cabo (não é velocidade). */
    fun usage(s: CableState.Snapshot): String? =
        if (s.phase == Phase.ONLINE && (s.rxBytes > 0 || s.txBytes > 0)) "${mb(s.rxBytes)} baixados · ${mb(s.txBytes)} enviados" else null

    const val USAGE_LABEL = "Dados usados desde que o cabo conectou"

    /** Resumo em texto para o TV Light (provider). */
    fun details(s: CableState.Snapshot): List<String> = buildList {
        detailRows(s).forEach { (k, v) -> add("$k: $v") }
        usage(s)?.let { add("$USAGE_LABEL: $it") }
        s.detail?.let { add(it) }
    }

    /** "Medido pelo cabo hoje às 15:59" / "ontem às" / "em 05/12 às". [path] é "pelo cabo" ou "pelo Wi‑Fi". */
    fun measuredAt(path: String, atMs: Long, nowMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val pt = Locale.forLanguageTag("pt-BR")
        fun day(ms: Long) = Calendar.getInstance(tz, pt).apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
        val hour = SimpleDateFormat("HH:mm", pt).apply { timeZone = tz }.format(Date(atMs))
        val yesterday = day(nowMs - 86_400_000L)
        val whenText = when (day(atMs)) {
            day(nowMs) -> "hoje às $hour"
            yesterday -> "ontem às $hour"
            else -> "em ${SimpleDateFormat("dd/MM", pt).apply { timeZone = tz }.format(Date(atMs))} às $hour"
        }
        return "Medido $path $whenText"
    }

    private fun mb(b: Long): String {
        val pt = Locale.forLanguageTag("pt-BR")
        return when {
            b >= 1_000_000_000 -> String.format(pt, "%.1f GB", b / 1e9)
            b >= 10_000_000 -> String.format(pt, "%.0f MB", b / 1e6)
            else -> String.format(pt, "%.1f MB", b / 1e6)
        }
    }
}
