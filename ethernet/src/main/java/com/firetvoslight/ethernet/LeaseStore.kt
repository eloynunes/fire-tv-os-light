package com.firetvoslight.ethernet

import android.content.Context
import android.os.SystemClock
import com.firetvoslight.ethernet.net.Ipv4Lease

/**
 * Guarda o último lease DHCP para reconectar em ~1 s (INIT-REBOOT) em vez de refazer a descoberta.
 * O instante é guardado em relógio de parede porque o elapsedRealtime zera a cada reinício.
 */
class LeaseStore(context: Context) {
    private val prefs = context.getSharedPreferences("lease", Context.MODE_PRIVATE)

    fun save(mac: ByteArray, l: Ipv4Lease) {
        val ageMs = SystemClock.elapsedRealtime() - l.obtainedAtMs
        prefs.edit()
            .putString("mac", hex(mac))
            .putString("addr", hex(l.address))
            .putInt("prefix", l.prefixLength)
            .putString("gw", l.gateway?.let(::hex))
            .putString("dns", l.dns.joinToString(",") { hex(it) })
            .putString("server", hex(l.serverId))
            .putLong("lease", l.leaseSeconds)
            .putLong("t1", l.renewSeconds)
            .putLong("t2", l.rebindSeconds)
            .putInt("mtu", l.mtu ?: 0)
            .putString("domain", l.domain)
            .putLong("wall", System.currentTimeMillis() - ageMs)
            .apply()
    }

    /** Lease ainda válido para este adaptador, com obtainedAtMs convertido para o relógio desta inicialização. */
    fun load(mac: ByteArray): Ipv4Lease? = runCatching {
        if (prefs.getString("mac", null) != hex(mac)) return null
        val lease = prefs.getLong("lease", 0)
        val wall = prefs.getLong("wall", 0)
        val ageMs = System.currentTimeMillis() - wall
        if (lease <= 0 || ageMs < 0 || ageMs >= lease * 1000) return null
        Ipv4Lease(
            address = unhex(prefs.getString("addr", null)!!),
            prefixLength = prefs.getInt("prefix", 24),
            gateway = prefs.getString("gw", null)?.let(::unhex),
            dns = prefs.getString("dns", "")!!.split(',').filter { it.isNotEmpty() }.map(::unhex),
            serverId = unhex(prefs.getString("server", null)!!),
            leaseSeconds = lease,
            renewSeconds = prefs.getLong("t1", lease / 2),
            rebindSeconds = prefs.getLong("t2", lease * 7 / 8),
            mtu = prefs.getInt("mtu", 0).takeIf { it > 0 },
            domain = prefs.getString("domain", null),
            obtainedAtMs = SystemClock.elapsedRealtime() - ageMs,
        )
    }.getOrNull()

    fun clear() = prefs.edit().clear().apply()

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
