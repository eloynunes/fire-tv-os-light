package com.firetvoslight.ethernet

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Tela "Rede por cabo", aberta pelos Ajustes do TV Light. Uma informação principal: a velocidade da internet,
 * com o download em número grande e um veredito em palavras. Endereços e adaptador ficam em "Detalhes técnicos".
 * O teste só roda quando pedido.
 */
class StatusActivity : Activity() {
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Number) = (v.toFloat() * dp).toInt()

    // Cabeçalho
    private lateinit var dot: View
    private lateinit var headline: TextView
    private lateinit var sub: TextView

    // Cartão da velocidade
    private lateinit var heroLabel: TextView
    private lateinit var heroNum: TextView
    private lateinit var heroUnit: TextView
    private lateinit var verdict: TextView
    private lateinit var side: LinearLayout
    private lateinit var upValue: TextView
    private lateinit var latValue: TextView
    private lateinit var meta: TextView
    private lateinit var bar: BarView
    private lateinit var steps: LinearLayout
    private lateinit var stepLat: TextView
    private lateinit var stepDown: TextView
    private lateinit var stepUp: TextView

    private lateinit var testButton: TextView
    private lateinit var detailsButton: TextView

    // Detalhes técnicos
    private lateinit var mainPage: View
    private lateinit var detailsPage: View
    private lateinit var detailsGrid: LinearLayout
    private lateinit var backButton: TextView

    @Volatile private var test: SpeedTest? = null
    private var userCancelled = false
    private var failed = false
    private var stage: SpeedTest.Stage? = null
    private var stageAt = 0L
    private var latencyMs = 0L
    private var downMbps = 0.0

    private val listener: (CableState.Snapshot) -> Unit = { s -> runOnUiThread { render(s) } }
    private val ticker = object : Runnable {
        override fun run() { render(CableState.current); headline.postDelayed(this, 2000) }
    }
    private val barTicker = object : Runnable {
        override fun run() {
            if (test == null) return
            bar.fraction = progressFraction()
            bar.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainPage = buildMain()
        detailsPage = buildDetails().apply { visibility = View.GONE }
        setContentView(FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(0x1C, 0x1F, 0x29), Color.rgb(0x0B, 0x0B, 0x0F)))
            addView(mainPage)
            addView(detailsPage)
        })
        showResult()
        testButton.requestFocus()
        CableService.start(this)
    }

    override fun onStart() {
        super.onStart()
        CableState.addListener(listener)
        ticker.run()
    }

    override fun onStop() {
        CableState.removeListener(listener)
        headline.removeCallbacks(ticker)
        userCancelled = true
        test?.cancel()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && detailsPage.visibility == View.VISIBLE) {
            closeDetails()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------- construção ----------

    private fun buildMain(): View {
        val page = page()
        val chip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        dot = View(this)
        chip.addView(dot, LinearLayout.LayoutParams(px(19), px(19)).apply { marginEnd = px(9) })
        headline = text(22f, TX, bold = true)
        chip.addView(headline)
        page.addView(chip)
        sub = text(14f, MUTED).apply { setPadding(px(28), px(6), 0, 0) }
        page.addView(sub)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(CARD); setStroke(1, LINE) }
            setPadding(px(28), px(22), px(28), px(22))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val hero = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = px(260) }
        heroLabel = text(14f, MUTED)
        hero.addView(heroLabel)
        val numRow = LinearLayout(this) // alinhado pela linha de base: a unidade fica no pé do número
        heroNum = text(72f, TX).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); includeFontPadding = false }
        heroUnit = text(22f, MUTED).apply { setPadding(px(6), 0, 0, 0) }
        numRow.addView(heroNum)
        numRow.addView(heroUnit)
        hero.addView(numRow)
        verdict = text(16f, OK, bold = true).apply { setPadding(0, px(8), 0, 0) }
        hero.addView(verdict)
        top.addView(hero)

        side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        upValue = kv(side, getString(R.string.speed_upload))
        latValue = kv(side, getString(R.string.speed_latency))
        meta = text(13f, DIM).apply { setPadding(0, px(12), 0, 0) }
        side.addView(meta)
        top.addView(side, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = px(32) })
        card.addView(top)

        bar = BarView(this)
        card.addView(bar, LinearLayout.LayoutParams(MATCH, px(7)).apply { topMargin = px(14) })
        steps = LinearLayout(this)
        stepLat = text(14f, DIM)
        stepDown = text(14f, DIM)
        stepUp = text(14f, DIM)
        listOf(stepLat, stepDown, stepUp).forEach { steps.addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = px(20) }) }
        card.addView(steps, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = px(11) })
        page.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(28) })

        val buttons = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
        testButton = button(getString(R.string.speed_run)) { if (test == null) startSpeedTest() else cancelSpeedTest() }
        detailsButton = button(getString(R.string.details_open)) { openDetails() }
        buttons.addView(testButton)
        buttons.addView(detailsButton, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = px(14) })
        page.addView(buttons, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = px(22) })
        return page
    }

    private fun buildDetails(): View {
        val page = page()
        page.addView(text(20f, TX, bold = true).apply { text = getString(R.string.details_open) })
        detailsGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(detailsGrid, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(14) })
        backButton = button(getString(R.string.details_back)) { closeDetails() }
        page.addView(backButton, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = px(22) })
        return page
    }

    // Topo fixo (não centralizado): a tela não pula quando o cartão muda de altura durante o teste.
    // Sem recorte: o botão com foco cresce 5% e não pode ter a borda cortada.
    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(px(72), px(56), px(72), px(40))
        layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
    }

    private fun text(sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** Linha rótulo/valor com um fio embaixo; devolve o TextView do valor. */
    private fun kv(parent: LinearLayout, label: String, sp: Float = 16f, valueColor: Int = TX): TextView {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8), 0, px(8)) }
        row.addView(text(sp, MUTED).apply { text = label }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val v = text(sp, valueColor).apply { gravity = Gravity.END }
        row.addView(v, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = px(16) })
        parent.addView(row)
        parent.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(MATCH, 1))
        return v
    }

    /** Botão de TV: cinza escuro; com foco fica claro e um pouco maior. */
    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        isFocusable = true
        isClickable = true
        setPadding(px(20), px(11), px(20), px(11))
        val bg = GradientDrawable().apply { cornerRadius = 8 * dp }
        background = bg
        fun paint(f: Boolean) {
            bg.setColor(if (f) TX else BTN)
            bg.setStroke(px(1.5f), if (f) Color.WHITE else Color.TRANSPARENT)
            setTextColor(if (f) BG else BTN_TX)
            animate().scaleX(if (f) 1.05f else 1f).scaleY(if (f) 1.05f else 1f).setDuration(120).start()
            elevation = if (f) 8 * dp else 0f
        }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { onClick() }
    }

    // ---------- estado do cabo ----------

    private fun render(s: CableState.Snapshot) {
        val (title, ok) = StatusText.headline(s)
        headline.text = title
        dot.background = dotDrawable(if (ok) OK else WARN)
        sub.text = if (test != null) getString(R.string.speed_testing_sub) else StatusText.subline(s)
        if (detailsPage.visibility == View.VISIBLE) fillDetails(s)
    }

    private fun dotDrawable(color: Int) = LayerDrawable(arrayOf(
        GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color and 0x00FFFFFF or 0x26000000) },
        GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) },
    )).apply { setLayerInset(1, px(4), px(4), px(4), px(4)) }

    private fun openDetails() {
        fillDetails(CableState.current)
        mainPage.visibility = View.GONE
        detailsPage.visibility = View.VISIBLE
        backButton.requestFocus()
    }

    private fun closeDetails() {
        detailsPage.visibility = View.GONE
        mainPage.visibility = View.VISIBLE
        detailsButton.requestFocus()
    }

    /** Duas colunas de rótulo/valor; os dados usados ocupam a linha inteira. */
    private fun fillDetails(s: CableState.Snapshot) {
        detailsGrid.removeAllViews()
        val rows = StatusText.detailRows(s)
        if (rows.isEmpty() && StatusText.usage(s) == null) {
            detailsGrid.addView(text(16f, MUTED).apply { text = getString(R.string.details_empty) })
        }
        // Valores compridos (IPv6) ganham a linha inteira; o resto vai em duas colunas.
        val (long, short) = rows.partition { it.second.length > LONG_VALUE }
        short.chunked(2).forEach { pair ->
            val line = LinearLayout(this)
            pair.forEachIndexed { i, (k, v) ->
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                kv(cell, k, 15f).text = v
                line.addView(cell, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (i == 1) marginStart = px(40) })
            }
            if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = px(40) })
            detailsGrid.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        long.forEach { (k, v) -> kv(detailsGrid, k, 15f).text = v }
        StatusText.usage(s)?.let { kv(detailsGrid, StatusText.USAGE_LABEL, 15f).text = it }
        s.detail?.let { kv(detailsGrid, getString(R.string.details_note), 15f).text = it }
    }

    // ---------- teste de velocidade ----------

    /** Cartão em repouso: último resultado salvo, ou convite para testar. */
    private fun showResult() {
        bar.visibility = View.GONE
        steps.visibility = View.GONE
        detailsButton.visibility = View.VISIBLE
        verdict.visibility = View.VISIBLE
        testButton.text = getString(R.string.speed_run)
        val p = prefs()
        val at = p.getLong("at", 0L)
        if (at == 0L || failed) {
            heroLabel.text = getString(R.string.speed_title)
            heroNum.text = "—"
            heroUnit.text = ""
            verdict.text = getString(if (failed) R.string.speed_failed else R.string.speed_never)
            verdict.setTextColor(if (failed) WARN else MUTED)
            side.visibility = View.GONE
            return
        }
        val down = p.getFloat("down", 0f).toDouble()
        val (n, u) = SpeedMath.parts(down)
        heroLabel.text = getString(R.string.speed_download)
        heroNum.text = n
        heroUnit.text = u
        val v = SpeedMath.verdict(down)
        verdict.text = "● ${v.text}"
        verdict.setTextColor(when (v) { SpeedMath.Verdict.GREAT, SpeedMath.Verdict.GOOD -> OK; SpeedMath.Verdict.FAIR -> WARN; SpeedMath.Verdict.SLOW -> BAD })
        side.visibility = View.VISIBLE
        upValue.text = SpeedMath.format(p.getFloat("up", 0f).toDouble())
        latValue.text = getString(R.string.speed_ms, p.getLong("lat", 0L))
        meta.text = StatusText.measuredAt(p.getString("path", "").orEmpty(), at, System.currentTimeMillis())
    }

    private fun startSpeedTest() {
        if (test != null) return
        val path = getString(if (CableState.current.phase == CableState.Phase.ONLINE) R.string.speed_via_cable else R.string.speed_via_wifi)
        userCancelled = false
        failed = false
        latencyMs = 0
        downMbps = 0.0
        val t = SpeedTest { st, value -> runOnUiThread { onProgress(st, value) } }
        test = t
        side.visibility = View.GONE
        detailsButton.visibility = View.GONE
        verdict.visibility = View.GONE
        bar.visibility = View.VISIBLE
        steps.visibility = View.VISIBLE
        bar.fraction = 0f
        testButton.text = getString(R.string.speed_cancel)
        testButton.requestFocus()
        onProgress(SpeedTest.Stage.LATENCY, 0.0)
        render(CableState.current)
        bar.post(barTicker)
        Thread {
            val r = runCatching { t.run() }
            runOnUiThread {
                test = null
                stage = null
                r.onSuccess { save(it, path) }
                failed = r.isFailure && !userCancelled
                if (!isFinishing) {
                    showResult()
                    render(CableState.current)
                    testButton.requestFocus()
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun cancelSpeedTest() {
        userCancelled = true
        test?.cancel()
        testButton.text = getString(R.string.speed_cancelling)
    }

    private fun onProgress(st: SpeedTest.Stage, value: Double) {
        if (test == null) return
        if (st != stage) {
            stage = st
            stageAt = SystemClock.elapsedRealtime()
        }
        when (st) {
            SpeedTest.Stage.LATENCY -> {
                if (value > 0) latencyMs = value.toLong()
                heroLabel.text = getString(R.string.speed_latency_running)
                heroNum.text = if (latencyMs > 0) "$latencyMs" else "—"
                heroUnit.text = if (latencyMs > 0) "ms" else ""
            }
            SpeedTest.Stage.DOWNLOAD, SpeedTest.Stage.UPLOAD -> {
                if (st == SpeedTest.Stage.DOWNLOAD) downMbps = value
                val (n, u) = SpeedMath.parts(value)
                heroLabel.text = getString(if (st == SpeedTest.Stage.DOWNLOAD) R.string.speed_down_running else R.string.speed_up_running)
                heroNum.text = n
                heroUnit.text = u
            }
        }
        paintSteps(st)
    }

    private fun paintSteps(st: SpeedTest.Stage) {
        fun step(v: TextView, label: String, done: String?, on: Boolean) {
            v.text = when {
                done != null -> "✓ $label $done"
                on -> "● $label"
                else -> "○ $label"
            }
            v.setTextColor(if (done != null) OK else if (on) TX else DIM)
        }
        val order = st.ordinal
        step(stepLat, getString(R.string.speed_latency), if (order > 0 && latencyMs > 0) getString(R.string.speed_ms, latencyMs) else null, order == 0)
        step(stepDown, getString(R.string.speed_download), if (order > 1) SpeedMath.format(downMbps) else null, order == 1)
        step(stepUp, getString(R.string.speed_upload), null, order == 2)
    }

    /** Andamento estimado pelo tempo: latência ~5%, download e upload ~47% cada (9 s cada). */
    private fun progressFraction(): Float {
        val st = stage ?: return 0f
        val t = ((SystemClock.elapsedRealtime() - stageAt).toFloat() / SpeedTest.DURATION_MS).coerceIn(0f, 1f)
        return when (st) {
            SpeedTest.Stage.LATENCY -> 0.05f * (t * 4).coerceAtMost(1f)
            SpeedTest.Stage.DOWNLOAD -> 0.05f + 0.47f * t
            SpeedTest.Stage.UPLOAD -> 0.52f + 0.48f * t
        }
    }

    private fun prefs() = getSharedPreferences("speed", MODE_PRIVATE)

    private fun save(r: SpeedTest.Result, path: String) = prefs().edit()
        .putFloat("down", r.downMbps.toFloat()).putFloat("up", r.upMbps.toFloat()).putLong("lat", r.latencyMs)
        .putString("path", path).putLong("at", System.currentTimeMillis()).apply()

    /** Barra de andamento arredondada com degradê azul. */
    private class BarView(ctx: Context) : View(ctx) {
        var fraction = 0f
            set(v) { field = v; invalidate() }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BTN }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        override fun onDraw(c: Canvas) {
            val h = height.toFloat()
            r.set(0f, 0f, width.toFloat(), h)
            c.drawRoundRect(r, h / 2, h / 2, track)
            if (fraction <= 0f) return
            r.right = (width * fraction).coerceAtLeast(h)
            fill.shader = LinearGradient(0f, 0f, r.right, 0f, ACC, ACC2, Shader.TileMode.CLAMP)
            c.drawRoundRect(r, h / 2, h / 2, fill)
        }
    }

    private companion object {
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val LONG_VALUE = 22
        // Cores do desenho aprovado (docs/propostas/status-e-rede.html).
        val BG = Color.rgb(0x0D, 0x0F, 0x14)
        val TX = Color.rgb(0xE8, 0xEA, 0xED)
        val MUTED = Color.rgb(0x9A, 0xA3, 0xB2)
        val DIM = Color.rgb(0x5C, 0x65, 0x74)
        val OK = Color.rgb(0x3D, 0xDC, 0x84)
        val WARN = Color.rgb(0xFF, 0xB7, 0x4D)
        val BAD = Color.rgb(0xFF, 0x6B, 0x6B)
        val ACC = Color.rgb(0x4D, 0xA3, 0xFF)
        val ACC2 = Color.rgb(0x8F, 0xD0, 0xFF)
        val CARD = Color.rgb(0x1A, 0x1F, 0x28)
        val LINE = Color.rgb(0x2A, 0x31, 0x40)
        val BTN = Color.rgb(0x23, 0x2A, 0x35)
        val BTN_TX = Color.rgb(0xC9, 0xCE, 0xD8)
    }
}
