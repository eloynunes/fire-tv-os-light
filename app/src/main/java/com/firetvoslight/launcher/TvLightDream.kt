package com.firetvoslight.launcher

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.firetvoslight.launcher.core.DreamPhoto
import com.firetvoslight.launcher.core.WallpaperRotation
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Descanso de tela do TV Light: as fotos de fundo em tela cheia, trocando com esmaecimento e uma aproximação
 * lenta, e a hora, a data e o tempo no canto de baixo. Qualquer botão do controle encerra.
 */
class TvLightDream : DreamService() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var front: ImageView
    private lateinit var back: ImageView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var weather: TextView
    private var index = 0
    private var photos: List<Wallpapers.Photo> = emptyList()
    /** Falso depois que o descanso acaba: tarefas que ainda estavam a caminho não mexem mais na tela. */
    @Volatile private var alive = false
    private var fade: android.animation.ObjectAnimator? = null
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR"))

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            clock.text = clockFmt.format(now)
            date.text = dateFmt.format(now).replaceFirstChar { it.uppercase() }
            main.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L)
        }
    }

    private val nextPhoto = Runnable { showNext() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        back = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        front = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(back, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(front, FrameLayout.LayoutParams(MATCH, MATCH))
        // Sombra embaixo para a hora ficar legível em qualquer foto.
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(MATCH, (360 * dp).toInt(), Gravity.BOTTOM))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clock = text(64f, Typeface.create("sans-serif", Typeface.BOLD), 1f)
        date = text(20f, Typeface.create("sans-serif-medium", Typeface.NORMAL), 0.85f)
        weather = text(20f, Typeface.create("sans-serif-medium", Typeface.NORMAL), 0.85f).apply {
            compoundDrawablePadding = (8 * dp).toInt()
        }
        box.addView(clock); box.addView(date); box.addView(weather)
        root.addView(box, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = (64 * dp).toInt(); bottomMargin = (52 * dp).toInt()
        })
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        alive = true
        photos = Wallpapers.all(applicationContext)
        index = Wallpapers.currentIndex(photos.size)
        main.post(tick)
        showPhoto(index)
        io.execute {
            val now = try { WeatherFetcher.current(applicationContext) } catch (_: Exception) { null }
            main.post {
                if (!alive) return@post
                if (now == null) { weather.visibility = View.GONE; return@post }
                weather.text = getString(R.string.st_weather, now.tempC)
                val d = getDrawable(WeatherIcons.iconRes(now))
                val s = (22 * resources.displayMetrics.density).toInt()
                d?.setBounds(0, 0, s, s)
                weather.setCompoundDrawables(d, null, null, null)
            }
        }
    }

    override fun onDreamingStopped() {
        alive = false
        main.removeCallbacksAndMessages(null)
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        alive = false
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        fade?.cancel()
        front.animate().cancel()
        // Solta as fotos já (cerca de 10 MB cada), sem esperar o coletor de lixo.
        front.setImageDrawable(null)
        back.setImageDrawable(null)
        super.onDetachedFromWindow()
    }

    private fun showNext() {
        index = WallpaperRotation.next(index, photos.size)
        showPhoto(index)
    }

    private fun showPhoto(i: Int) {
        if (photos.isEmpty() || !alive) return
        val photo = photos[i % photos.size]
        val dm = resources.displayMetrics
        try { io.execute {
            // Bitmap já do tamanho da tela aproximada: no fim da aproximação a foto fica 1:1, sem ampliar.
            val (bw, bh) = DreamPhoto.bitmapSize(dm.widthPixels, dm.heightPixels)
            val bmp: Bitmap? = Wallpapers.load(applicationContext, photo, bw, bh)
            main.post {
                if (!alive) return@post
                if (bmp == null) { main.postDelayed(nextPhoto, PHOTO_MS); return@post }
                // A foto atual passa para a camada de trás, parada; a nova entra na da frente e esmaece por cima.
                // Cancela antes de passar a foto para trás: o fim do esmaecimento antigo limpa a camada de trás.
                fade?.cancel()
                front.animate().cancel()
                back.setImageDrawable(front.drawable)
                back.scaleX = front.scaleX; back.scaleY = front.scaleY; back.alpha = 1f
                front.setImageBitmap(bmp)
                front.scaleX = 1f; front.scaleY = 1f; front.alpha = 0f
                // Dois animadores separados: esmaecer rápido e aproximar devagar (o animate() da View juntaria os dois).
                fade = android.animation.ObjectAnimator.ofFloat(front, View.ALPHA, 0f, 1f).setDuration(FADE_MS).apply {
                    // Depois do esmaecimento a foto de trás some por inteiro: solta o bitmap dela.
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(a: android.animation.Animator) { back.setImageDrawable(null) }
                    })
                    start()
                }
                front.animate().scaleX(DreamPhoto.ZOOM).scaleY(DreamPhoto.ZOOM).setDuration(PHOTO_MS + FADE_MS)
                    .setInterpolator(android.view.animation.LinearInterpolator()).start()
                main.postDelayed(nextPhoto, PHOTO_MS)
            }
        } } catch (_: RejectedExecutionException) {
            // Descanso já encerrado.
        }
    }

    private fun text(sp: Float, tf: Typeface, a: Float) = TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = tf
        alpha = a
        setShadowLayer(12f, 0f, 2f, 0x80000000.toInt())
    }

    private companion object {
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
        const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
        const val PHOTO_MS = 30_000L
        const val FADE_MS = 2_000L
    }
}
