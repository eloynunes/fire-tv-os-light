package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteKeyTest {
    // Formas medidas no Fire em 10/12 (logcat -v brief e -v time).
    private val micDown = "I/com_amazon_devicecont..( 1384): Received Key name: ALEXA, code: 319, action: 0"
    private val micUp = "I/com_amazon_devicecont..( 1384): Received Key name: ALEXA, code: 319, action: 1"
    private val downTime = "12-10 18:07:42.225 I/com_amazon_devicecont..( 1384): Received Key name: DPAD_DOWN, code: 20, action: 0"

    @Test fun pressOnly() {
        assertEquals(RemoteKey.MIC, RemoteKey.pressed(micDown))
        assertNull(RemoteKey.pressed(micUp))
        assertEquals("DPAD_DOWN", RemoteKey.pressed(downTime))
    }

    @Test fun ignoresOtherLines() {
        assertNull(RemoteKey.pressed("I/ActivityManager(  523): START u0 {act=android.intent.action.MAIN}"))
        assertNull(RemoteKey.pressed("E/amzn_neo_service_api:..( 1384): handle_key_event_callback: Got empty key-event"))
        assertNull(RemoteKey.pressed("Received Key name: , code: 1, action: 0"))
    }

    @Test fun turnOnOnlyWhenTvOff() {
        assertTrue(TvWake.shouldTurnOn(false, null))
        // TV ligada ou sem sinal: a Alexa falaria no quarto.
        assertFalse(TvWake.shouldTurnOn(true, null))
        assertFalse(TvWake.shouldTurnOn(null, null))
    }

    @Test fun cooldownAfterRequest() {
        assertFalse(TvWake.shouldTurnOn(false, 5_000L))
        assertTrue(TvWake.shouldTurnOn(false, TvWake.COOLDOWN_MS))
    }
}
