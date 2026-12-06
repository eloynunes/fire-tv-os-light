package com.firetvoslight.launcher.core

/** Ícones de status da home (bateria do controle e rede). Regras puras, testadas na JVM. */
object HomeStatus {
    /** Abaixo disto a bateria fica âmbar e pede troca das pilhas. */
    const val LOW_BATTERY = 20

    /** Quanto tempo "sem internet" precisa durar antes de aparecer (evita piscar em quedas curtas). */
    const val OFFLINE_CONFIRM_MS = 10_000L

    data class Battery(val percent: Int, val low: Boolean)

    sealed class Net {
        object Cable : Net()
        /** [bars] de 1 a 3, como os arcos do ícone. */
        data class Wifi(val bars: Int) : Net()
        object Offline : Net()
    }

    /** Nível bruto do Bluetooth (-1 = desconhecido) para o que a home mostra; null esconde o ícone. */
    fun battery(level: Int?): Battery? =
        if (level == null || level !in 0..100) null else Battery(level, level < LOW_BATTERY)

    /** Entre os aparelhos pareados, o nível do controle: o primeiro periférico com nível válido. */
    fun remoteLevel(devices: List<Pair<Boolean, Int>>): Int? =
        devices.firstOrNull { (peripheral, level) -> peripheral && level in 0..100 }?.second

    /**
     * Rede do momento. [cableOnline]: o app Rede por cabo está com tudo pelo cabo (ou há Ethernet nativa).
     * [wifiSignal] de 0 a 3 (WifiManager.calculateSignalLevel com 4 níveis).
     */
    fun net(cableOnline: Boolean, wifiConnected: Boolean, wifiValidated: Boolean, wifiSignal: Int): Net = when {
        cableOnline -> Net.Cable
        wifiConnected && wifiValidated -> Net.Wifi(wifiSignal.coerceIn(1, 3))
        else -> Net.Offline
    }

    /** Segura "sem internet" até ele durar [OFFLINE_CONFIRM_MS]; o resto aparece na hora. */
    class OfflineDebounce {
        private var shown: Net? = null
        private var offlineSince = 0L

        /** Devolve o que mostrar agora. */
        fun next(raw: Net, nowMs: Long): Net {
            if (raw != Net.Offline) {
                offlineSince = 0
                shown = raw
                return raw
            }
            if (shown == null || shown == Net.Offline) return Net.Offline.also { shown = it }
            if (offlineSince == 0L) offlineSince = nowMs
            if (nowMs - offlineSince >= OFFLINE_CONFIRM_MS) shown = Net.Offline
            return shown!!
        }

        /** True enquanto espera confirmar uma queda (quem chama deve reconferir depois). */
        val pending get() = offlineSince != 0L && shown != Net.Offline
    }
}
