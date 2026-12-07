package com.firetvoslight.launcher.core

/**
 * Botão de TV ao vivo: o Fire OS abre o guia da Amazon e o TV Light precisa tirá-lo da frente, por trás da
 * cobertura do timer, sem depender de enxergar a janela do guia (atrás da cobertura ela some da lista).
 *
 * Sinais de que o guia está na frente: a linha "Displayed" do sistema, o evento de janela do guia ou a lista
 * de janelas. Para tirá-lo: reabrir o app que estava na tela (traz a tarefa dele de volta, como o TV Light
 * faz ao abrir um app); "voltar" só se não houver app para reabrir ou se reabrir não adiantar.
 */
object LiveEscape {
    enum class Step { WAIT, RETURN, BACK, DONE }

    /** O guia frio leva até ~4 s para aparecer (medido: 2,5 s até o primeiro quadro, 3,9 s até completo). */
    const val MAX_WAIT_MS = 8_000L
    const val MAX_RETURNS = 2
    const val MAX_BACKS = 2

    /**
     * @param guideSeen o guia chegou a aparecer depois do aperto.
     * @param guideOnTop o guia é (ainda) o app da frente.
     * @param canReturn há um app anterior para reabrir.
     */
    fun next(elapsedMs: Long, guideSeen: Boolean, guideOnTop: Boolean, canReturn: Boolean, returns: Int, backs: Int): Step = when {
        !guideSeen -> if (elapsedMs < MAX_WAIT_MS) Step.WAIT else Step.DONE
        !guideOnTop -> Step.DONE
        canReturn && returns < MAX_RETURNS -> Step.RETURN
        backs < MAX_BACKS -> Step.BACK
        else -> Step.DONE
    }
}
