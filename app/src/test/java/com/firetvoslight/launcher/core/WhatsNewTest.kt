package com.firetvoslight.launcher.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewTest {
    @Test fun freshInstallIsSilent() = assertFalse(WhatsNew.shouldShow(10, null, wasUpdated = false))
    @Test fun firstUpdateWithoutRecordShows() = assertTrue(WhatsNew.shouldShow(10, null, wasUpdated = true))
    @Test fun newerVersionShowsOnce() {
        assertTrue(WhatsNew.shouldShow(11, 10, wasUpdated = true))
        assertFalse(WhatsNew.shouldShow(11, 11, wasUpdated = true))
    }
}
