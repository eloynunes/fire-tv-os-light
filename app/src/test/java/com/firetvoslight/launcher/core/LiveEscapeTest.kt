package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.LiveEscape.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveEscapeTest {
    private fun next(t: Long = 0, seen: Boolean = false, top: Boolean = false, can: Boolean = true, r: Int = 0, b: Int = 0) =
        LiveEscape.next(t, seen, top, can, r, b)

    // 06/12 23:33: guia frio apareceu 2,5 s depois do aperto; a espera de 4 s com detecção falha revelou
    // o timer por cima do guia e a escolha jogou o usuário na TV ao vivo.
    @Test fun waitsLongEnoughForColdGuide() {
        assertEquals(Step.WAIT, next(t = 3_900))
        assertEquals(Step.WAIT, next(t = 7_900))
        assertEquals(Step.DONE, next(t = 8_000))
    }

    @Test fun guideOnTopReopensPreviousApp() = assertEquals(Step.RETURN, next(t = 2_500, seen = true, top = true))

    @Test fun neverRevealsWhileGuideOnTop() {
        // Mesmo depois do tempo máximo, com o guia na frente, nunca DONE antes de esgotar as tentativas.
        assertEquals(Step.RETURN, next(t = 20_000, seen = true, top = true, r = 1))
        assertEquals(Step.BACK, next(t = 20_000, seen = true, top = true, r = 2))
        assertEquals(Step.BACK, next(t = 20_000, seen = true, top = true, can = false))
    }

    @Test fun doneWhenPreviousAppBack() = assertEquals(Step.DONE, next(t = 3_500, seen = true, top = false, r = 1))

    @Test fun givesUpAfterAllTries() = assertEquals(Step.DONE, next(seen = true, top = true, r = 2, b = 2))
}
