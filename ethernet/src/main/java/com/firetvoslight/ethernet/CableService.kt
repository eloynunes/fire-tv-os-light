package com.firetvoslight.ethernet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.Toast
import com.firetvoslight.ethernet.net.Clock
import com.firetvoslight.ethernet.net.Ipv4Lease
import com.firetvoslight.ethernet.net.Ipv6Config
import com.firetvoslight.ethernet.net.Nat44
import com.firetvoslight.ethernet.net.NetListener
import com.firetvoslight.ethernet.net.NetStack
import com.firetvoslight.ethernet.usb.EcmCandidates
import com.firetvoslight.ethernet.usb.EcmDevice
import com.firetvoslight.ethernet.usb.EcmDeviceApi
import com.firetvoslight.ethernet.usb.EcmInfo
import com.firetvoslight.ethernet.usb.Rtl8153Device
import com.firetvoslight.ethernet.usb.UnsupportedChipException
import com.firetvoslight.ethernet.usb.LinkListener
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Serviço que mantém a internet pelo cabo, sem nenhum toque:
 *  - sobe sozinho no boot e quando o adaptador é conectado;
 *  - abre o adaptador (modo CDC-ECM), pede endereço (DHCP + IPv6) e liga a VPN local;
 *  - cabo desconectado ou roteador mudo → fecha a VPN, o sistema volta ao Wi‑Fi na hora;
 *  - cabo de volta → reconecta em ~1 s reaproveitando o último endereço.
 *
 * Threads: "cabo-supervisor" (acha e abre o adaptador, refaz após falha), "cabo-usb" (laço do driver
 * e da pilha de rede), "cabo-tun" (lê pacotes dos apps) e "cabo-control" (liga/desliga o túnel, que
 * envolve chamadas ao sistema e não pode travar a thread USB).
 */
class CableService : VpnService() {

    private lateinit var usb: UsbManager
    private lateinit var leases: LeaseStore
    private lateinit var control: Handler
    private lateinit var tunnel: Tunnel
    private lateinit var controlThread: HandlerThread

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    @Volatile private var running = false
    @Volatile private var supervisor: Thread? = null
    @Volatile private var session: Session? = null

    private val clock = Clock { SystemClock.elapsedRealtime() }

    private val usbEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val dev = deviceOf(i)
            log("${i.action} ${dev?.deviceName}")
            if (i.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                session?.let { s -> if (dev == null || dev.deviceName == s.device.deviceName) s.close() }
            }
            poke()
        }
    }

    override fun onCreate() {
        super.onCreate()
        usb = getSystemService(USB_SERVICE) as UsbManager
        leases = LeaseStore(this)
        controlThread = HandlerThread("cabo-control").apply { start() }
        control = Handler(controlThread.looper)
        tunnel = Tunnel(this, ::fromApps, ::log)
        startForeground(NOTIFICATION_ID, notification())
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbEvents, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(usbEvents, filter)
        CableState.addListener(phaseWatch)
    }

    // ---------------- aviso na tela quando o cabo cai e volta ----------------

    private val ui = Handler(Looper.getMainLooper())
    private val notice = CableNotice()
    private val noticeCheck = Runnable { notice.check(SystemClock.elapsedRealtime())?.let(::toast) }
    private val phaseWatch: (CableState.Snapshot) -> Unit = { s ->
        ui.post {
            val online = s.phase == CableState.Phase.ONLINE
            notice.phase(online, SystemClock.elapsedRealtime())?.let(::toast)
            ui.removeCallbacks(noticeCheck)
            if (!online) ui.postDelayed(noticeCheck, CableNotice.CONFIRM_MS + 100)
        }
    }

    /** Aviso discreto por cima do que estiver na tela (filme incluído); some sozinho. */
    private fun toast(e: CableNotice.Event) {
        val text = getString(if (e == CableNotice.Event.DROPPED) R.string.notice_dropped else R.string.notice_restored)
        log("aviso: $e")
        runCatching {
            Toast.makeText(this, text, Toast.LENGTH_LONG).apply {
                val dp = resources.displayMetrics.density
                setGravity(Gravity.BOTTOM or Gravity.END, (40 * dp).toInt(), (32 * dp).toInt())
            }.show()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == SERVICE_INTERFACE) log("iniciado pelo sistema (VPN sempre ativa)")
        startSupervisor()
        poke()
        return START_STICKY
    }

    override fun onRevoke() {
        // Outra VPN assumiu ou o usuário revogou: soltar o túnel; o supervisor tenta de novo depois.
        log("VPN revogada pelo sistema")
        control.post { tunnel.down() }
    }

    override fun onDestroy() {
        CableState.removeListener(phaseWatch)
        ui.removeCallbacksAndMessages(null)
        running = false
        poke()
        session?.close()
        supervisor?.join(2000)
        tunnel.down()
        runCatching { unregisterReceiver(usbEvents) }
        controlThread.quitSafely()
        CableState.update { CableState.Snapshot(phase = CableState.Phase.NO_ADAPTER) }
        super.onDestroy()
    }

    // ---------------- supervisor ----------------

    private fun startSupervisor() {
        if (supervisor?.isAlive == true) return
        running = true
        supervisor = Thread(::superviseLoop, "cabo-supervisor").apply { start() }
    }

    private fun poke() = lock.withLock { wake.signalAll() }

    private fun sleep(ms: Long) = lock.withLock { if (running) wake.await(ms, TimeUnit.MILLISECONDS) }

    private fun superviseLoop() {
        var failures = 0
        var askedPermission = false
        while (running) {
            val device = EcmCandidates.find(usb)
            if (device == null) {
                setPhase(CableState.Phase.NO_ADAPTER)
                // Sem adaptador não há o que fazer: espera o aviso de conexão (sem ficar acordando à toa).
                sleep(TimeUnit.MINUTES.toMillis(10))
                continue
            }
            if (!usb.hasPermission(device)) {
                setPhase(CableState.Phase.NEEDS_PERMISSION, "aguardando autorização USB")
                if (!askedPermission) {
                    askedPermission = true
                    val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_PERMISSION).setPackage(packageName), PendingIntent.FLAG_MUTABLE)
                    usb.requestPermission(device, pi)
                }
                sleep(TimeUnit.SECONDS.toMillis(30))
                continue
            }
            askedPermission = false
            if (prepare(this) != null) {
                setPhase(CableState.Phase.NEEDS_PERMISSION, "aguardando autorização de VPN")
                sleep(TimeUnit.SECONDS.toMillis(30))
                continue
            }
            val started = SystemClock.elapsedRealtime()
            val s = Session(device)
            session = s
            val error = runCatching { s.run() }.exceptionOrNull()
            session = null
            control.post { tunnel.down() }
            if (!running) break
            if (error != null) log("sessão terminou: $error")
            val healthy = SystemClock.elapsedRealtime() - started > 30_000
            failures = if (healthy) 0 else failures + 1
            if (failures > 0) {
                setPhase(CableState.Phase.RETRYING, error?.message)
                sleep(minOf(30_000L, 500L shl minOf(failures - 1, 6)))
            }
        }
    }

    // ---------------- sessão (um adaptador aberto) ----------------

    private inner class Session(val device: UsbDevice) : LinkListener, NetListener {
        // Realtek 0bda:8153 → driver de fabricante (configuração 1); demais adaptadores → CDC-ECM.
        @Volatile private var ecm: EcmDeviceApi =
            if (EcmCandidates.usesRealtekDriver(device)) Rtl8153Device(usb, device, ::log) else EcmDevice(usb, device, ::log)
        @Volatile private var stack: NetStack? = null
        // NAT 1:1 IPv4: o TUN tem endereço próprio; o do DHCP só existe na pilha do cabo.
        private val nat = Nat44()
        @Volatile private var v4: Ipv4Lease? = null
        @Volatile private var v6: Ipv6Config? = null
        @Volatile private var linkUp = false
        @Volatile private var gatewayOk = true
        private lateinit var mac: ByteArray

        fun run() {
            setPhase(CableState.Phase.STARTING)
            val info = openAdapter()
            mac = info.mac
            CableState.update { it.copy(adapter = info.product) }
            log("adaptador aberto: ${info.product} mac=${info.mac.joinToString(":") { "%02x".format(it) }} cfg=${info.configuration}")
            val st = NetStack(info.mac, ecm::send, { b, o, l -> nat.inbound(b, o, l); tunnel.write(b, o, l) }, clock, log = ::log)
            st.listener = this
            stack = st
            setPhase(CableState.Phase.CABLE_UNPLUGGED)
            try {
                ecm.run(
                    frames = { b, o, l -> st.onFrame(b, o, l) },
                    link = this,
                    tickMs = { (st.nextDeadlineMs() - clock.nowMs()).coerceIn(50, 30_000) },
                    onTick = { st.tick(); publishCounters() },
                )
            } finally {
                runCatching { st.stop(release = false) }
                ecm.close()
            }
        }

        fun close() = ecm.close()

        private fun openAdapter(): EcmInfo = try {
            ecm.open()
        } catch (e: UnsupportedChipException) {
            log("${e.message}; tentando o modo CDC-ECM")
            ecm = EcmDevice(usb, device, ::log)
            ecm.open()
        }

        fun sendFromApps(b: ByteArray, o: Int, l: Int) {
            val st = stack ?: return
            nat.outbound(b, o, l)
            st.sendIp(b, o, l)
        }

        override fun onLink(up: Boolean, downBps: Long, upBps: Long) {
            val mbps = downBps / 1_000_000
            CableState.update { it.copy(linkMbps = mbps) }
            if (up == linkUp) return
            linkUp = up
            val st = stack ?: return
            if (up) {
                log("cabo conectado ${mbps} Mb/s")
                setPhase(CableState.Phase.ADDRESSING)
                st.start(leases.load(mac))
            } else {
                log("cabo desconectado")
                st.stop(release = false)
                v4 = null; v6 = null
                nat.update(null, 0)
                control.post { tunnel.down() }
                setPhase(CableState.Phase.CABLE_UNPLUGGED)
            }
        }

        override fun onIpv4Ready(lease: Ipv4Lease) {
            nat.update(lease.address, lease.prefixLength)
            v4 = lease
            leases.save(mac, lease)
            refreshTunnel()
        }

        override fun onIpv4Updated(lease: Ipv4Lease) {
            nat.update(lease.address, lease.prefixLength)
            v4 = lease
            leases.save(mac, lease)
            refreshTunnel()
        }

        override fun onIpv4Lost(reason: String) {
            log("IPv4 perdido: $reason")
            v4 = null
            nat.update(null, 0)
            control.post { tunnel.down() }
            if (linkUp) setPhase(CableState.Phase.ADDRESSING, reason)
        }

        override fun onIpv6Ready(config: Ipv6Config) {
            v6 = config
            refreshTunnel()
        }

        override fun onIpv6Lost(reason: String) {
            log("IPv6 perdido: $reason")
            v6 = null
            refreshTunnel()
        }

        override fun onGatewayHealth(healthy: Boolean) {
            if (healthy == gatewayOk) return
            gatewayOk = healthy
            log(if (healthy) "roteador respondeu de novo" else "roteador não responde: usando Wi‑Fi")
            if (healthy) refreshTunnel() else {
                control.post { tunnel.down() }
                setPhase(CableState.Phase.GATEWAY_DOWN)
            }
        }

        private fun refreshTunnel() {
            val a = v4 ?: return
            val b = v6
            if (!gatewayOk || !linkUp) return
            control.post {
                if (session !== this || v4 !== a) return@post
                if (tunnel.apply(Nat44.tunAddressFor(a.address, a.prefixLength), a, b, getString(R.string.app_name))) {
                    CableState.update {
                        it.copy(
                            phase = CableState.Phase.ONLINE,
                            ipv4 = ip(a.address) + "/" + a.prefixLength,
                            ipv6 = b?.let { c -> ip(c.address) },
                            gateway = a.gateway?.let(::ip),
                            detail = null,
                            sinceMs = if (it.phase == CableState.Phase.ONLINE) it.sinceMs else System.currentTimeMillis(),
                        )
                    }
                } else setPhase(CableState.Phase.NEEDS_PERMISSION, "o sistema recusou a VPN")
            }
        }

        private var lastPublish = 0L
        private var lastDiag = 0L
        private fun publishCounters() {
            val now = clock.nowMs()
            if (now - lastPublish < 2000) return
            lastPublish = now
            val s = ecm.stats()
            CableState.update { it.copy(rxBytes = s.rxBytes, txBytes = s.txBytes) }
            // Diagnóstico leve no logcat: a cada 10 s enquanto não está no ar, a cada 5 min depois.
            val every = if (CableState.current.phase == CableState.Phase.ONLINE) 300_000 else 10_000
            if (now - lastDiag >= every) {
                lastDiag = now
                val n = stack?.stats()
                log("diag usb rx=${s.rxFrames}/${s.rxBytes}B tx=${s.txFrames}/${s.txBytes}B errRx=${s.rxErrors} errTx=${s.txErrors} dropTx=${s.txDropped} " +
                    "| net rx=${n?.rxFrames} tx=${n?.txFrames} drop=${n?.dropped} arpPend=${n?.arpPending} | fase=${CableState.current.phase}")
            }
        }
    }

    private fun fromApps(b: ByteArray, o: Int, l: Int) { session?.sendFromApps(b, o, l) }

    // ---------------- utilidades ----------------

    private fun setPhase(p: CableState.Phase, detail: String? = null) {
        CableState.update {
            if (p == CableState.Phase.ONLINE) it.copy(phase = p, detail = detail)
            else it.copy(phase = p, detail = detail, ipv4 = null, ipv6 = null, gateway = null)
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, StatusActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun deviceOf(i: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    private fun ip(b: ByteArray): String = InetAddress.getByAddress(b).hostAddress ?: "?"

    companion object {
        const val TAG = "CaboRede"
        private const val CHANNEL = "cabo"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_PERMISSION = "com.firetvoslight.ethernet.USB_PERMISSION"

        fun log(msg: String) = Log.i(TAG, msg)

        fun start(c: Context) {
            c.startForegroundService(Intent(c, CableService::class.java))
        }
    }
}
