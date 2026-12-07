package com.firetvoslight.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.firetvoslight.launcher.core.AppEntry
import com.firetvoslight.launcher.core.HomeStatus
import com.firetvoslight.launcher.core.Arranged
import com.firetvoslight.launcher.core.KeyAction
import com.firetvoslight.launcher.core.KeyMap
import com.firetvoslight.launcher.core.Section
import com.firetvoslight.launcher.core.SleepTimer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A tela do launcher (cabeçalho, favoritos, grade). Usada pela MainActivity e pela cortina do botão Home;
 * o que muda entre as duas é o [Host] (abrir app, menus).
 */
class LauncherScreen(private val ctx: Context, private val host: Host) : LauncherRepo.Listener {

    interface Host {
        fun launch(e: AppEntry)
        fun options(section: Section, e: AppEntry)
        fun settings()
        /** Ícone de rede da home: abre a tela Rede por cabo (velocidade e detalhes). */
        fun network()
    }

    private val repo = LauncherRepo
    private val dm = ctx.resources.displayMetrics
    private val dp = dm.density
    val columns = if (dm.widthPixels / dp < 700) 4 else COLUMNS
    private val gap = (GAP_DP * dp).toInt()
    private val pad = (PAD_DP * dp).toInt()
    private val gridW = (dm.widthPixels - 2 * pad - (columns - 1) * gap) / columns
    private val favW = (dm.widthPixels - 2 * pad - 3 * gap) / 4
    private val icons = repo.icons(favW, favW * 9 / 16)

    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var weatherItem: StatusItem
    private lateinit var timerItem: StatusItem
    private lateinit var batteryItem: StatusItem
    private lateinit var netItem: StatusItem
    private lateinit var favScroll: HorizontalScrollView
    private lateinit var favRow: LinearLayout
    private lateinit var favEmpty: TextView
    private lateinit var grid: GridLayout
    private lateinit var appsEmpty: TextView
    val root: View = build()

    var arranged = Arranged(emptyList(), emptyList(), 0)
        private set
    private val tiles = HashMap<String, TileView>()
    private val tileEntries = HashMap<String, AppEntry>()
    private var reusable: Pair<HashMap<String, TileView>, HashMap<String, AppEntry>>? = null
    private var moving: Pair<Section, String>? = null
    val isMoving get() = moving != null
    val isEmpty get() = tiles.isEmpty()

    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR"))

    // ---------- construção ----------

    private fun build(): View {
        val root = FrameLayout(ctx)
        // Fundo estilo Apple: brilho suave vindo do canto de cima à esquerda, escurecendo para baixo.
        // Gradiente desenhado uma vez num bitmap pequeno e esticado (sem shader radial ao vivo a cada quadro).
        root.background = BitmapDrawable(ctx.resources, background(dm.widthPixels, dm.heightPixels))
        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            clipChildren = false
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(pad, (40 * dp).toInt(), pad, (40 * dp).toInt())
        }

        // Topo estilo tela de bloqueio do iPhone: hora grande e fina à esquerda, data embaixo,
        // status (clima, timer, bateria, rede) em pílulas de vidro no canto direito.
        val header = LinearLayout(ctx).apply { gravity = Gravity.TOP }
        val clockBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // Hora em negrito, como a tela de bloqueio do iPhone.
        clock = text("", 80f, Typeface.create("sans-serif", Typeface.BOLD), 1f).apply {
            letterSpacing = -0.03f
            includeFontPadding = false
        }
        date = text("", 19f, Typeface.create("sans-serif-medium", Typeface.NORMAL), 0.66f)
        clockBox.addView(clock, LinearLayout.LayoutParams(WRAP, WRAP))
        clockBox.addView(date, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = (8 * dp).toInt() })
        header.addView(clockBox, LinearLayout.LayoutParams(0, WRAP, 1f))
        // Timer e rede podem ser selecionados (seta para cima a partir dos favoritos). Somem se não houver dado.
        // Duas linhas alinhadas à direita: clima e bateria em cima; embaixo os dois que se pode selecionar, rede e timer.
        val statusBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END; clipChildren = false; clipToPadding = false }
        val gapPx = (CHIP_GAP_DP * dp).toInt()
        fun line(top: Boolean) = LinearLayout(ctx).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }.also {
            statusBox.addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END; if (!top) topMargin = gapPx })
        }
        val upper = line(top = true)
        val lower = line(top = false)
        fun chip(row: LinearLayout, onClick: (() -> Unit)?, first: Boolean = false) = StatusItem(onClick).also {
            row.addView(it.view, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (!first) marginStart = gapPx })
        }
        weatherItem = chip(upper, null, first = true)
        batteryItem = chip(upper, null)
        netItem = chip(lower, { host.network() }, first = true)
        timerItem = chip(lower, { SleepTimerController.cycle(ctx); showTimer() })
        header.addView(statusBox, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = (10 * dp).toInt() })
        col.addView(header)

        col.addView(sectionLabel(R.string.favorites))
        favScroll = HorizontalScrollView(ctx).apply {
            clipChildren = false
            clipToPadding = false
            isHorizontalScrollBarEnabled = false
            // Folga para o zoom do foco não ser cortado.
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
        }
        favRow = LinearLayout(ctx).apply { clipChildren = false; clipToPadding = false }
        favScroll.addView(favRow)
        col.addView(favScroll)
        favEmpty = text(ctx.getString(R.string.favorites_empty), 14f, Typeface.DEFAULT, 0.55f).apply {
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            visibility = View.GONE
        }
        col.addView(favEmpty)

        col.addView(sectionLabel(R.string.apps))
        grid = GridLayout(ctx).apply {
            columnCount = columns
            clipChildren = false
            clipToPadding = false
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        col.addView(grid)
        appsEmpty = text(ctx.getString(R.string.apps_empty), 14f, Typeface.DEFAULT, 0.55f).apply { visibility = View.GONE }
        col.addView(appsEmpty)
        col.addView(text(ctx.getString(R.string.hint), 12f, Typeface.DEFAULT, 0.4f).apply {
            setPadding(0, (16 * dp).toInt(), 0, 0)
        })

        scroll.addView(col)
        root.addView(scroll)
        return root
    }

    private fun background(sw: Int, sh: Int): Bitmap = bgCache ?: run {
        val w = BG_W
        val h = (BG_W * sh.toFloat() / sw).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val g = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(Color.rgb(0x2A, 0x31, 0x42), Color.rgb(0x12, 0x14, 0x1B), Color.rgb(0x08, 0x08, 0x0B))
            setGradientCenter(0.15f, 0f)
            gradientRadius = w * 1.1f
            setBounds(0, 0, w, h)
        }
        g.draw(Canvas(bmp))
        bmp.also { bgCache = it }
    }

    private fun text(s: String, sp: Float, tf: Typeface, a: Float) = TextView(ctx).apply {
        text = s
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = tf
        alpha = a
    }

    private fun sectionLabel(res: Int) =
        text(ctx.getString(res), 15f, Typeface.create("sans-serif-medium", Typeface.NORMAL), 0.7f).apply {
            setPadding(0, (22 * dp).toInt(), 0, 0)
        }

    fun updateClock() {
        val now = Date()
        clock.text = clockFmt.format(now)
        date.text = dateFmt.format(now).replaceFirstChar { it.uppercase() }
        showTimer()
    }

    /** Timer para desligar: "Timer" quando desligado, minutos restantes quando ligado. */
    fun showTimer() {
        val left = SleepTimerController.endAt(ctx)?.let { SleepTimer.minutesLeft(it, System.currentTimeMillis()) } ?: 0
        if (left > 0) timerItem.show(R.drawable.ic_st_timer, ctx.getString(R.string.st_timer_on, left), ctx.getString(R.string.cd_timer_on, left), false)
        else timerItem.show(R.drawable.ic_st_timer, ctx.getString(R.string.st_timer_off), ctx.getString(R.string.cd_timer_off), false)
    }

    fun showStatus(st: StatusMonitor.State) {
        val w = st.weather
        if (w == null) weatherItem.hide()
        else weatherItem.show(WeatherIcons.iconRes(w), ctx.getString(R.string.st_weather, w.tempC), ctx.getString(R.string.cd_weather, w.tempC), false)
        val b = st.battery
        if (b == null) batteryItem.hide() else batteryItem.show(
            R.drawable.ic_st_remote,
            if (b.low) ctx.getString(R.string.st_battery_low, b.percent) else ctx.getString(R.string.st_battery, b.percent),
            ctx.getString(R.string.cd_battery, b.percent), b.low,
        )
        when (val n = st.net) {
            null -> netItem.hide()
            HomeStatus.Net.Cable -> netItem.show(R.drawable.ic_st_cable, ctx.getString(R.string.st_cable), ctx.getString(R.string.cd_cable), false)
            is HomeStatus.Net.Wifi -> netItem.show(
                when (n.bars) { 1 -> R.drawable.ic_st_wifi_1; 2 -> R.drawable.ic_st_wifi_2; else -> R.drawable.ic_st_wifi_3 },
                ctx.getString(R.string.st_wifi), ctx.getString(R.string.cd_wifi, n.bars), false,
            )
            HomeStatus.Net.Offline -> netItem.show(R.drawable.ic_st_offline, ctx.getString(R.string.st_offline), ctx.getString(R.string.st_offline), true)
        }
    }

    /** Pílula de vidro com ícone e texto; âmbar quando pede atenção. Focada: branca com texto preto, um pouco maior. */
    private inner class StatusItem(private val onClick: (() -> Unit)?) {
        private val icon = ImageView(ctx)
        private val label = text("", 17f, Typeface.create("sans-serif-medium", Typeface.NORMAL), 1f)
        private var color = CHIP_TEXT
        private val drawables = HashMap<Int, android.graphics.drawable.Drawable>()
        private var curRes = 0
        private var curText: String? = null
        private var curDesc: String? = null
        private val bg = GradientDrawable().apply {
            cornerRadius = 100 * dp
            setColor(CHIP_BG)
            setStroke(maxOf(1, dp.toInt()), CHIP_EDGE)
        }
        val view = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            val size = (22 * dp).toInt()
            addView(icon, LinearLayout.LayoutParams(size, size).apply { marginEnd = (8 * dp).toInt() })
            addView(label)
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (19 * dp).toInt(), (10 * dp).toInt())
            background = bg
            if (onClick != null) {
                isFocusable = true
                setOnClickListener { onClick.invoke() }
                setOnFocusChangeListener { v, has ->
                    bg.setColor(if (has) Color.WHITE else CHIP_BG)
                    v.animate().scaleX(if (has) 1.06f else 1f).scaleY(if (has) 1.06f else 1f).setDuration(120).start()
                    paint()
                }
            }
        }

        fun show(iconRes: Int, s: String, description: String, warn: Boolean) {
            val c = if (warn) WARN else CHIP_TEXT
            if (iconRes == curRes && s == curText && description == curDesc && c == color && view.visibility == View.VISIBLE) return
            color = c
            if (iconRes != curRes) {
                // Vetor inflado uma vez por recurso; o timer atualiza todo minuto.
                @Suppress("DEPRECATION")
                icon.setImageDrawable(drawables.getOrPut(iconRes) { ctx.resources.getDrawable(iconRes) })
                curRes = iconRes
            }
            if (s != curText) { label.text = s; curText = s }
            if (description != curDesc) { view.contentDescription = description; curDesc = description }
            paint()
            view.visibility = View.VISIBLE
        }

        private fun paint() {
            val c = if (view.hasFocus()) Color.BLACK else color
            icon.setColorFilter(c, PorterDuff.Mode.SRC_IN) // SRC_IN respeita a transparência da cor
            label.setTextColor(c)
        }

        fun hide() {
            // Some com o foco junto: devolve aos favoritos em vez de deixá-lo num item invisível.
            val had = view.hasFocus()
            view.visibility = View.GONE
            if (had) focus(null)
        }
    }

    // ---------- dados ----------

    override fun onRepo(listChanged: Boolean) {
        if (listChanged || tiles.isEmpty()) render(focusedTag())
        // Ícones sem cache em disco (ou desatualizados) agora podem ser carregados com o ActivityInfo.
        for (t in tiles.values) {
            val key = t.boundKey ?: continue
            if (!icons.hasIcon(key)) icons.bind(key, repo.infos[key], t)
        }
    }

    override fun onIconsCleared() {
        tiles.values.forEach { it.clearIcon() }
    }

    fun rebindIcons() {
        for (i in 0 until favRow.childCount) rebind(favRow.getChildAt(i))
        for (i in 0 until grid.childCount) rebind(grid.getChildAt(i))
    }

    private fun rebind(v: View) {
        @Suppress("UNCHECKED_CAST")
        val tag = v.tag as? Pair<Section, String> ?: return
        icons.bind(tag.second, repo.infos[tag.second], v as TileView)
    }

    fun render(focus: Pair<Section, String>?) {
        arranged = repo.state.arrange(repo.installed)
        // Reaproveita os cartões cujo app não mudou (só reordena), em vez de recriar todos.
        val old = HashMap(tiles)
        val oldEntries = HashMap(tileEntries)
        tiles.clear()
        tileEntries.clear()
        reusable = old to oldEntries
        favRow.removeAllViews()
        grid.removeAllViews()
        for (e in arranged.favorites) addTile(Section.FAVORITES, e)
        for (e in arranged.apps) addTile(Section.APPS, e)
        addSettingsTile()
        reusable = null

        val noFav = arranged.favorites.isEmpty()
        favScroll.visibility = if (noFav) View.GONE else View.VISIBLE
        favEmpty.visibility = if (noFav) View.VISIBLE else View.GONE
        appsEmpty.visibility = if (arranged.apps.isEmpty()) View.VISIBLE else View.GONE
        focus(focus)
    }

    /** Foca o item [tag]; sem ele (ou se sumiu), o primeiro favorito. */
    fun focus(tag: Pair<Section, String>?) {
        val target = tag?.let { tiles[id(it.first, it.second)] } ?: favRow.getChildAt(0) ?: grid.getChildAt(0)
        target?.requestFocus()
    }

    fun focusedTag(): Pair<Section, String>? {
        @Suppress("UNCHECKED_CAST")
        return root.findFocus()?.tag as? Pair<Section, String>
    }

    private fun addTile(section: Section, e: AppEntry) {
        val big = section == Section.FAVORITES
        val w = if (big) favW else gridW
        val tid = id(section, e.key)
        val prev = reusable?.let { (ts, es) -> if (es[tid] == e) ts[tid] else null }
        val t = prev ?: TileView(ctx, e.label, w, w * 9 / 16, dp).also {
            it.contentDescription = ctx.getString(if (big) R.string.cd_favorite else R.string.cd_app, e.label)
            it.tag = section to e.key
            it.setOnClickListener { host.launch(e) }
            it.setOnLongClickListener { host.options(section, e); true }
        }
        if (prev == null || t.boundKey == null) icons.bind(e.key, repo.infos[e.key], t)
        tiles[tid] = t
        tileEntries[tid] = e
        if (big) {
            favRow.addView(t, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = gap })
        } else {
            grid.addView(t, GridLayout.LayoutParams().apply { setMargins(0, 0, gap, gap) })
        }
    }

    private fun addSettingsTile() {
        val label = ctx.getString(R.string.settings)
        val t = TileView(ctx, label, gridW, gridW * 9 / 16, dp)
        t.contentDescription = label
        // Banner próprio (vetor desenhado no tamanho do cartão): arte no cartão todo, nome embaixo no foco.
        @Suppress("DEPRECATION")
        val art = ctx.resources.getDrawable(R.drawable.ic_settings_banner)
        val h = gridW * 9 / 16
        val bmp = android.graphics.Bitmap.createBitmap(gridW, h, android.graphics.Bitmap.Config.ARGB_8888)
        art.setBounds(0, 0, gridW, h); art.draw(android.graphics.Canvas(bmp))
        t.setIcon(android.graphics.drawable.BitmapDrawable(ctx.resources, bmp), true)
        t.setOnClickListener { host.settings() }
        grid.addView(t, GridLayout.LayoutParams().apply { setMargins(0, 0, gap, gap) })
    }

    // ---------- teclas / mover ----------

    /** Opções (☰) no item focado. Retorna true se a tecla foi tratada. */
    fun handleOptionsKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val tag = focusedTag()
            val e = tag?.let { t -> repo.installed.firstOrNull { it.key == t.second } }
            if (tag != null && e != null) host.options(tag.first, e)
        }
        return true
    }

    fun startMove(section: Section, key: String) {
        moving = section to key
        tiles[id(section, key)]?.setMoving(true)
    }

    fun finishMove() {
        val m = moving ?: return
        moving = null
        tiles[id(m.first, m.second)]?.setMoving(false)
        repo.store.save(repo.state)
    }

    /** Em modo mover, consome todas as teclas. */
    fun handleMoveKey(event: KeyEvent): Boolean {
        val m = moving ?: return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (val action = KeyMap.map(event.keyCode)) {
                KeyAction.SELECT, KeyAction.BACK, KeyAction.OPTIONS -> finishMove()
                else -> {
                    val d = KeyMap.moveDelta(action, m.first, columns)
                    if (d != 0) moveBy(m, d)
                }
            }
        }
        return true
    }

    private fun moveBy(m: Pair<Section, String>, delta: Int) {
        val (section, key) = m
        val parent: ViewGroup = if (section == Section.FAVORITES) favRow else grid
        val visible = (if (section == Section.FAVORITES) arranged.favorites else arranged.apps).map { it.key }
        val from = visible.indexOf(key)
        val to = repo.state.move(section, visible, key, delta)
        if (to < 0 || to == from) return
        arranged = repo.state.arrange(repo.installed)
        val tile = tiles[id(section, key)] ?: return
        // Reposiciona só a view movida em vez de reconstruir a tela.
        parent.removeView(tile)
        parent.addView(tile, to, tile.layoutParams)
        tile.requestFocus()
        tile.setMoving(true)
    }

    private fun id(s: Section, key: String) = "${s.name}:$key"

    private companion object {
        const val BG_W = 480
        var bgCache: Bitmap? = null
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val COLUMNS = 5
        const val PAD_DP = 56
        const val GAP_DP = 22
        val CHIP_TEXT = Color.argb(0xD9, 0xFF, 0xFF, 0xFF)
        val CHIP_BG = Color.argb(0x17, 0xFF, 0xFF, 0xFF)
        val CHIP_EDGE = Color.argb(0x14, 0xFF, 0xFF, 0xFF)
        val WARN = Color.rgb(0xFF, 0xB7, 0x4D)
        const val CHIP_GAP_DP = 14
    }
}
