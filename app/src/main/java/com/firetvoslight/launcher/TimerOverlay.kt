package com.firetvoslight.launcher

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.firetvoslight.launcher.core.KeyAction
import com.firetvoslight.launcher.core.KeyMap
import com.firetvoslight.launcher.core.SleepTimer

/**
 * Janelas do timer por cima de qualquer app (filme incluído), desenhadas pelo serviço de acessibilidade:
 * um aviso que não pega o controle e some sozinho, e um cartão com botões (aviso final e escolha do tempo).
 */
class TimerOverlay(private val svc: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private val dp = svc.resources.displayMetrics.density
    private var notice: View? = null
    private var card: View? = null
    private val dropNotice = Runnable { remove(notice); notice = null }
    private val countdown = object : Runnable {
        override fun run() {
            val end = SleepTimerController.endAt(svc) ?: return hideCard()
            val left = ((end - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
            cardTitle?.text = svc.getString(R.string.timer_last_title, left)
            main.postDelayed(this, 1000)
        }
    }
    private var cardTitle: TextView? = null

    /** Cartão (aviso final ou escolha do tempo) na tela. */
    val cardShown get() = card != null

    /** Aviso rápido no canto (não interrompe o controle). */
    fun notice(text: String, ms: Long = NOTICE_MS) {
        remove(notice)
        val v = TextView(svc).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(px(20), px(12), px(20), px(12))
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(0xE6000000.toInt()) }
        }
        val frame = FrameLayout(svc).apply {
            addView(v, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(40), px(32)) })
        }
        add(frame, focusable = false, touchable = false)
        notice = frame
        main.removeCallbacks(dropNotice)
        main.postDelayed(dropNotice, ms)
    }

    /**
     * Aviso de 1 minuto com um botão só: cada OK sobe o timer para o próximo tempo (15, 30 ... 120 min e,
     * depois do último, desliga o timer). O cartão some sozinho pouco depois do último aperto.
     */
    fun lastWarning() {
        val title = text("", 22f, true)
        cardTitle = title
        var chosen: Int? = null
        showCard(title, text(svc.getString(R.string.timer_last_sub), 15f, false), listOf(
            optionLabel(SleepTimer.next(null)) to {
                chosen = SleepTimer.next(chosen)
                main.removeCallbacks(countdown)
                SleepTimerController.set(svc, chosen)
                title.text = chosen?.let { svc.getString(R.string.timer_set_notice, it) } ?: svc.getString(R.string.timer_off_notice)
                (focusFirst as? TextView)?.text = optionLabel(SleepTimer.next(chosen))
                main.removeCallbacks(closeCard)
                main.postDelayed(closeCard, CLOSE_AFTER_MS)
            },
        ))
        countdown.run()
    }

    private val closeCard = Runnable { hideCard() }

    private fun optionLabel(m: Int?) = m?.let { svc.getString(R.string.timer_option, it) } ?: svc.getString(R.string.timer_off)

    /**
     * Escolha do tempo (botão de TV ao vivo do controle). Com [cover], o fundo começa opaco e sem pegar o
     * controle: esconde o guia de TV ao vivo enquanto ele é fechado por trás; depois chamar [reveal].
     */
    fun picker(cover: Boolean = false) {
        val active = SleepTimerController.endAt(svc) != null
        val buttons = SleepTimer.OPTIONS.map { m ->
            svc.getString(R.string.timer_option, m) to { SleepTimerController.set(svc, m); hideCard(); notice(svc.getString(R.string.timer_set_notice, m)) }
        } + if (active) listOf(svc.getString(R.string.timer_off) to { SleepTimerController.cancel(svc); hideCard(); notice(svc.getString(R.string.timer_off_notice)) }) else emptyList()
        val sub = SleepTimerController.endAt(svc)?.let { svc.getString(R.string.timer_picker_active, SleepTimer.minutesLeft(it, System.currentTimeMillis())) }
            ?: svc.getString(R.string.timer_picker_sub)
        showCard(text(svc.getString(R.string.timer_picker_title), 22f, true), text(sub, 15f, false), buttons, cover)
    }

    /**
     * O cartão passa a receber o controle. Com [showBehind] (o guia já saiu e o app de antes voltou), o fundo
     * fica translúcido e o vídeo aparece escurecido atrás; sem ele, continua opaco (não mostra o guia).
     */
    fun reveal(showBehind: Boolean) {
        val v = card ?: return
        v.animate().cancel()
        if (showBehind) v.setBackgroundColor(DIM)
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        runCatching { wm.updateViewLayout(v, lp) }
        focusFirst?.requestFocus()
    }

    private var focusFirst: View? = null

    fun hideCard() {
        main.removeCallbacks(countdown)
        main.removeCallbacks(closeCard)
        remove(card)
        card = null
        cardTitle = null
    }

    fun hideAll() {
        main.removeCallbacksAndMessages(null)
        remove(notice); notice = null
        hideCard()
    }

    private fun showCard(title: TextView, sub: TextView, buttons: List<Pair<String, () -> Unit>>, cover: Boolean = false) {
        hideCard()
        val row = LinearLayout(svc).apply { gravity = Gravity.CENTER; clipChildren = false; clipToPadding = false }
        buttons.forEachIndexed { i, (label, action) ->
            row.addView(pill(label, action), LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) marginStart = px(14) })
        }
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(px(40), px(28), px(40), px(30))
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(0xF21A1F28.toInt()) }
            addView(title)
            addView(sub, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = px(6) })
            addView(row, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = px(22) })
        }
        val frame = object : FrameLayout(svc) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                if (KeyMap.map(e.keyCode) == KeyAction.BACK) {
                    if (e.action == KeyEvent.ACTION_UP) hideCard()
                    return true
                }
                return super.dispatchKeyEvent(e)
            }
        }.apply {
            clipChildren = false
            addView(box, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(64) })
        }
        // Coberto: opaco e sem foco, para o "voltar" ir ao guia que está sendo fechado por trás.
        frame.setBackgroundColor(if (cover) COVER else DIM)
        add(frame, focusable = !cover)
        card = frame
        focusFirst = row.getChildAt(0)
        if (!cover) focusFirst?.requestFocus()
    }

    private fun pill(label: String, action: () -> Unit) = TextView(svc).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(px(26), px(12), px(26), px(12))
        isFocusable = true
        val bg = GradientDrawable().apply { cornerRadius = 100 * dp; setColor(0x26FFFFFF) }
        background = bg
        setOnFocusChangeListener { v, has ->
            bg.setColor(if (has) Color.WHITE else 0x26FFFFFF)
            setTextColor(if (has) Color.BLACK else Color.WHITE)
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(120).start()
        }
        setOnClickListener { action() }
    }

    private fun text(s: String, sp: Float, strong: Boolean) = TextView(svc).apply {
        text = s
        setTextColor(if (strong) Color.WHITE else Color.argb(0x99, 255, 255, 255))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = if (strong) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun add(v: View, focusable: Boolean, touchable: Boolean = true) {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT,
        )
        runCatching { wm.addView(v, lp) }
    }

    private fun remove(v: View?) { if (v != null) runCatching { wm.removeViewImmediate(v) } }

    private fun px(d: Int) = (d * dp).toInt()

    private companion object {
        const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
        const val NOTICE_MS = 6_000L
        const val CLOSE_AFTER_MS = 4_000L
        const val COVER = 0xFF0B0C10.toInt()
        const val DIM = 0x99000000.toInt()
    }
}
