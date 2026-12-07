package com.firetvoslight.launcher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.firetvoslight.launcher.core.HomeStatus
import com.firetvoslight.launcher.core.Weather
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Bateria do controle e rede para os ícones da home. Só trabalha com a home na tela ([resume]/[pause]);
 * guarda o último valor para a cortina do botão Home desenhar na hora.
 * A bateria vem do próprio Bluetooth do sistema (o mesmo número das Configurações do Fire TV), sem root.
 * Com o controle dormindo o sistema não sabe o nível: fica o último lido.
 */
object StatusMonitor {
    data class State(
        val battery: HomeStatus.Battery? = null,
        val net: HomeStatus.Net? = null,
        val weather: Weather.Now? = null,
    )

    @Volatile var state = State()
        private set

    private const val TAG = "TVLightStatus"
    private const val PREFS = "home_status"
    private const val KEY_LEVEL = "remote_level"
    private const val PERIOD_MS = 60_000L
    private const val BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"

    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    private val io = Executors.newSingleThreadExecutor()
    // Clima em fila própria: a rede lenta não atrasa a bateria e o ícone de rede.
    private val weatherIo = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val debounce = HomeStatus.OfflineDebounce()
    private var app: Context? = null
    private var active = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val refreshNow = Runnable { refresh() }
    private val periodic = object : Runnable {
        override fun run() {
            if (!active) return
            refresh()
            main.postDelayed(this, PERIOD_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = soon()
    }

    /** Carrega o último nível salvo. Pode ser chamado várias vezes. */
    fun init(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext
        app = a
        val saved = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_LEVEL, -1)
        state = state.copy(battery = HomeStatus.battery(saved))
    }

    fun addListener(l: (State) -> Unit) { listeners += l }
    fun removeListener(l: (State) -> Unit) { listeners -= l }

    fun resume(ctx: Context) {
        init(ctx)
        if (active) return
        active = true
        val a = app ?: return
        runCatching {
            a.registerReceiver(receiver, IntentFilter().apply {
                addAction(BATTERY_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            })
        }
        runCatching {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = soon()
                override fun onLost(network: Network) = soon()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = soon()
            }
            // Sem o filtro padrão "não VPN": o cabo aparece para o sistema como VPN.
            val req = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            (a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).registerNetworkCallback(req, cb)
            netCallback = cb
        }
        main.post(periodic)
    }

    fun pause() {
        if (!active) return
        active = false
        val a = app ?: return
        main.removeCallbacks(periodic)
        main.removeCallbacks(refreshNow)
        runCatching { a.unregisterReceiver(receiver) }
        netCallback?.let { cb -> runCatching { (a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) } }
        netCallback = null
    }

    /** Junta rajadas de eventos (o Wi‑Fi avisa a cada variação de sinal) numa leitura só. */
    private fun soon() {
        main.removeCallbacks(refreshNow)
        main.postDelayed(refreshNow, 800)
    }

    private fun refresh() {
        val a = app ?: return
        io.execute {
            val level = runCatching { remoteLevel() }.getOrNull()
            val raw = runCatching { readNet(a) }.getOrElse { Log.w(TAG, "rede: $it"); null }
            main.post { publish(a, level, raw, null) }
        }
        // Usa o cache de 30 min do WeatherFetcher: a cada minuto quase sempre é só leitura local.
        weatherIo.execute {
            val weather = WeatherFetcher.current(a) // null: sem dado recente (some, em vez de mostrar tempo velho)
            main.post { if (weather != state.weather) { state = state.copy(weather = weather); listeners.forEach { it(state) } } }
        }
    }

    private fun publish(a: Context, level: Int?, raw: HomeStatus.Net?, weather: Weather.Now?) {
        var battery = state.battery
        if (level != null && level != battery?.percent) {
            battery = HomeStatus.battery(level)
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_LEVEL, level).apply()
        }
        val net = raw?.let { debounce.next(it, SystemClock.elapsedRealtime()) } ?: state.net
        if (debounce.pending) {
            main.removeCallbacks(refreshNow)
            main.postDelayed(refreshNow, HomeStatus.OFFLINE_CONFIRM_MS + 200)
        }
        val next = State(battery, net, weather ?: state.weather)
        if (next == state) return
        state = next
        listeners.forEach { it(next) }
    }

    /** Nível do controle; null quando ele está dormindo (o sistema devolve -1). Bloqueante. */
    @Suppress("MissingPermission")
    private fun remoteLevel(): Int? {
        val bonded = BluetoothAdapter.getDefaultAdapter()?.bondedDevices ?: return null
        // getBatteryLevel() é API oculta do Android 9 (liberada, só gera aviso no log); falhando, o ícone some.
        val get = BluetoothDevice::class.java.getMethod("getBatteryLevel")
        return HomeStatus.remoteLevel(bonded.map { d ->
            (d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PERIPHERAL) to (get.invoke(d) as Int)
        })
    }

    /** Bloqueante: consulta o app Rede por cabo. */
    @Suppress("DEPRECATION")
    private fun readNet(a: Context): HomeStatus.Net {
        val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        var wifi = false
        var wifiOk = false
        var nativeEthernet = false
        for (n in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(n) ?: continue
            val validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) { wifi = true; wifiOk = wifiOk || validated }
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && validated) nativeEthernet = true
        }
        val cable = nativeEthernet || CableStatusReader.phase(a) == "ONLINE"
        val signal = if (wifi && !cable) {
            val wm = a.getSystemService(Context.WIFI_SERVICE) as WifiManager
            WifiManager.calculateSignalLevel(wm.connectionInfo.rssi, 4)
        } else 0
        return HomeStatus.net(cable, wifi, wifiOk, signal)
    }
}
