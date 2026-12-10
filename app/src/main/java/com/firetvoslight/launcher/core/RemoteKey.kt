package com.firetvoslight.launcher.core

/**
 * Teclas do controle vistas no registro do sistema. O serviço de controle de aparelhos da Amazon anota cada
 * aperto ("Received Key name: ALEXA, code: 319, action: 0"), inclusive o do botão do microfone, que nenhum
 * app recebe, e inclusive o aperto que acorda o Fire (medido em 10/12).
 */
object RemoteKey {
    /** Tag do registro (a própria Amazon a corta em 23 caracteres). */
    const val LOG_TAG = "com_amazon_devicecont.."
    const val MIC = "ALEXA"
    private const val MARK = "Received Key name: "

    /** Nome da tecla no aperto (action 0); null para soltura, outras linhas ou formato estranho. */
    fun pressed(line: String): String? {
        val i = line.indexOf(MARK)
        if (i < 0) return null
        val rest = line.substring(i + MARK.length)
        val name = rest.substringBefore(',').trim()
        val action = rest.substringAfter("action:", "").trim().takeWhile { it.isDigit() }
        return if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' } && action == "0") name else null
    }
}

/** Ligar a TV pelo botão do microfone (a Alexa liga pelo HDMI). Regras puras, testadas na JVM. */
object TvWake {
    /** Ignora apertos repetidos logo depois de um pedido (a Alexa leva alguns segundos). */
    const val COOLDOWN_MS = 20_000L
    /** Se a TV ainda não ligou, um segundo pedido depois disto. */
    const val RETRY_MS = 10_000L

    /**
     * Pede à Alexa para ligar? Só com a TV comprovadamente desligada pelo HDMI ([tvOn] == false): pedido com a
     * TV ligada (ou sem sinal) faria a Alexa falar no quarto.
     */
    fun shouldTurnOn(tvOn: Boolean?, msSinceLastRequest: Long?): Boolean =
        tvOn == false && (msSinceLastRequest == null || msSinceLastRequest >= COOLDOWN_MS)
}
