package com.firetvoslight.launcher.core

/** Estado da rede por cabo, como o app companheiro o informa (só leitura). */
data class CableStatus(val title: String, val ok: Boolean) {
    companion object {
        /** Converte os valores brutos do provider; título vazio vira null (tratado como indisponível). */
        fun from(title: String?, ok: Int): CableStatus? {
            val t = title?.trim().orEmpty()
            return if (t.isEmpty()) null else CableStatus(t, ok == 1)
        }
    }
}
