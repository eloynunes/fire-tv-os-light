package com.firetvoslight.launcher.core

import com.firetvoslight.launcher.core.InstallConfirmPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallConfirmPolicyTest {
    private val now = 1_000_000L
    private val marker = InstallConfirmPolicy.Marker("TV Light", now + 60_000)
    private val installer = "com.android.packageinstaller"
    private val installers = InstallConfirmPolicy.INSTALLERS

    private fun decide(
        m: InstallConfirmPolicy.Marker? = marker, usb: Long = 0, pkg: String? = installer,
        text: String = "Deseja atualizar TV Light?", set: Set<String> = installers,
    ) = InstallConfirmPolicy.decide(m, usb, now, pkg, set, text)

    @Test fun confirmsOurInstallInInstallerWindow() {
        assertEquals(Action.CONFIRM_INSTALL, decide())
        assertEquals(Action.CONFIRM_INSTALL, decide(pkg = "com.google.android.packageinstaller", text = "tv light"))
        assertEquals(Action.CONFIRM_INSTALL, decide(pkg = "outro.instalador", set = installers + "outro.instalador"))
    }

    @Test fun ignoresOtherAppsInstall() {
        assertEquals(Action.NONE, decide(text = "Deseja instalar Netflix?"))
    }

    @Test fun ignoresExpiredOrMissingMarker() {
        assertEquals(Action.NONE, decide(m = InstallConfirmPolicy.Marker("TV Light", now)))
        assertEquals(Action.NONE, decide(m = null))
    }

    @Test fun ignoresWrongWindow() {
        assertEquals(Action.NONE, decide(pkg = "com.netflix.ninja"))
        assertEquals(Action.NONE, decide(pkg = null))
    }

    @Test fun usbAlwaysOnlyInWindowAndNamingCompanion() {
        val text = "Permitir que Rede por cabo acesse o dispositivo USB?"
        assertEquals(Action.ALLOW_USB, decide(m = null, usb = now + 1, pkg = "com.android.systemui", text = text))
        assertEquals(Action.NONE, decide(m = null, usb = now, pkg = "com.android.systemui", text = text))
        assertEquals(Action.NONE, decide(m = null, usb = now + 1, pkg = "com.android.systemui", text = "Permitir que Outro app acesse o USB?"))
        // Mesmo texto fora da System UI (um app imitando o diálogo) não recebe clique.
        assertEquals(Action.NONE, decide(m = null, usb = now + 1, pkg = "com.example.fake", text = text))
    }

    @Test fun buttons() {
        assertTrue(InstallConfirmPolicy.isConfirmButton("com.android.packageinstaller:id/ok_button", "qualquer", false))
        assertTrue(InstallConfirmPolicy.isConfirmButton("com.android.packageinstaller:id/done_button", null, false))
        assertTrue(InstallConfirmPolicy.isConfirmButton(null, " Atualizar ", true))
        assertTrue(InstallConfirmPolicy.isConfirmButton("android:id/button1", "Concluído", true))
        assertFalse(InstallConfirmPolicy.isConfirmButton("com.android.packageinstaller:id/launch_button", "Abrir", true))
        assertFalse(InstallConfirmPolicy.isConfirmButton(null, "Open", true))
        assertFalse(InstallConfirmPolicy.isConfirmButton(null, "Instalar", false)) // título, não botão
        assertFalse(InstallConfirmPolicy.isConfirmButton("android:id/button2", "Cancelar", true))
    }
}
