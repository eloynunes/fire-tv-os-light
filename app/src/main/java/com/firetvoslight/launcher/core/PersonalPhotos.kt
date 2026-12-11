package com.firetvoslight.launcher.core

/**
 * Fotos pessoais do descanso: ficam só no aparelho, na pasta `fotos` dos arquivos do app
 * (/sdcard/Android/data/<pacote>/files/fotos), e nunca no pacote ou no repositório.
 */
object PersonalPhotos {
    const val DIR = "fotos"
    private val EXT = setOf("jpg", "jpeg", "png", "webp")

    /** Arquivos aceitos, em ordem de nome (sem diferenciar maiúsculas). Ocultos e outros tipos ficam de fora. */
    fun pick(names: List<String>): List<String> =
        names.filter { !it.startsWith(".") && it.substringAfterLast('.', "").lowercase() in EXT }
            .sortedBy { it.lowercase() }

    /** Maior redução por potência de 2 que ainda deixa a foto cobrindo [needW]x[needH]. */
    fun sampleSize(srcW: Int, srcH: Int, needW: Int, needH: Int): Int {
        var s = 1
        while (srcW / (s * 2) >= needW && srcH / (s * 2) >= needH) s *= 2
        return s
    }
}
