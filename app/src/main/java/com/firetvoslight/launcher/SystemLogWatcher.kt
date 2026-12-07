package com.firetvoslight.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.firetvoslight.launcher.core.SystemStart

/**
 * Acompanha as aberturas de tela no registro do sistema (precisa de READ_LOGS, dada uma vez por adb).
 * Assim o TV Light reage ao botão milissegundos depois do aperto, antes de a tela mudar.
 * Só lê as linhas "START" do ActivityManager; nada é guardado nem enviado. Sem a permissão, não faz nada.
 */
class SystemLogWatcher(private val ctx: Context, private val onStart: (SystemStart.Kind) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var proc: Process? = null
    @Volatile private var running = false

    /** Lendo o registro (com a permissão e sem ter desistido). */
    val active: Boolean get() = running && proc != null

    val available: Boolean
        get() = ctx.checkPermission(android.Manifest.permission.READ_LOGS, android.os.Process.myPid(), android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (running || !available) return
        running = true
        Thread({
            var failures = 0
            while (running && failures < 5) {
                try {
                    // -T <agora>: só o que acontecer daqui para frente ("-T 1" repetia a última linha antiga).
                    // Filtro no próprio logcat: só ActivityManager.
                    val since = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
                    val p = ProcessBuilder("logcat", "-b", "system", "-v", "brief", "-T", since, "ActivityManager:I", "*:S")
                        .redirectErrorStream(true).start()
                    proc = p
                    p.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (!running) break
                            failures = 0 // está lendo: só falhas seguidas contam
                            SystemStart.parse(line)?.let { k -> main.post { onStart(k) } }
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "logcat: $t")
                }
                if (running) { failures++; Thread.sleep(1000) }
            }
            running = false
            proc = null
        }, "tvlight-logcat").apply { isDaemon = true; start() }
        Log.i(TAG, "registro do sistema: acompanhando")
    }

    fun stop() {
        running = false
        proc?.destroy()
        proc = null
    }

    private companion object { const val TAG = "TVLight" }
}
