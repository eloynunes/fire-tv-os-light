package com.firetvoslight.ethernet

/**
 * Quando avisar na tela que o cabo caiu e que voltou. Puro (testado na JVM).
 * Só avisa a queda que dura [CONFIRM_MS] (renovação de endereço e piscadas não aparecem)
 * e só avisa a volta de uma queda que foi avisada. A primeira conexão (ao ligar a TV) não aparece.
 */
class CableNotice {
    enum class Event { DROPPED, RESTORED }

    private var wasOnline = false
    private var offlineSince = 0L
    private var announced = false

    /** Nova fase do cabo. Devolve o aviso a mostrar agora, se houver. */
    fun phase(online: Boolean, nowMs: Long): Event? {
        if (online) {
            wasOnline = true
            offlineSince = 0
            return if (announced) Event.RESTORED.also { announced = false } else null
        }
        if (wasOnline && offlineSince == 0L && !announced) offlineSince = nowMs
        return check(nowMs)
    }

    /** Reconferir depois de [CONFIRM_MS] (quem chama agenda). */
    fun check(nowMs: Long): Event? {
        if (offlineSince == 0L || announced || nowMs - offlineSince < CONFIRM_MS) return null
        announced = true
        offlineSince = 0
        return Event.DROPPED
    }

    companion object {
        const val CONFIRM_MS = 5_000L
    }
}
