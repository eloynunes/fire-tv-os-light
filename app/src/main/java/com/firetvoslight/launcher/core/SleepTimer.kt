package com.firetvoslight.launcher.core

/** Regras do timer para desligar a TV. Puras, testadas na JVM. */
object SleepTimer {
    /** Tempos oferecidos, em minutos (cada OK no item da home avança um). */
    val OPTIONS = listOf(2, 15, 30, 45, 60, 90, 120) // TESTE: tirar o 2
    const val EXTEND_MIN = 30
    const val WARN_EARLY_MS = 5 * 60_000L
    const val WARN_LAST_MS = 60_000L

    /** Próximo tempo do ciclo: desligado → 15 → 30 → … → 120 → desligado. */
    fun next(current: Int?): Int? {
        val i = OPTIONS.indexOf(current)
        return if (current == null || i < 0) OPTIONS.first() else OPTIONS.getOrNull(i + 1)
    }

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
