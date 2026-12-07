package com.firetvoslight.launcher.core

/**
 * Lê uma linha do registro do sistema ("START u0 {...} from uid N") e diz se é um botão do controle
 * que o TV Light trata. O sistema registra o aperto milissegundos depois dele, bem antes de a tela mudar.
 */
object SystemStart {
    enum class Kind { LIVE_TV, HOME }

    private const val LIVE_CMP = "cmp=com.amazon.tv.livetv/.GuideWrapperActivity"
    private const val HOME_CAT = "cat=[android.intent.category.HOME]"
    private const val AMAZON_HOME_CMP = "cmp=com.amazon.tv.launcher/"

    fun parse(line: String): Kind? {
        val i = line.indexOf("START u0 {")
        if (i < 0) return null
        val uid = line.substringAfterLast("} from uid ", "").trim().takeWhile { it.isDigit() }
        // Só o próprio sistema (uid 1000) conta: é o botão. Um app abrindo o guia ou a Home não é.
        if (uid != "1000") return null
        val intent = line.substring(i)
        return when {
            LIVE_CMP in intent -> Kind.LIVE_TV
            HOME_CAT in intent && AMAZON_HOME_CMP in intent -> Kind.HOME
            else -> null
        }
    }
}
