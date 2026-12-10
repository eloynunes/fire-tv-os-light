package com.firetvoslight.launcher

import android.content.Context
import android.util.Log
import com.firetvoslight.launcher.core.TvOffConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Desliga a TV pelo mesmo caminho do "Alexa, desligue a TV": aciona um gatilho do Voice Monkey, que dispara
 * uma rotina da Alexa; a Alexa manda o Fire TV desligar a TV pelo HDMI (CEC).
 *
 * O token e o ID do gatilho são do dono do aparelho: nunca entram no código nem no git. Chegam por um arquivo
 * `tv-off.txt` (linhas `token=...` e `device=...`) posto pelo ADB na pasta do app; o app copia para as
 * preferências privadas e apaga o arquivo.
 */
object TvPowerOff {
    private const val TAG = "TVLight"
    private const val PREFS = "tv_off"
    private const val FILE = "tv-off.txt"
    /** Gatilho de LIGAR (mesmo token): arquivo `tv-on.txt` com a linha `device=...`. */
    private const val ON_FILE = "tv-on.txt"
    private const val HDMI_PLUGGED = "android.intent.action.HDMI_PLUGGED"
    private const val TIMEOUT_MS = 8000
    private const val ATTEMPTS = 3
    private const val RETRY_DELAY_MS = 3000L

    /** Há token e gatilho guardados. */
    fun configured(ctx: Context): Boolean {
        importFile(ctx)
        val p = prefs(ctx)
        return !p.getString("token", null).isNullOrEmpty() && !p.getString("device", null).isNullOrEmpty()
    }

    /**
     * Aciona o gatilho. BLOQUEANTE: chamar fora da thread principal. true = Voice Monkey aceitou.
     * Sem conexão (Wi‑Fi voltando) ou erro do servidor: tenta de novo, até [ATTEMPTS] vezes.
     */
    fun trigger(ctx: Context): Boolean {
        if (!configured(ctx)) return false
        return fire(ctx, prefs(ctx).getString("device", "")!!)
    }

    /** Há gatilho de LIGAR guardado (e o token do desligar). */
    fun onConfigured(ctx: Context): Boolean {
        configured(ctx)
        importOnFile(ctx)
        val p = prefs(ctx)
        return !p.getString("token", null).isNullOrEmpty() && !p.getString("device_on", null).isNullOrEmpty()
    }

    /** Aciona o gatilho de LIGAR. BLOQUEANTE, como [trigger]. */
    fun triggerOn(ctx: Context): Boolean {
        if (!onConfigured(ctx)) return false
        return fire(ctx, prefs(ctx).getString("device_on", "")!!)
    }

    /**
     * TV ligada? Lê o último aviso HDMI_PLUGGED (fixo, sem receptor): a Sony de referência some do HDMI
     * cerca de 1 s depois de desligar e volta ao ligar (09/12). null = o Fire não informou.
     */
    fun tvOn(ctx: Context): Boolean? = runCatching {
        ctx.applicationContext.registerReceiver(null, android.content.IntentFilter(HDMI_PLUGGED))
            ?.takeIf { it.hasExtra("state") }?.getBooleanExtra("state", false)
    }.getOrNull()

    private fun fire(ctx: Context, device: String): Boolean {
        val url = TvOffConfig.triggerUrl(TvOffConfig.Config(prefs(ctx).getString("token", "")!!, device))
        for (attempt in 1..ATTEMPTS) {
            val code = request(ctx.applicationContext, url)
            if (code == 200) return true
            if (!TvOffConfig.shouldRetry(code) || attempt == ATTEMPTS) break
            Thread.sleep(RETRY_DELAY_MS)
        }
        return false
    }

    private fun request(ctxApp: Context, url: String): Int? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "TVLight")
            try {
                c.connect()
            } catch (e: Exception) {
                Log.i(TAG, "Voice Monkey: sem conexão (${e.javaClass.simpleName})")
                TimerLog.add(ctxApp, "Voice Monkey: sem conexão (${e.javaClass.simpleName})")
                return TvOffConfig.CONNECT_FAILED
            }
            c.responseCode.also { Log.i(TAG, "Voice Monkey: resposta $it"); TimerLog.add(ctxApp, "Voice Monkey: resposta $it") }
        } catch (e: Exception) {
            Log.i(TAG, "Voice Monkey: falhou (${e.javaClass.simpleName})")
            TimerLog.add(ctxApp, "Voice Monkey: sem resposta (${e.javaClass.simpleName})")
            null
        } finally {
            c?.disconnect()
        }
    }

    private fun importFile(ctx: Context) {
        val f = File(ctx.getExternalFilesDir(null) ?: return, FILE)
        if (!f.isFile) return
        try {
            TvOffConfig.parse(f.readLines())?.let {
                prefs(ctx).edit().putString("token", it.token).putString("device", it.device).apply()
                Log.i(TAG, "desligar TV: configuração recebida")
            }
        } catch (_: Exception) {
        } finally {
            f.delete()
        }
    }

    private fun importOnFile(ctx: Context) {
        val f = File(ctx.getExternalFilesDir(null) ?: return, ON_FILE)
        if (!f.isFile) return
        try {
            TvOffConfig.parseDevice(f.readLines())?.let {
                prefs(ctx).edit().putString("device_on", it).apply()
                Log.i(TAG, "ligar TV: configuração recebida")
            }
        } catch (_: Exception) {
        } finally {
            f.delete()
        }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
