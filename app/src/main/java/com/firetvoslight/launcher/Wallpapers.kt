package com.firetvoslight.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.firetvoslight.launcher.core.WallpaperRotation

/** Fotos do descanso de tela (paisagens e animais, domínio público ou livres; créditos em docs/WALLPAPERS.md). */
object Wallpapers {
    val ALL: IntArray = intArrayOf(
        R.drawable.wp_01_montanhas,
        R.drawable.wp_02_cachoeira,
        R.drawable.wp_03_leao,
        R.drawable.wp_04_aurora,
        R.drawable.wp_05_aguia,
        R.drawable.wp_06_fiorde,
        R.drawable.wp_07_lobo,
        R.drawable.wp_08_costa,
        R.drawable.wp_09_elefantes,
        R.drawable.wp_10_floresta,
    )

    fun currentIndex(now: Long = System.currentTimeMillis()) = WallpaperRotation.index(now, ALL.size)

    /** Foto [index] no tamanho [w]x[h] (corte centralizado, redução em etapas). RGB_565: metade da memória. */
    fun load(ctx: Context, index: Int, w: Int, h: Int): Bitmap? = try {
        val src = BitmapFactory.decodeResource(ctx.resources, ALL[index], BitmapFactory.Options().apply {
            // As fotos já são 1920x1080 e opacas: decodifica direto em RGB_565 (4 MB, sem a cópia ARGB de 8 MB).
            inPreferredConfig = Bitmap.Config.RGB_565
            inScaled = false
        })
        val out = smoothScale(src, w, h, Bitmap.Config.RGB_565)
        if (out !== src) src.recycle()
        out
    } catch (_: Throwable) {
        null
    }
}
