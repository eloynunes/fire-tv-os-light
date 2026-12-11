package com.firetvoslight.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.firetvoslight.launcher.core.PersonalPhotos
import com.firetvoslight.launcher.core.WallpaperRotation
import java.io.File

/**
 * Fotos do descanso de tela: as do pacote (paisagens e animais, domínio público ou livres; créditos em
 * docs/WALLPAPERS.md) e, depois delas, as fotos pessoais que estiverem na pasta [PersonalPhotos.DIR] do aparelho.
 */
object Wallpapers {
    val BUILT_IN: IntArray = intArrayOf(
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

    /** Uma foto: do pacote ([res]) ou um arquivo pessoal do aparelho ([file]). */
    class Photo private constructor(val res: Int, val file: File?) {
        companion object {
            fun res(id: Int) = Photo(id, null)
            fun file(f: File) = Photo(0, f)
        }
    }

    /** Todas as fotos da vez: as do pacote e, em seguida, as pessoais (lidas da pasta a cada descanso). */
    fun all(ctx: Context): List<Photo> {
        val dir = ctx.getExternalFilesDir(PersonalPhotos.DIR)
        val names = dir?.list()?.toList().orEmpty()
        return BUILT_IN.map(Photo::res) + PersonalPhotos.pick(names).map { Photo.file(File(dir, it)) }
    }

    fun currentIndex(count: Int, now: Long = System.currentTimeMillis()) = WallpaperRotation.index(now, count)

    /**
     * Foto no tamanho [w]x[h] (corte centralizado, redução em etapas). Cor cheia (ARGB_8888): o RGB_565
     * deixava céus e sombras em degraus, com cara de imagem pixelada. Roda no processo próprio do descanso.
     */
    fun load(ctx: Context, photo: Photo, w: Int, h: Int): Bitmap? = try {
        val src = if (photo.file == null) {
            BitmapFactory.decodeResource(ctx.resources, photo.res, BitmapFactory.Options().apply {
                // Os arquivos já vêm no tamanho do descanso em 1080p (DreamPhoto.bitmapSize): sem cópia redimensionada.
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            })
        } else {
            decodeFile(photo.file, w, h)
        }
        src?.let {
            val out = smoothScale(it, w, h, Bitmap.Config.ARGB_8888)
            if (out !== it) it.recycle()
            out
        }
    } catch (_: Throwable) {
        null
    }

    /** Foto de celular: reduz já na leitura (sem passar do necessário) e desvira conforme o EXIF. */
    private fun decodeFile(f: File, w: Int, h: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val degrees = try {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }
        val (sw, sh) = if (degrees % 180 == 0) bounds.outWidth to bounds.outHeight else bounds.outHeight to bounds.outWidth
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = PersonalPhotos.sampleSize(sw, sh, w, h)
        }) ?: return null
        if (degrees == 0) return bmp
        val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (turned !== bmp) bmp.recycle()
        return turned
    }
}
