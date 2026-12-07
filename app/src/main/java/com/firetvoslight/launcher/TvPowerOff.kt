package com.firetvoslight.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
    private const val URL_BASE = "https://api-v3.voicemonkey.io/trigger"
    private const val TIMEOUT_MS = 8000

    /** Há token e gatilho guardados. */
    fun configured(ctx: Context): Boolean {
        importFile(ctx)
        val p = prefs(ctx)
        return !p.getString("token", null).isNullOrEmpty() && !p.getString("device", null).isNullOrEmpty()
    }

    /** Aciona o gatilho. BLOQUEANTE: chamar fora da thread principal. true = Voice Monkey aceitou. */
    fun trigger(ctx: Context): Boolean {
        if (!configured(ctx)) return false
        val p = prefs(ctx)
        val q = "token=" + enc(p.getString("token", "")!!) + "&device=" + enc(p.getString("device", "")!!)
        var c: HttpURLConnection? = null
        return try {
            c = URL("$URL_BASE?$q").openConnection() as HttpURLConnection
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "TVLight")
            val code = c.responseCode
            Log.i(TAG, "desligar TV: resposta $code")
            code == 200
        } catch (e: Exception) {
            Log.i(TAG, "desligar TV: falhou (${e.javaClass.simpleName})")
            false
        } finally {
            c?.disconnect()
        }
    }

    private fun importFile(ctx: Context) {
        val f = File(ctx.getExternalFilesDir(null) ?: return, FILE)
        if (!f.isFile) return
        try {
            val kv = f.readLines().mapNotNull { l ->
                val i = l.indexOf('=')
                if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
            }.toMap()
            val token = kv["token"]
            val device = kv["device"]
            if (!token.isNullOrEmpty() && !device.isNullOrEmpty()) {
                prefs(ctx).edit().putString("token", token).putString("device", device).apply()
                Log.i(TAG, "desligar TV: configuração recebida")
            }
        } catch (_: Exception) {
        } finally {
            f.delete()
        }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
