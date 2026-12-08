package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WhatsNewTest {
    @Test fun freshInstallIsSilent() = assertFalse(WhatsNew.shouldShow(10, null, wasUpdated = false))
    @Test fun firstUpdateWithoutRecordShows() = assertTrue(WhatsNew.shouldShow(10, null, wasUpdated = true))
    @Test fun newerVersionShowsOnce() {
        assertTrue(WhatsNew.shouldShow(11, 10, wasUpdated = true))
        assertFalse(WhatsNew.shouldShow(11, 11, wasUpdated = true))
    }

    @Test fun staleTextIsHidden() {
        assertTrue(WhatsNew.textMatches("0.6.1", "0.6.1"))
        assertFalse(WhatsNew.textMatches("0.5.0", "0.6.1"))
        assertFalse(WhatsNew.textMatches("0.6.1", null))
    }

    /** Trava: subir versionName sem reescrever as novidades (whats_new_for) reprova o build. */
    @Test fun whatsNewTextIsForCurrentVersion() {
        val gradle = File("build.gradle.kts").readText()
        val version = Regex("versionName\\s*=\\s*\"([^\"]+)\"").find(gradle)!!.groupValues[1]
        val xml = File("src/main/res/values/strings_whatsnew.xml").readText()
        val textFor = Regex("name=\"whats_new_for\"[^>]*>([^<]+)<").find(xml)!!.groupValues[1]
        assertEquals("Reescreva whats_new_body e whats_new_for para a versão $version", version, textFor)
    }
}
