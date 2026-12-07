package com.firetvoslight.launcher.core

/**
 * Lê uma linha do registro do sistema ("START u0 {...} from uid N") e diz se é um botão do controle
 * que o TV Light trata. O sistema registra o aperto milissegundos depois dele, bem antes de a tela mudar.
 */
object SystemStart {
    /** LIVE_TV: aperto do botão. LIVE_TV_SHOWN: o guia desenhou a tela (está na frente). HOME: botão Home. */
    enum class Kind { LIVE_TV, LIVE_TV_SHOWN, HOME }

    private const val LIVE_CMP = "cmp=com.amazon.tv.livetv/.GuideWrapperActivity"
    /**
     * Com o app do guia desativado, o sistema ainda registra o pedido do botão, mas sem componente (nada abre
     * e o vídeo segue). Forma exata medida no Fire em 07/12: só essa linha, sem cmp, vinda do sistema.
     */
    private const val LIVE_NO_GUIDE = "START u0 {act=android.intent.action.VIEW (has data) flg=0x10000000 (has extras)}"
    private const val HOME_CAT = "cat=[android.intent.category.HOME]"
    private const val AMAZON_HOME_CMP = "cmp=com.amazon.tv.launcher/"

    private const val LIVE_SHOWN = "Displayed com.amazon.tv.livetv/"

    fun parse(line: String): Kind? {
        if (LIVE_SHOWN in line) return Kind.LIVE_TV_SHOWN
        val i = line.indexOf("START u0 {")
        if (i < 0) return null
        val uid = line.substringAfterLast("} from uid ", "").trim().takeWhile { it.isDigit() }
        // Só o próprio sistema (uid 1000) conta: é o botão. Um app abrindo o guia ou a Home não é.
        if (uid != "1000") return null
        val intent = line.substring(i)
        return when {
            LIVE_CMP in intent -> Kind.LIVE_TV
            intent.startsWith(LIVE_NO_GUIDE) -> Kind.LIVE_TV
            HOME_CAT in intent && AMAZON_HOME_CMP in intent -> Kind.HOME
            else -> null
        }
    }
}
