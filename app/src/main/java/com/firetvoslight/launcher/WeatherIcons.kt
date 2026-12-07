package com.firetvoslight.launcher

import com.firetvoslight.launcher.core.Weather

object WeatherIcons {
    /** Ícone do tempo; céu limpo troca entre sol e lua, parcialmente nublado vira lua à noite. */
    fun iconRes(now: Weather.Now): Int = when (now.sky) {
        Weather.Sky.CLEAR -> if (now.day) R.drawable.ic_wx_clear_day else R.drawable.ic_wx_clear_night
        Weather.Sky.PARTLY -> if (now.day) R.drawable.ic_wx_partly else R.drawable.ic_wx_clear_night
        Weather.Sky.CLOUDY -> R.drawable.ic_wx_cloudy
        Weather.Sky.FOG -> R.drawable.ic_wx_fog
        Weather.Sky.RAIN -> R.drawable.ic_wx_rain
        Weather.Sky.STORM -> R.drawable.ic_wx_storm
        Weather.Sky.SNOW -> R.drawable.ic_wx_snow
    }
}
