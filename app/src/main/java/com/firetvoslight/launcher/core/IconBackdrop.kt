package com.firetvoslight.launcher.core

/**
 * Cor de fundo para o cartão de um app sem banner de TV: a cor da borda do próprio ícone, para o ícone
 * grande parecer uma arte do cartão inteiro (como os banners do Prime Video ou do YouTube).
 * Pixels em ARGB, linha a linha. null = borda transparente ou de várias cores (fica a cor padrão do cartão).
 */
object IconBackdrop {
    private const val MIN_ALPHA = 240
    private const val MAX_SPREAD = 28
    private const val MIN_OPAQUE_SHARE = 0.9

    fun edgeColor(px: IntArray, w: Int, h: Int): Int? {
        if (w < 8 || h < 8 || px.size < w * h) return null
        // Pontos no meio de cada lado (fora dos cantos, que costumam ser arredondados), um pouco para dentro.
        val inX = maxOf(1, w * 4 / 100); val inY = maxOf(1, h * 4 / 100)
        val samples = ArrayList<Int>()
        for (i in 0..8) {
            val fx = w / 4 + (w / 2) * i / 8; val fy = h / 4 + (h / 2) * i / 8
            samples += px[inY * w + fx]; samples += px[(h - 1 - inY) * w + fx]
            samples += px[fy * w + inX]; samples += px[fy * w + (w - 1 - inX)]
        }
        val opaque = samples.filter { (it ushr 24) >= MIN_ALPHA }
        if (opaque.size < samples.size * MIN_OPAQUE_SHARE) return null
        val r = opaque.sumOf { (it shr 16) and 0xFF } / opaque.size
        val g = opaque.sumOf { (it shr 8) and 0xFF } / opaque.size
        val b = opaque.sumOf { it and 0xFF } / opaque.size
        val uniform = opaque.all {
            Math.abs(((it shr 16) and 0xFF) - r) <= MAX_SPREAD &&
                Math.abs(((it shr 8) and 0xFF) - g) <= MAX_SPREAD &&
                Math.abs((it and 0xFF) - b) <= MAX_SPREAD
        }
        return if (uniform) (0xFF shl 24) or (r shl 16) or (g shl 8) or b else null
    }
}
