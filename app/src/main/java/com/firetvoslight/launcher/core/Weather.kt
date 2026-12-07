package com.firetvoslight.launcher.core

import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Tempo agora para a home: tradução do código WMO, leitura dos JSON e política de cache. */
object Weather {
    enum class Sky { CLEAR, PARTLY, CLOUDY, FOG, RAIN, STORM, SNOW }

    data class Now(val tempC: Int, val sky: Sky, val day: Boolean)

    const val LOCATION_TTL_MS = 24L * 60 * 60 * 1000
    const val WEATHER_TTL_MS = 30L * 60 * 1000

    const val GEO_URL = "https://ipwho.is/"

    fun sky(wmoCode: Int): Sky = when (wmoCode) {
        0 -> Sky.CLEAR
        1, 2 -> Sky.PARTLY
        3 -> Sky.CLOUDY
        45, 48 -> Sky.FOG
        in 51..67, in 80..82 -> Sky.RAIN
        in 71..77, 85, 86 -> Sky.SNOW
        in 95..99 -> Sky.STORM
        else -> Sky.CLOUDY
    }

    /** Coordenadas com 2 casas (~1 km): a posição exata não sai do aparelho. */
    fun forecastUrl(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=${coord(lat)}&longitude=${coord(lon)}" +
            "&current=temperature_2m,weather_code,is_day&timezone=auto"

    private fun coord(v: Double) = String.format(Locale.ROOT, "%.2f", v)

    /** Resposta do ipwho.is -> (latitude, longitude), ou null se falhou. */
    fun parseLocation(text: String): Pair<Double, Double>? = try {
        val o = JSONObject(text)
        if (!o.optBoolean("success", false) || !o.has("latitude") || !o.has("longitude")) null
        else {
            val lat = o.getDouble("latitude")
            val lon = o.getDouble("longitude")
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null
            else lat to lon
        }
    } catch (_: JSONException) {
        null
    }

    /** Resposta do Open-Meteo -> Now. Lê só "current" (current_units tem as mesmas chaves, como texto). */
    fun parseNow(text: String): Now? = try {
        val c = JSONObject(text).optJSONObject("current")
        if (c == null || !c.has("temperature_2m") || !c.has("weather_code")) null
        else {
            val t = c.getDouble("temperature_2m")
            if (t.isNaN() || t.isInfinite()) null
            else Now(Math.floor(t + 0.5).toInt(), sky(c.getInt("weather_code")), c.optInt("is_day", 1) != 0)
        }
    } catch (_: JSONException) {
        null
    }

    private fun stale(savedAtMs: Long, nowMs: Long, ttl: Long) =
        savedAtMs <= 0L || savedAtMs > nowMs || nowMs - savedAtMs >= ttl

    fun locationStale(savedAtMs: Long, nowMs: Long) = stale(savedAtMs, nowMs, LOCATION_TTL_MS)
    fun weatherStale(savedAtMs: Long, nowMs: Long) = stale(savedAtMs, nowMs, WEATHER_TTL_MS)
}
