package com.firetvoslight.ethernet

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import com.firetvoslight.ethernet.net.Ipv4Lease
import com.firetvoslight.ethernet.net.Ipv6Config
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress

/**
 * A interface TUN (a "VPN local"). Todo o tráfego dos apps entra aqui e sai pelo cabo.
 *
 * IPv4: o TUN usa um endereço privado fixo (/32) escolhido por [com.firetvoslight.ethernet.net.Nat44];
 * o endereço do DHCP fica só na pilha do cabo, que faz NAT 1:1. Assim o kernel nunca responde ARP
 * por ele pelo Wi‑Fi (o que faria o roteador devolver o tráfego pelo Wi‑Fi).
 *
 * Trocar a configuração (ex.: chegou o IPv6) chama establish() de novo: o Android troca a interface
 * por baixo sem derrubar conexões que continuam com o mesmo endereço. A interface antiga só é fechada
 * depois que a nova está no ar.
 */
class Tunnel(
    private val service: VpnService,
    private val onPacket: (ByteArray, Int, Int) -> Unit,
    private val log: (String) -> Unit,
) {
    private class Active(val pfd: ParcelFileDescriptor, val out: FileOutputStream, val reader: Thread)

    @Volatile private var active: Active? = null
    private val lock = Any()
    private var lastKey: String? = null

    val isUp get() = active != null

    /** Cria ou atualiza o túnel. Retorna false se o sistema recusar (consentimento de VPN ausente). */
    fun apply(tunV4: ByteArray, v4: Ipv4Lease, v6: Ipv6Config?, label: String): Boolean = synchronized(lock) {
        val key = key(tunV4, v4, v6)
        if (key == lastKey && active != null) return true
        val b = service.Builder()
            .setSession(label)
            .setMtu(minOf(v4.mtu ?: 1500, v6?.mtu ?: 1500, 1500).coerceAtLeast(1280))
            .setBlocking(true)
            .addAddress(InetAddress.getByAddress(tunV4), 32)
            .addRoute("0.0.0.0", 0)
        v4.dns.forEach { b.addDnsServer(InetAddress.getByAddress(it)) }
        v4.domain?.takeIf { it.isNotBlank() }?.let { b.addSearchDomain(it) }
        if (v6 != null) {
            b.addAddress(InetAddress.getByAddress(v6.address), v6.prefixLength)
            b.addRoute("::", 0)
            v6.dns.forEach { b.addDnsServer(InetAddress.getByAddress(it)) }
        } else {
            // Sem IPv6 no cabo (ainda): o IPv6 segue pelo Wi‑Fi em vez de ser bloqueado.
            b.allowFamily(OsConstants.AF_INET6)
        }
        val pfd = try { b.establish() } catch (e: Exception) { log("establish falhou: $e"); null }
            ?: return false
        val out = FileOutputStream(pfd.fileDescriptor)
        val reader = Thread({ readLoop(pfd) }, "cabo-tun").apply { priority = Thread.MAX_PRIORITY - 1 }
        val old = active
        active = Active(pfd, out, reader)
        lastKey = key
        reader.start()
        old?.let { closeQuietly(it) }
        log("túnel no ar: ${describe(v4, v6)} tun=${ip(tunV4)}/32 (NAT)")
        true
    }

    /** Fecha o túnel: os apps voltam na hora para o Wi‑Fi. */
    fun down() = synchronized(lock) {
        val old = active ?: return
        active = null
        lastKey = null
        closeQuietly(old)
        log("túnel fechado")
    }

    /** Chamado da thread USB com um pacote IP para os apps. */
    fun write(buf: ByteArray, off: Int, len: Int) {
        val a = active ?: return
        try {
            a.out.write(buf, off, len)
        } catch (_: IOException) {
            // Túnel trocado/fechado no meio da escrita: o pacote se perde, o TCP retransmite.
        }
    }

    private fun readLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) onPacket(buf, 0, n)
            }
        } catch (_: IOException) {
            // Fechado por down() ou por troca de configuração.
        }
    }

    private fun closeQuietly(a: Active) {
        try { a.pfd.close() } catch (_: IOException) {}
        a.reader.interrupt()
    }

    private fun ip(b: ByteArray) = InetAddress.getByAddress(b).hostAddress

    /** O que exige refazer o TUN. O endereço do lease não entra: ele só existe no NAT. */
    private fun key(tunV4: ByteArray, v4: Ipv4Lease, v6: Ipv6Config?): String = buildString {
        append(ip(tunV4))
        append(" dns=").append(v4.dns.joinToString(",") { ip(it) })
        append(" dom=").append(v4.domain ?: "")
        append(" mtu=").append(v4.mtu ?: 1500)
        if (v6 != null) append(" v6=").append(ip(v6.address)).append('/').append(v6.prefixLength)
            .append(" dns6=").append(v6.dns.joinToString(",") { ip(it) }).append(" mtu6=").append(v6.mtu ?: 1500)
    }

    private fun describe(v4: Ipv4Lease, v6: Ipv6Config?): String {
        return buildString {
            append(ip(v4.address)).append('/').append(v4.prefixLength)
            append(" dns=").append(v4.dns.joinToString(",") { ip(it) })
            append(" mtu=").append(v4.mtu ?: 1500)
            if (v6 != null) append(" v6=").append(ip(v6.address)).append(" dns6=").append(v6.dns.joinToString(",") { ip(it) })
        }
    }
}
