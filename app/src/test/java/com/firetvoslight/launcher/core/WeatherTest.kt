package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.Weather.Sky
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherTest {
    @Test fun wmoCodesMapToSky() {
        assertEquals(Sky.CLEAR, Weather.sky(0))
        assertEquals(Sky.PARTLY, Weather.sky(1))
        assertEquals(Sky.PARTLY, Weather.sky(2))
        assertEquals(Sky.CLOUDY, Weather.sky(3))
        assertEquals(Sky.FOG, Weather.sky(45))
        assertEquals(Sky.FOG, Weather.sky(48))
        assertEquals(Sky.RAIN, Weather.sky(51))
        assertEquals(Sky.RAIN, Weather.sky(67))
        assertEquals(Sky.RAIN, Weather.sky(80))
        assertEquals(Sky.RAIN, Weather.sky(82))
        assertEquals(Sky.SNOW, Weather.sky(71))
        assertEquals(Sky.SNOW, Weather.sky(77))
        assertEquals(Sky.SNOW, Weather.sky(85))
        assertEquals(Sky.SNOW, Weather.sky(86))
        assertEquals(Sky.STORM, Weather.sky(95))
        assertEquals(Sky.STORM, Weather.sky(99))
    }

    @Test fun unknownCodesAreCloudy() {
        assertEquals(Sky.CLOUDY, Weather.sky(-1))
        assertEquals(Sky.CLOUDY, Weather.sky(4))
        assertEquals(Sky.CLOUDY, Weather.sky(68))
        assertEquals(Sky.CLOUDY, Weather.sky(83))
        assertEquals(Sky.CLOUDY, Weather.sky(100))
    }

    @Test fun locationParsed() {
        val t = """{"ip":"x","success":true,"latitude":-10.123,"longitude":-50.456,"city":"Z"}"""
        assertEquals(-10.123 to -50.456, Weather.parseLocation(t))
    }

    @Test fun locationFailures() {
        assertNull(Weather.parseLocation("""{"success":false,"message":"limit"}"""))
        assertNull(Weather.parseLocation("""{"latitude":-10.0,"longitude":-50.0}"""))
        assertNull(Weather.parseLocation("""{"success":true,"longitude":-50.0}"""))
        assertNull(Weather.parseLocation("""{"success":true,"latitude":"a","longitude":-50.0}"""))
        assertNull(Weather.parseLocation("""{"success":true,"latitude":99.0,"longitude":-50.0}"""))
        assertNull(Weather.parseLocation("garbage"))
        assertNull(Weather.parseLocation(""))
    }

    private val sample = """{"latitude":-10.0,"longitude":-50.0,"current_units":{"time":"iso8601","interval":"seconds",
        "temperature_2m":"°C","weather_code":"wmo code","is_day":""},
        "current":{"time":"2026-01-01T12:00","interval":900,"temperature_2m":27.3,"weather_code":2,"is_day":1}}"""

    @Test fun nowParsedFromCurrentNotUnits() {
        assertEquals(Weather.Now(27, Sky.PARTLY, true), Weather.parseNow(sample))
    }

    @Test fun nowNightAndNegative() {
        val t = """{"current":{"temperature_2m":-3.4,"weather_code":73,"is_day":0}}"""
        assertEquals(Weather.Now(-3, Sky.SNOW, false), Weather.parseNow(t))
    }

    @Test fun roundingHalfUp() {
        fun r(v: String) = Weather.parseNow("""{"current":{"temperature_2m":$v,"weather_code":0,"is_day":1}}""")!!.tempC
        assertEquals(27, r("26.5"))
        assertEquals(26, r("26.4"))
        assertEquals(-2, r("-2.5"))
        assertEquals(-3, r("-2.6"))
        assertEquals(0, r("-0.4"))
    }

    @Test fun nowFailures() {
        assertNull(Weather.parseNow("garbage"))
        assertNull(Weather.parseNow("{}"))
        assertNull(Weather.parseNow("""{"current_units":{"temperature_2m":"C","weather_code":"w"}}"""))
        assertNull(Weather.parseNow("""{"current":{"weather_code":1}}"""))
        assertNull(Weather.parseNow("""{"current":{"temperature_2m":20.0}}"""))
        assertNull(Weather.parseNow("""{"current":{"temperature_2m":"x","weather_code":1}}"""))
    }

    @Test fun urlRoundsCoordinates() {
        val u = Weather.forecastUrl(-10.126, -50.454)
        assertTrue(u.startsWith("https://api.open-meteo.com/v1/forecast?"))
        assertTrue(u.contains("latitude=-10.13&"))
        assertTrue(u.contains("longitude=-50.45&"))
        assertTrue(u.contains("current=temperature_2m,weather_code,is_day"))
        assertTrue(u.contains("timezone=auto"))
        assertFalse(u.contains("10.126"))
        assertTrue(Weather.forecastUrl(10.0, 20.0).contains("latitude=10.00&longitude=20.00"))
    }

    @Test fun weatherCacheThirtyMinutes() {
        val now = 10_000_000_000L
        assertFalse(Weather.weatherStale(now - 29 * 60_000L, now))
        assertTrue(Weather.weatherStale(now - 30 * 60_000L, now))
        assertTrue(Weather.weatherStale(0L, now))
        assertTrue(Weather.weatherStale(now + 1, now))
        assertFalse(Weather.weatherStale(now, now))
    }

    @Test fun locationCacheOneDay() {
        val now = 10_000_000_000L
        val h = 3_600_000L
        assertFalse(Weather.locationStale(now - 23 * h, now))
        assertTrue(Weather.locationStale(now - 24 * h, now))
        assertTrue(Weather.locationStale(0L, now))
        assertTrue(Weather.locationStale(now + h, now))
    }
}
