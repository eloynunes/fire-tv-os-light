package com.firetvoslight.launcher.core

/** Quando mostrar o aviso de novidades. Puro, testado na JVM. */
object WhatsNew {
    /**
     * [current]: versão instalada. [lastSeen]: última versão cujo aviso já foi visto (null = nunca registrado).
     * [wasUpdated]: o app foi atualizado depois de instalado (sem registro, distingue instalação nova de atualização).
     */
    fun shouldShow(current: Int, lastSeen: Int?, wasUpdated: Boolean): Boolean =
        if (lastSeen == null) wasUpdated else current > lastSeen
}
