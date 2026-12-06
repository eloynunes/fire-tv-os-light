package com.firetvoslight.ethernet.net

/**
 * Contratos entre as três partes do app:
 *  - usb/   (driver CDC-ECM em espaço de usuário)  → entrega e recebe quadros Ethernet crus
 *  - net/   (pilha: ARP, DHCPv4, IPv6 SLAAC/NDP)    → traduz quadros ⇄ pacotes IP
 *  - raiz   (CableService: VpnService/TUN, ciclo de vida)
 *
 * Nada aqui depende de Android: tudo em net/ roda em teste JVM puro.
 */

/** Envia um quadro Ethernet completo (destino MAC … payload, sem FCS). Thread-safe. false = descartado. */
fun interface FrameSink {
    fun send(frame: ByteArray, off: Int, len: Int): Boolean
}

/** Entrega um pacote IP (v4 ou v6, sem cabeçalho Ethernet) ao TUN. Chamado da thread de recepção USB. */
fun interface PacketSink {
    fun deliver(packet: ByteArray, off: Int, len: Int)
}

/** Relógio monotônico em milissegundos (SystemClock.elapsedRealtime no app; controlável nos testes). */
fun interface Clock {
    fun nowMs(): Long
}

/** Configuração IPv4 obtida por DHCP. Endereços em ordem de rede (4 bytes). */
data class Ipv4Lease(
    val address: ByteArray,
    val prefixLength: Int,
    val gateway: ByteArray?,
    val dns: List<ByteArray>,
    val serverId: ByteArray,
    val leaseSeconds: Long,
    val renewSeconds: Long,   // T1 (opção 58) ou 50% do lease
    val rebindSeconds: Long,  // T2 (opção 59) ou 87,5% do lease
    val mtu: Int?,            // opção 26, se o roteador mandar
    val domain: String?,      // opção 15
    val obtainedAtMs: Long,   // Clock.nowMs() no ACK
) {
    /** Mesmos endereço/prefixo/gateway: o túnel não precisa ser refeito. */
    fun sameAddressing(o: Ipv4Lease): Boolean =
        address.contentEquals(o.address) && prefixLength == o.prefixLength &&
            (gateway?.contentEquals(o.gateway ?: byteArrayOf()) ?: (o.gateway == null))

    override fun equals(other: Any?) = other is Ipv4Lease && sameAddressing(other) &&
        dns.size == other.dns.size && dns.indices.all { dns[it].contentEquals(other.dns[it]) }
    override fun hashCode() = address.contentHashCode()
}

/** Configuração IPv6 obtida por SLAAC (RA) + DAD. Endereços com 16 bytes. */
data class Ipv6Config(
    val address: ByteArray,       // endereço global (/64) que passou no DAD
    val prefixLength: Int,
    val routerLinkLocal: ByteArray,
    val dns: List<ByteArray>,     // RDNSS do RA (pode ser vazio)
    val mtu: Int?,
    val validUntilMs: Long,
) {
    override fun equals(other: Any?) = other is Ipv6Config && address.contentEquals(other.address) &&
        prefixLength == other.prefixLength && routerLinkLocal.contentEquals(other.routerLinkLocal) &&
        dns.size == other.dns.size && dns.indices.all { dns[it].contentEquals(other.dns[it]) }
    override fun hashCode() = address.contentHashCode()
}

/** Eventos da pilha para o serviço. Chamados de dentro de tick()/onFrame() (thread USB): não bloquear. */
interface NetListener {
    fun onIpv4Ready(lease: Ipv4Lease)
    /** Lease mudou só em DNS/tempos: atualizar sem derrubar conexões. */
    fun onIpv4Updated(lease: Ipv4Lease)
    fun onIpv4Lost(reason: String)
    fun onIpv6Ready(config: Ipv6Config)
    fun onIpv6Lost(reason: String)
    /** Gateway parou de responder (ou voltou). O serviço usa isso para cair no Wi‑Fi e voltar. */
    fun onGatewayHealth(healthy: Boolean)
}

/** Contadores para a tela de status e para diagnóstico. */
data class NetStats(
    val rxFrames: Long, val txFrames: Long,
    val rxBytes: Long, val txBytes: Long,
    val dropped: Long, val arpPending: Int,
)

/**
 * A pilha de rede. Implementação em [NetStack].
 *
 * Threads: [onFrame] e [tick] vêm da thread USB; [sendIp] vem da thread do TUN.
 * A implementação precisa ser segura entre essas duas threads, sem bloquear a thread USB.
 */
interface NetStackApi {
    var listener: NetListener?

    /** Começa DHCP (INIT-REBOOT se [previous] ainda for válido para a rede) e solicitação de roteador IPv6. */
    fun start(previous: Ipv4Lease?)

    /** Para tudo; envia DHCPRELEASE só se [release] for true. */
    fun stop(release: Boolean)

    /** Quadro Ethernet recebido do adaptador. */
    fun onFrame(buf: ByteArray, off: Int, len: Int)

    /** Pacote IP vindo do TUN (app → rede). Resolve o próximo salto e envia. false = descartado. */
    fun sendIp(buf: ByteArray, off: Int, len: Int): Boolean

    /** Chamado pelo menos a cada 500 ms pela thread USB: retransmissões, renovação, ARP, saúde do gateway. */
    fun tick()

    /** Próximo instante (Clock) em que tick() tem trabalho; permite dormir mais quando ocioso. */
    fun nextDeadlineMs(): Long

    fun stats(): NetStats
}
