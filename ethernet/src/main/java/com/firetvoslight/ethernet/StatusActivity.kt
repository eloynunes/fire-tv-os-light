package com.firetvoslight.ethernet

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tela de status, aberta pelos Ajustes do TV Light. O único botão é o teste de velocidade (roda só quando pedido). */
class StatusActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var lines: TextView
    private lateinit var speedButton: Button
    private lateinit var speedText: TextView
    @Volatile private var test: SpeedTest? = null
    private val listener: (CableState.Snapshot) -> Unit = { s -> runOnUiThread { render(s) } }
    private val ticker = object : Runnable {
        override fun run() { render(CableState.current); title.postDelayed(this, 2000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        title = TextView(this).apply {
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
        }
        lines = TextView(this).apply {
            textSize = 20f
            setTextColor(getColor(R.color.muted))
            setLineSpacing(8 * dp, 1f)
            setPadding(0, (24 * dp).toInt(), 0, 0)
        }
        speedText = TextView(this).apply {
            textSize = 20f
            setTextColor(getColor(R.color.muted))
            setLineSpacing(8 * dp, 1f)
            setPadding(0, (16 * dp).toInt(), 0, 0)
            text = lastResultText()
        }
        speedButton = Button(this).apply {
            text = getString(R.string.speed_run)
            textSize = 20f
            isAllCaps = false
            setOnClickListener { startSpeedTest() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((96 * dp).toInt(), (48 * dp).toInt(), (96 * dp).toInt(), (48 * dp).toInt())
            addView(title)
            addView(lines)
            addView(speedButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (32 * dp).toInt() })
            addView(speedText)
        })
        speedButton.requestFocus()
        CableService.start(this)
    }

    override fun onStart() {
        super.onStart()
        CableState.addListener(listener)
        ticker.run()
    }

    override fun onStop() {
        CableState.removeListener(listener)
        title.removeCallbacks(ticker)
        test?.cancel()
        super.onStop()
    }

    // ---------- teste de velocidade ----------

    private fun startSpeedTest() {
        if (test != null) return
        val path = if (CableState.current.phase == CableState.Phase.ONLINE) getString(R.string.speed_via_cable) else getString(R.string.speed_via_wifi)
        val t = SpeedTest { stage, mbps ->
            runOnUiThread {
                speedText.text = when (stage) {
                    SpeedTest.Stage.LATENCY -> getString(R.string.speed_latency_running)
                    SpeedTest.Stage.DOWNLOAD -> getString(R.string.speed_down_running, SpeedMath.format(mbps))
                    SpeedTest.Stage.UPLOAD -> getString(R.string.speed_up_running, SpeedMath.format(mbps))
                }
            }
        }
        test = t
        speedButton.isEnabled = false
        speedButton.text = getString(R.string.speed_running)
        Thread {
            val r = runCatching { t.run() }
            runOnUiThread {
                test = null
                speedButton.isEnabled = true
                speedButton.text = getString(R.string.speed_again)
                speedButton.requestFocus()
                r.onSuccess { save(it, path) }
                speedText.text = r.fold({ lastResultText() }, { getString(R.string.speed_failed) })
            }
        }.apply { isDaemon = true; start() }
    }

    private fun prefs() = getSharedPreferences("speed", MODE_PRIVATE)

    private fun save(r: SpeedTest.Result, path: String) = prefs().edit()
        .putFloat("down", r.downMbps.toFloat()).putFloat("up", r.upMbps.toFloat()).putLong("lat", r.latencyMs)
        .putString("path", path).putLong("at", System.currentTimeMillis()).apply()

    private fun lastResultText(): String {
        val p = prefs()
        val at = p.getLong("at", 0L)
        if (at == 0L) return getString(R.string.speed_never)
        val whenText = SimpleDateFormat("dd/MM HH:mm", Locale.forLanguageTag("pt-BR")).format(Date(at))
        return getString(
            R.string.speed_result,
            SpeedMath.format(p.getFloat("down", 0f).toDouble()), SpeedMath.format(p.getFloat("up", 0f).toDouble()),
            p.getLong("lat", 0L), p.getString("path", ""), whenText,
        )
    }

    private fun render(s: CableState.Snapshot) {
        val (headline, ok) = StatusText.headline(s)
        title.text = headline
        title.setTextColor(getColor(if (ok) R.color.ok else R.color.warn))
        lines.text = StatusText.details(s).joinToString("\n")
    }
}
