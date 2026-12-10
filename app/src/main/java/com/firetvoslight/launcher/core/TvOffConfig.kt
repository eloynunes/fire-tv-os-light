package com.firetvoslight.launcher.core

import java.net.URLEncoder

/** Configuração do "desligar TV" pela Alexa (Voice Monkey): leitura do arquivo e endereço do gatilho. */
object TvOffConfig {
    const val TRIGGER_URL = "https://api-v3.voicemonkey.io/trigger"

    data class Config(val token: String, val device: String)

    /** Lê as linhas `token=...` e `device=...`; null se faltar algum. Aceita espaços, `\r` e linhas extras. */
    fun parse(lines: List<String>): Config? {
        val kv = lines.mapNotNull { l ->
            val i = l.indexOf('=')
            if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
        }.toMap()
        val token = kv["token"].orEmpty()
        val device = kv["device"].orEmpty()
        return if (token.isEmpty() || device.isEmpty()) null else Config(token, device)
    }

    /** Lê só a linha `device=...` (arquivo do gatilho de LIGAR, que usa o mesmo token); null se faltar. */
    fun parseDevice(lines: List<String>): String? = lines.firstNotNullOfOrNull { l ->
        val i = l.indexOf('=')
        if (i > 0 && l.substring(0, i).trim() == "device") l.substring(i + 1).trim().ifEmpty { null } else null
    }

    fun triggerUrl(c: Config): String =
        "$TRIGGER_URL?token=${enc(c.token)}&device=${enc(c.device)}"

    /** Nem conectou (sem rede, DNS): o pedido não saiu. */
    const val CONNECT_FAILED = -1

    /**
     * Repetir só quando o pedido não saiu ([CONNECT_FAILED]) ou o servidor deu erro. Sem resposta depois de
     * conectar (null) não repete: o gatilho pode já ter rodado e a rotina rodaria duas vezes. 4xx é configuração errada.
     */
    fun shouldRetry(code: Int?): Boolean = code == CONNECT_FAILED || (code != null && code >= 500)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
