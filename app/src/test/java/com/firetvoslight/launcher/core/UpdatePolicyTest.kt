package com.firetvoslight.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val sha = "a".repeat(64)
    private fun entry(pkg: String, code: Int, url: String = "https://example.test/x.apk", hash: String = sha) =
        """{"package":"$pkg","versionCode":$code,"versionName":"v$code","url":"$url","sha256":"$hash","size":1234}"""
    private fun manifest(vararg e: String, schema: Int = 1) = """{"schema":$schema,"packages":[${e.joinToString(",")}]}"""

    private fun pkg(name: String, code: Long) = UpdatePkg(name, code, "v", "https://example.test/a.apk", sha, 10)

    // ---------- manifesto ----------

    @Test fun parsesValidManifest() {
        val r = UpdatePolicy.parse(manifest(entry(UpdatePolicy.CABLE, 2), entry(UpdatePolicy.LAUNCHER, 5)))!!
        assertEquals(listOf(UpdatePolicy.CABLE, UpdatePolicy.LAUNCHER), r.map { it.pkg })
        assertEquals(5L, r[1].versionCode)
        assertEquals(1234L, r[0].size)
    }

    @Test fun malformedManifestIsNull() {
        assertNull(UpdatePolicy.parse("não é json"))
        assertNull(UpdatePolicy.parse("""{"schema":1}"""))
        assertNull(UpdatePolicy.parse(manifest(schema = 2)))
    }

    @Test fun dropsUnknownPackageAndBadEntries() {
        val r = UpdatePolicy.parse(
            manifest(
                entry("com.example.other", 9),
                entry(UpdatePolicy.CABLE, 2, url = "http://example.test/x.apk"),
                entry(UpdatePolicy.CABLE, 2, hash = "xyz"),
                entry(UpdatePolicy.LAUNCHER, 5),
            ),
        )!!
        assertEquals(listOf(UpdatePolicy.LAUNCHER), r.map { it.pkg })
    }

    // ---------- decisão ----------

    @Test fun planOrdersCableFirstLauncherLast() {
        val all = listOf(pkg(UpdatePolicy.LAUNCHER, 5), pkg(UpdatePolicy.CABLE, 2))
        val r = UpdatePolicy.plan(all) { if (it == UpdatePolicy.LAUNCHER) 4L else 1L }
        assertEquals(listOf(UpdatePolicy.CABLE, UpdatePolicy.LAUNCHER), r.map { it.pkg })
    }

    @Test fun planSkipsLowerOrEqualVersion() {
        val all = listOf(pkg(UpdatePolicy.LAUNCHER, 5), pkg(UpdatePolicy.CABLE, 2))
        val r = UpdatePolicy.plan(all) { if (it == UpdatePolicy.LAUNCHER) 5L else 3L }
        assertTrue(r.isEmpty())
    }

    @Test fun planNeverInstallsCompanionWhenAbsent() {
        val all = listOf(pkg(UpdatePolicy.LAUNCHER, 5), pkg(UpdatePolicy.CABLE, 2))
        val r = UpdatePolicy.plan(all) { if (it == UpdatePolicy.LAUNCHER) 4L else null }
        assertEquals(listOf(UpdatePolicy.LAUNCHER), r.map { it.pkg })
    }

    // ---------- certificado ----------

    @Test fun certPinMatchesOnlyExactSingleSigner() {
        assertTrue(UpdatePolicy.certOk(listOf(UpdatePolicy.CERT_PIN)))
        assertTrue(UpdatePolicy.certOk(listOf(UpdatePolicy.CERT_PIN.uppercase())))
        assertFalse(UpdatePolicy.certOk(emptyList()))
        assertFalse(UpdatePolicy.certOk(listOf("0".repeat(64))))
        assertFalse(UpdatePolicy.certOk(listOf(UpdatePolicy.CERT_PIN, "0".repeat(64))))
    }

    // ---------- ociosidade ----------

    private val twoMin = UpdatePolicy.IDLE_KEY_MS

    @Test fun idleOnHomeAfterTwoMinutesWithoutKeys() {
        assertTrue(UpdatePolicy.isIdle(foreground = true, musicActive = false, interactive = true, msSinceKey = twoMin))
        assertFalse(UpdatePolicy.isIdle(true, false, true, twoMin - 1))
    }

    @Test fun notIdleInAnotherAppOrWithAudio() {
        assertFalse(UpdatePolicy.isIdle(foreground = false, musicActive = false, interactive = true, msSinceKey = 10 * twoMin))
        assertFalse(UpdatePolicy.isIdle(true, musicActive = true, interactive = true, msSinceKey = 10 * twoMin))
    }

    @Test fun screenOffIsIdleUnlessAudioPlays() {
        assertTrue(UpdatePolicy.isIdle(foreground = false, musicActive = false, interactive = false, msSinceKey = 0))
        assertFalse(UpdatePolicy.isIdle(false, musicActive = true, interactive = false, msSinceKey = 0))
    }
}
