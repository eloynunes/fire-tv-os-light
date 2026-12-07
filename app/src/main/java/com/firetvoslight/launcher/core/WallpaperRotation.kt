package com.firetvoslight.launcher.core

/** Qual foto de fundo usar: troca a cada [PERIOD_MS], na mesma ordem, igual na home e na cortina. */
object WallpaperRotation {
    const val PERIOD_MS = 60L * 60 * 1000

    fun index(nowMs: Long, count: Int): Int {
        if (count <= 0) return 0
        val slot = Math.floorDiv(nowMs, PERIOD_MS)
        return Math.floorMod(slot, count.toLong()).toInt()
    }

    /** Ordem do descanso de tela: começa na foto do fundo atual e segue a sequência. */
    fun next(i: Int, count: Int): Int = if (count <= 0) 0 else (i + 1) % count
}
