package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvOffConfigTest {
    @Test fun parsesTokenAndDevice() {
        val c = TvOffConfig.parse(listOf("token=abc123", "device=exemplo-tv"))
        assertEquals(TvOffConfig.Config("abc123", "exemplo-tv"), c)
    }

    @Test fun toleratesSpacesCarriageReturnAndExtraLines() {
        val c = TvOffConfig.parse(listOf("# comentário", " token = abc \r", "", "device=exemplo\r", "outro=1"))
        assertEquals(TvOffConfig.Config("abc", "exemplo"), c)
    }

    @Test fun keepsEqualsInsideValue() {
        assertEquals("a=b==", TvOffConfig.parse(listOf("token=a=b==", "device=d"))?.token)
    }

    @Test fun missingOrEmptyFieldIsNull() {
        assertNull(TvOffConfig.parse(listOf("token=abc")))
        assertNull(TvOffConfig.parse(listOf("token=", "device=d")))
        assertNull(TvOffConfig.parse(emptyList()))
    }

    @Test fun urlEncodesValues() {
        val url = TvOffConfig.triggerUrl(TvOffConfig.Config("a b&c", "tv/1"))
        assertEquals("https://api-v3.voicemonkey.io/trigger?token=a+b%26c&device=tv%2F1", url)
    }

    @Test fun retriesOnlyWhenRequestDidNotGoOutOrServerFailed() {
        assertTrue(TvOffConfig.shouldRetry(TvOffConfig.CONNECT_FAILED))
        assertTrue(TvOffConfig.shouldRetry(503))
        // Conectou e não veio resposta: pode ter rodado; repetir dispararia a rotina duas vezes.
        assertFalse(TvOffConfig.shouldRetry(null))
        assertFalse(TvOffConfig.shouldRetry(200))
        assertFalse(TvOffConfig.shouldRetry(401))
    }

    @Test fun parseDeviceOnly() {
        assertEquals("tv-ligar", TvOffConfig.parseDevice(listOf(" device = tv-ligar \r")))
        assertEquals(null, TvOffConfig.parseDevice(listOf("token=x", "device=")))
        assertEquals(null, TvOffConfig.parseDevice(emptyList()))
    }
}
