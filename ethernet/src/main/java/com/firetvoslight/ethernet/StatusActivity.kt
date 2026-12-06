package com.firetvoslight.ethernet

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Tela de status, só leitura. Aberta pelos Ajustes do TV Light; nada para apertar. */
class StatusActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var lines: TextView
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
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((96 * dp).toInt(), (48 * dp).toInt(), (96 * dp).toInt(), (48 * dp).toInt())
            addView(title)
            addView(lines)
        })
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
        super.onStop()
    }

    private fun render(s: CableState.Snapshot) {
        val (headline, ok) = StatusText.headline(s)
        title.text = headline
        title.setTextColor(getColor(if (ok) R.color.ok else R.color.warn))
        lines.text = StatusText.details(s).joinToString("\n")
    }
}
