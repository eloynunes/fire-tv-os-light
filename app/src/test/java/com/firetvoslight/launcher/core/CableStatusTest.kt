package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CableStatusTest {
    @Test fun okRowMapsToOnline() {
        val s = CableStatus.from(" Conectado pelo cabo ", 1)!!
        assertEquals("Conectado pelo cabo", s.title)
        assertTrue(s.ok)
    }

    @Test fun notOkKeepsTitle() {
        assertFalse(CableStatus.from("Cabo de rede desconectado", 0)!!.ok)
    }

    @Test fun blankOrMissingTitleIsUnavailable() {
        assertNull(CableStatus.from(null, 1))
        assertNull(CableStatus.from("  ", 1))
    }
}
