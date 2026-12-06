package com.firetvoslight.ethernet.net

import java.util.ArrayDeque

/** Entrada ARP/ND. Campos de tempo são voláteis: a thread do TUN os atualiza sem lock. */
internal class Neigh(val ip: ByteArray, val mac: ByteArray, now: Long) {
    @Volatile var confirmedAt: Long = now
    @Volatile var lastUsed: Long = NEVER
    var nextRefreshAt: Long = 0L   // sob lock
    var tries: Int = 0             // sob lock
}

private class Key(val b: ByteArray) {
    private val h = java.util.Arrays.hashCode(b)
    override fun hashCode() = h
    override fun equals(other: Any?) = other is Key && java.util.Arrays.equals(b, other.b)
}

private class Pending(val ip: ByteArray) {
    val q = ArrayDeque<ByteArray>()
    var attempts = 0
    var nextAt = 0L
}

/**
 * Cache de vizinhos (IPv4->MAC ou IPv6->MAC) + fila de pacotes à espera de resolução.
 * Leitura (lookup) é lock-free: a tabela é um array imutável trocado atomicamente.
 * Todas as mutações exigem o lock da pilha.
 */
internal class Neighbors(
    val keyLen: Int,
    private val request: (ip: ByteArray, mac: ByteArray?) -> Unit,
    private val onDrop: (Int) -> Unit,
    private val maxEntries: Int = 128,
    val ttlMs: Long = 120_000L,
    val refreshAfterMs: Long = 90_000L,
) {
    companion object {
        const val PARK_DROPPED = 0
        const val PARK_QUEUED = 1
        const val PARK_NEW = 2
        const val PER_HOP = 16
        const val MAX_PARKED = 64
        val RETRY = longArrayOf(500, 1000, 2000)
    }

    private val cap = Integer.highestOneBit(maxEntries * 2 - 1) * 2
    @Volatile private var slots = arrayOfNulls<Neigh>(cap)
    private val pending = HashMap<Key, Pending>()
    @Volatile var parkedTotal = 0
        private set

    val size: Int get() = slots.count { it != null }

    private fun index(buf: ByteArray, off: Int): Int {
        var h = 0
        for (i in 0 until keyLen) h = h * 31 + (buf[off + i].toInt() and 0xff)
        h = h xor (h ushr 15)
        return h and (cap - 1)
    }

    private fun same(n: Neigh, buf: ByteArray, off: Int): Boolean {
        for (i in 0 until keyLen) if (n.ip[i] != buf[off + i]) return false
        return true
    }

    /** Busca sem checar validade e sem marcar uso. */
    fun find(buf: ByteArray, off: Int): Neigh? {
        val t = slots
        var i = index(buf, off)
        while (true) {
            val n = t[i] ?: return null
            if (same(n, buf, off)) return n
            i = (i + 1) and (cap - 1)
        }
    }

    /** Caminho quente: entrada válida (dentro do TTL) ou null. Não aloca. */
    fun lookup(buf: ByteArray, off: Int, now: Long): Neigh? {
        val n = find(buf, off) ?: return null
        if (now - n.confirmedAt >= ttlMs) return null
        if (now - n.lastUsed > 1000L) n.lastUsed = now
        return n
    }

    private fun rebuild(list: List<Neigh>) {
        val t = arrayOfNulls<Neigh>(cap)
        for (n in list) {
            var i = index(n.ip, 0)
            while (t[i] != null) i = (i + 1) and (cap - 1)
            t[i] = n
        }
        slots = t
    }

    /** Aprende/atualiza. Se cheio, remove a menos usada (LRU); nunca limpa tudo. */
    fun put(ip: ByteArray, mac: ByteArray, now: Long) {
        val e = find(ip, 0)
        if (e != null && java.util.Arrays.equals(e.mac, mac)) {
            e.confirmedAt = now; e.tries = 0; e.nextRefreshAt = 0
            return
        }
        val list = ArrayList<Neigh>(maxEntries + 1)
        for (n in slots) if (n != null && n !== e) list.add(n)
        if (list.size >= maxEntries) {
            var victim = list[0]
            for (n in list) {
                if (n.lastUsed < victim.lastUsed || (n.lastUsed == victim.lastUsed && n.confirmedAt < victim.confirmedAt)) victim = n
            }
            list.remove(victim)
        }
        val ne = Neigh(ip.copyOf(keyLen), mac.copyOf(6), now)
        if (e != null) ne.lastUsed = e.lastUsed
        list.add(ne)
        rebuild(list)
    }

    fun remove(ip: ByteArray) {
        val e = find(ip, 0) ?: return
        rebuild(slots.filter { it != null && it !== e }.map { it!! })
    }

    fun clear() { slots = arrayOfNulls(cap) }

    // ---------- fila de espera ----------

    fun isPending(ip: ByteArray): Boolean = pending.containsKey(Key(ip.copyOf(keyLen)))

    /** Guarda uma cópia exata do pacote. PARK_NEW = o chamador deve enviar a primeira requisição. */
    fun park(ip: ByteArray, pkt: ByteArray, now: Long): Int {
        if (parkedTotal >= MAX_PARKED) { onDrop(1); return PARK_DROPPED }
        val k = Key(ip.copyOf(keyLen))
        var p = pending[k]
        var created = false
        if (p == null) {
            p = Pending(k.b); p.attempts = 1; p.nextAt = now + RETRY[0]
            pending[k] = p; created = true
        } else if (p.q.size >= PER_HOP) { onDrop(1); return PARK_DROPPED }
        p.q.add(pkt)
        parkedTotal++
        return if (created) PARK_NEW else PARK_QUEUED
    }

    fun requestFor(ip: ByteArray) = request(ip, null)

    /** Remove e devolve os pacotes à espera deste IP (ou null). */
    fun takePending(ip: ByteArray): List<ByteArray>? {
        val p = pending.remove(Key(ip.copyOf(keyLen))) ?: return null
        parkedTotal -= p.q.size
        return p.q.toList()
    }

    fun dropPending() {
        if (parkedTotal > 0) onDrop(parkedTotal)
        pending.clear(); parkedTotal = 0
    }

    // ---------- temporizadores ----------

    fun tick(now: Long) {
        if (pending.isNotEmpty()) {
            val it = pending.values.iterator()
            while (it.hasNext()) {
                val p = it.next()
                if (now < p.nextAt) continue
                if (p.attempts < RETRY.size) {
                    request(p.ip, null)
                    p.nextAt = now + RETRY[p.attempts]
                    p.attempts++
                } else {
                    onDrop(p.q.size); parkedTotal -= p.q.size
                    it.remove()
                }
            }
        }
        var expired: ArrayList<Neigh>? = null
        for (n in slots) {
            if (n == null) continue
            val age = now - n.confirmedAt
            if (age >= ttlMs) {
                if (expired == null) expired = ArrayList()
                expired.add(n)
            } else if (age >= refreshAfterMs && now - n.lastUsed < refreshAfterMs && now >= n.nextRefreshAt && n.tries < 4) {
                // em uso e perto de vencer: confirma por unicast antes de expirar
                n.tries++; n.nextRefreshAt = now + 1000L
                request(n.ip, n.mac)
            }
        }
        if (expired != null) rebuild(slots.filter { n -> n != null && expired.none { it === n } }.map { it!! })
    }

    fun nextDeadline(now: Long): Long {
        var d = Long.MAX_VALUE
        for (p in pending.values) d = minOf(d, maxOf(p.nextAt, now))
        for (n in slots) {
            if (n == null) continue
            val r = n.confirmedAt + refreshAfterMs
            val cand = when {
                now < r -> r
                n.tries > 0 && n.nextRefreshAt > now -> n.nextRefreshAt
                else -> n.confirmedAt + ttlMs
            }
            if (cand > now && cand < d) d = cand
        }
        return d
    }
}
