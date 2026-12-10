package com.firetvoslight.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.firetvoslight.launcher.core.RemoteKey
import com.firetvoslight.launcher.core.SystemStart

/**
 * Acompanha o registro do sistema (precisa de READ_LOGS, dada uma vez por adb). Duas leituras, cada uma filtrada
 * no próprio logcat:
 * - aberturas de tela do ActivityManager: o TV Light reage aos botões Home e TV ao vivo antes de a tela mudar;
 * - teclas anotadas pelo controle de aparelhos da Amazon: único jeito de ver o botão do microfone.
 * Nada é guardado nem enviado. Sem a permissão, não faz nada.
 */
class SystemLogWatcher(
    private val ctx: Context,
    private val onStart: (SystemStart.Kind) -> Unit,
    private val onKey: (String) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val procs = java.util.concurrent.CopyOnWriteArrayList<Process>()
    @Volatile private var running = false
    @Volatile private var startsAlive = false

    /** Lendo as aberturas de tela (com a permissão e sem ter desistido). */
    val active: Boolean get() = running && startsAlive

    val available: Boolean
        get() = ctx.checkPermission(android.Manifest.permission.READ_LOGS, android.os.Process.myPid(), android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (running || !available) return
        running = true
        startsAlive = true
        follow("tvlight-logcat", listOf("-b", "system", "ActivityManager:I"), { startsAlive = false }) { line ->
            SystemStart.parse(line)?.let { k -> main.post { onStart(k) } }
        }
        follow("tvlight-keys", listOf("-b", "main", "${RemoteKey.LOG_TAG}:I"), {}) { line ->
            RemoteKey.pressed(line)?.let { k -> main.post { onKey(k) } }
        }
        Log.i(TAG, "registro do sistema: acompanhando")
    }

    private fun follow(name: String, filter: List<String>, onGiveUp: () -> Unit, onLine: (String) -> Unit) {
        Thread({
            var failures = 0
            while (running && failures < 5) {
                var p: Process? = null
                try {
                    // -T <agora>: só o que acontecer daqui para frente ("-T 1" repetia a última linha antiga).
                    val since = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
                    val args = listOf("logcat") + filter.take(2) + listOf("-v", "brief", "-T", since) + filter.drop(2) + "*:S"
                    p = ProcessBuilder(args).redirectErrorStream(true).start()
                    procs += p
                    p.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (!running) break
                            failures = 0 // está lendo: só falhas seguidas contam
                            onLine(line)
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "logcat: $t")
                } finally {
                    p?.let { procs -= it }
                }
                if (running) { failures++; Thread.sleep(1000) }
            }
            onGiveUp()
        }, name).apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        procs.forEach { it.destroy() }
        procs.clear()
    }

    private companion object { const val TAG = "TVLight" }
}
