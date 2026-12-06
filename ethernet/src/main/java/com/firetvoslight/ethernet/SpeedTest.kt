package com.firetvoslight.ethernet

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Teste de velocidade da internet pelos servidores públicos do Cloudflare (speed.cloudflare.com).
 * Não envia identificação nenhuma além do que qualquer HTTPS leva. O tráfego do próprio app passa pela VPN,
 * então, com o cabo no ar, mede o caminho do cabo; sem ele, o do Wi‑Fi.
 */
class SpeedTest(private val progress: (Stage, Double) -> Unit) {
    enum class Stage { LATENCY, DOWNLOAD, UPLOAD }

    data class Result(val downMbps: Double, val upMbps: Double, val latencyMs: Long)

    private val cancelled = AtomicBoolean(false)

    fun cancel() = cancelled.set(true)

    /** Bloqueante (~20 s). Lança IOException se não houver conexão. */
    fun run(): Result {
        val latency = latency()
        val down = throughput(Stage.DOWNLOAD) { counter, stop -> downloadLoop(counter, stop) }
        val up = throughput(Stage.UPLOAD) { counter, stop -> uploadLoop(counter, stop) }
        return Result(down, up, latency)
    }

    private fun latency(): Long {
        progress(Stage.LATENCY, 0.0)
        val samples = (0 until PINGS).map {
            check()
            val c = open("$BASE/__down?bytes=0")
            val t0 = System.nanoTime()
            try {
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                c.inputStream.use { it.readBytes() }
            } finally {
                c.disconnect()
            }
            (System.nanoTime() - t0) / 1_000_000
        }
        // A primeira inclui DNS e TLS: fica de fora.
        val ms = SpeedMath.median(samples.drop(1))
        progress(Stage.LATENCY, ms.toDouble()) // valor > 0 na etapa LATENCY = latência pronta
        return ms
    }

    /** [STREAMS] conexões em paralelo por [DURATION_MS]; conta só depois do aquecimento ([WARMUP_MS]). */
    private fun throughput(stage: Stage, loop: (AtomicLong, AtomicBoolean) -> Unit): Double {
        check()
        progress(stage, 0.0)
        val bytes = AtomicLong()
        val stop = AtomicBoolean(false)
        val errors = AtomicLong()
        val workers = (0 until STREAMS).map {
            Thread {
                while (!stop.get()) {
                    try {
                        loop(bytes, stop)
                    } catch (_: IOException) {
                        errors.incrementAndGet()
                        if (!stop.get()) Thread.sleep(200)
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        val t0 = System.nanoTime()
        Thread.sleep(WARMUP_MS)
        val b0 = bytes.get()
        val tw = System.nanoTime()
        var mbps = 0.0
        while ((System.nanoTime() - t0) / 1_000_000 < DURATION_MS && !cancelled.get()) {
            Thread.sleep(250)
            mbps = SpeedMath.mbps(bytes.get() - b0, System.nanoTime() - tw)
            progress(stage, mbps)
        }
        stop.set(true)
        workers.forEach { it.join(3000) }
        check()
        if (bytes.get() == 0L) throw IOException("sem resposta do servidor ($stage, ${errors.get()} erros)")
        return mbps
    }

    private fun downloadLoop(counter: AtomicLong, stop: AtomicBoolean) {
        val c = open("$BASE/__down?bytes=$CHUNK")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            c.inputStream.use { ins ->
                val buf = ByteArray(64 * 1024)
                while (!stop.get()) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    counter.addAndGet(n.toLong())
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun uploadLoop(counter: AtomicLong, stop: AtomicBoolean) {
        val c = open("$BASE/__up")
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(CHUNK)
            c.setRequestProperty("Content-Type", "application/octet-stream")
            val buf = ByteArray(64 * 1024)
            var left = CHUNK
            c.outputStream.use { out ->
                while (left > 0 && !stop.get()) {
                    val n = minOf(buf.size.toLong(), left).toInt()
                    out.write(buf, 0, n)
                    counter.addAndGet(n.toLong())
                    left -= n
                }
            }
            if (left == 0L) c.responseCode
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 8_000
        useCaches = false
    }

    private fun check() {
        if (cancelled.get()) throw IOException("cancelado")
    }

    companion object {
        private const val BASE = "https://speed.cloudflare.com"
        private const val PINGS = 6
        private const val STREAMS = 4
        private const val WARMUP_MS = 1_500L
        const val DURATION_MS = 9_000L
        private const val CHUNK = 25_000_000L
    }
}

/** Contas do teste, sem Android (testadas na JVM). */
object SpeedMath {
    fun mbps(bytes: Long, nanos: Long): Double = if (nanos <= 0 || bytes <= 0) 0.0 else bytes * 8.0 * 1000.0 / nanos

    fun median(xs: List<Long>): Long {
        if (xs.isEmpty()) return 0
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** "148 Mbps" / "9,4 Mbps" / "850 kbps". */
    fun format(mbps: Double): String = parts(mbps).let { (n, u) -> "$n $u" }

    /** Número e unidade separados, para o número grande da tela: ("148", "Mbps"), ("9,4", "Mbps"), ("850", "kbps"). */
    fun parts(mbps: Double): Pair<String, String> = when {
        mbps >= 100 -> "%.0f".format(mbps) to "Mbps"
        mbps >= 1 -> String.format(java.util.Locale.forLanguageTag("pt-BR"), "%.1f", mbps) to "Mbps"
        else -> "%.0f".format(mbps * 1000) to "kbps"
    }

    /** O que a velocidade de download permite, pelas recomendações de Netflix e YouTube. */
    enum class Verdict(val text: String) {
        GREAT("Ótimo para 4K"), GOOD("Bom para Full HD"), FAIR("Dá para HD"), SLOW("Lenta"),
    }

    fun verdict(downMbps: Double): Verdict = when {
        downMbps >= 25 -> Verdict.GREAT
        downMbps >= 5 -> Verdict.GOOD
        downMbps >= 3 -> Verdict.FAIR
        else -> Verdict.SLOW
    }
}
