package com.firetvoslight.launcher

import android.content.Context
import com.firetvoslight.launcher.core.Weather
import java.net.HttpURLConnection
import java.net.URL

/** Busca o tempo agora (local pelo IP público + Open-Meteo). BLOQUEANTE: chamar fora da thread principal. */
object WeatherFetcher {
    private const val MAX_BYTES = 64 * 1024
    private const val TIMEOUT_MS = 8000
    private const val OLD_LIMIT_MS = 3L * 60 * 60 * 1000
    private const val RETRY_MS = 5L * 60 * 1000

    fun current(ctx: Context): Weather.Now? = try {
        val p = ctx.applicationContext.getSharedPreferences("weather", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cached = readNow(p)
        val wAt = p.getLong("w_at", 0L)
        val old = if (cached != null && wAt in 1..now && now - wAt < OLD_LIMIT_MS) cached else null
        val lastTry = p.getLong("try_at", 0L)
        when {
            cached != null && !Weather.weatherStale(wAt, now) -> cached
            // Falhou há pouco (sem internet): não tenta de novo a cada minuto.
            lastTry in 1..now && now - lastTry < RETRY_MS -> old
            else -> {
                p.edit().putLong("try_at", now).apply()
                fresh(p, now) ?: old
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun fresh(p: android.content.SharedPreferences, now: Long): Weather.Now? {
        var lat: Double
        var lon: Double
        if (p.contains("lat") && p.contains("lon") && !Weather.locationStale(p.getLong("loc_at", 0L), now)) {
            lat = java.lang.Double.longBitsToDouble(p.getLong("lat", 0L))
            lon = java.lang.Double.longBitsToDouble(p.getLong("lon", 0L))
        } else {
            val loc = get(Weather.GEO_URL)?.let { Weather.parseLocation(it) }
            if (loc == null) {
                // Sem localização nova: tenta a antiga, se existir.
                if (!p.contains("lat") || !p.contains("lon")) return null
                lat = java.lang.Double.longBitsToDouble(p.getLong("lat", 0L))
                lon = java.lang.Double.longBitsToDouble(p.getLong("lon", 0L))
            } else {
                lat = loc.first
                lon = loc.second
                p.edit()
                    .putLong("lat", java.lang.Double.doubleToLongBits(lat))
                    .putLong("lon", java.lang.Double.doubleToLongBits(lon))
                    .putLong("loc_at", now).apply()
            }
        }
        val n = get(Weather.forecastUrl(lat, lon))?.let { Weather.parseNow(it) } ?: return null
        p.edit().putInt("temp", n.tempC).putString("sky", n.sky.name).putBoolean("day", n.day)
            .putLong("w_at", now).apply()
        return n
    }

    private fun readNow(p: android.content.SharedPreferences): Weather.Now? {
        val sky = try { Weather.Sky.valueOf(p.getString("sky", "") ?: "") } catch (_: Exception) { return null }
        if (!p.contains("temp")) return null
        return Weather.Now(p.getInt("temp", 0), sky, p.getBoolean("day", true))
    }

    /** GET só em HTTPS, até 64 KB; null em qualquer falha. */
    private fun get(url: String): String? {
        if (!url.startsWith("https://")) return null
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "TVLight")
            if (c.responseCode != 200) return null
            c.inputStream.use { s ->
                val buf = java.io.ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                while (true) {
                    val r = s.read(tmp)
                    if (r < 0) break
                    buf.write(tmp, 0, r)
                    if (buf.size() > MAX_BYTES) return null
                }
                buf.toString("UTF-8")
            }
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }
}
