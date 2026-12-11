package com.firetvoslight.launcher.core

import kotlin.math.roundToInt

/**
 * Nitidez das fotos do descanso. A foto vai crescendo até [ZOOM] na tela; por isso o bitmap já nasce [ZOOM] vezes
 * maior que a tela. Assim a aproximação nunca amplia a foto além do tamanho real dela. Os arquivos wp_*.webp têm
 * pelo menos [bitmapSize] de 1920x1080 (2074x1166).
 */
object DreamPhoto {
    const val ZOOM = 1.08f

    fun bitmapSize(screenW: Int, screenH: Int): Pair<Int, Int> =
        (screenW * ZOOM).roundToInt() to (screenH * ZOOM).roundToInt()
}
