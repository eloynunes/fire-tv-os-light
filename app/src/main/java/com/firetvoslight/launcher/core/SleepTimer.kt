package com.firetvoslight.launcher.core

/** Regras do timer para desligar a TV. Puras, testadas na JVM. */
object SleepTimer {
    /** Tempos oferecidos, em minutos (cada OK no item da home avança um). */
    val OPTIONS = listOf(15, 30, 45, 60, 90, 120)
    const val WARN_EARLY_MS = 5 * 60_000L
    const val WARN_LAST_MS = 60_000L

    /** Próximo tempo do ciclo: desligado → 15 → 30 → … → 120 → desligado. */
    fun next(current: Int?): Int? {
        val i = OPTIONS.indexOf(current)
        return if (current == null || i < 0) OPTIONS.first() else OPTIONS.getOrNull(i + 1)
    }

    /**
     * Momentos (ms desde o fim do timer) em que o app confere a TV e, se ela ainda estiver ligada, pede à
     * Alexa para desligar. O Voice Monkey responde 200 mas a Alexa às vezes não repassa o pedido ao Fire
     * (09/12: 1º pedido perdido, 2º desligou; de madrugada dois pedidos se perderam). Pedido com a TV já
     * desligada faz a Alexa FALAR no quarto (09/12), por isso só repete enquanto a TV segue ligada.
     */
    val ALEXA_CALLS_MS = listOf(0L, 10_000L, 30_000L, 60_000L)

    /** Espera antes do pedido marcado para [callAtMs], já passados [elapsedMs] (nunca negativa). */
    fun waitBefore(callAtMs: Long, elapsedMs: Long): Long = (callAtMs - elapsedMs).coerceAtLeast(0L)

    /**
     * Pede à Alexa agora? [tvOn] = sinal HDMI da TV (null = o Fire não informou). O 1º pedido só não sai
     * com a TV comprovadamente desligada; os seguintes só saem com a TV comprovadamente ligada.
     */
    fun shouldCallAlexa(callIndex: Int, tvOn: Boolean?): Boolean =
        if (callIndex == 0) tvOn != false else tvOn == true

    enum class Stage { WARN_EARLY, WARN_LAST, OFF }

    /** O que fazer agora com o fim marcado para [endAtMs]; null = nada ainda. */
    fun stage(endAtMs: Long, nowMs: Long): Stage? = when {
        nowMs >= endAtMs -> Stage.OFF
        nowMs >= endAtMs - WARN_LAST_MS -> Stage.WARN_LAST
        nowMs >= endAtMs - WARN_EARLY_MS -> Stage.WARN_EARLY
        else -> null
    }

    /**
     * Próximo momento em que o alarme deve tocar, depois de tratar [handled] (null = nada tratado ainda).
     * Um timer de 15 min ganha os dois avisos; os que já passaram são pulados.
     */
    fun nextAlarm(endAtMs: Long, nowMs: Long, handled: Stage?): Long {
        val early = endAtMs - WARN_EARLY_MS
        val last = endAtMs - WARN_LAST_MS
        return when {
            handled == null && nowMs < early -> early
            handled != Stage.WARN_LAST && handled != Stage.OFF && nowMs < last -> last
            else -> endAtMs
        }
    }

    /** Minutos que faltam, arredondados para cima (o "1 min" aparece até o fim). */
    fun minutesLeft(endAtMs: Long, nowMs: Long): Int =
        if (nowMs >= endAtMs) 0 else ((endAtMs - nowMs + 59_999) / 60_000).toInt()
}
