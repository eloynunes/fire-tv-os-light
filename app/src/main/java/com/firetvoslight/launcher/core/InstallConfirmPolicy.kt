package com.firetvoslight.launcher.core

/**
 * Quando o serviço de acessibilidade pode clicar sozinho: só na tela do instalador que está instalando
 * o NOSSO pacote (marcador esperado e ainda válido), ou no diálogo de USB do companheiro logo após atualizá-lo.
 */
object InstallConfirmPolicy {
    /** Instalação que nós mesmos iniciamos: rótulo que a janela deve exibir e validade (ms de relógio). */
    data class Marker(val label: String, val until: Long)

    enum class Action { NONE, CONFIRM_INSTALL, ALLOW_USB }

    val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")

    /** Botões que aceitamos clicar. "Abrir"/"Open" e "Cancelar" ficam de fora de propósito. */
    private val CONFIRM_TEXTS = setOf("instalar", "install", "atualizar", "update", "concluído", "concluido", "done", "ok")

    fun isConfirmText(text: String?): Boolean = text?.trim()?.lowercase() in CONFIRM_TEXTS

    /** ok_button/done_button são o "Instalar/Atualizar/OK" e o "Concluído" do instalador (o "Abrir" é launch_button). */
    fun isConfirmButton(viewId: String?, text: String?, clickable: Boolean): Boolean =
        viewId?.endsWith(":id/ok_button") == true || viewId?.endsWith(":id/done_button") == true ||
            (clickable && isConfirmText(text))

    const val USB_ALWAYS_ID = "android:id/button3"

    /** O diálogo de permissão USB é do sistema (UsbPermissionActivity, na System UI). */
    val USB_DIALOG_PKGS = setOf("com.android.systemui")

    fun decide(
        marker: Marker?, usbUntil: Long, now: Long,
        windowPkg: String?, installerPkgs: Set<String>, windowText: String,
    ): Action = when {
        windowPkg == null -> Action.NONE
        marker != null && now < marker.until && windowPkg in installerPkgs &&
            windowText.contains(marker.label, ignoreCase = true) -> Action.CONFIRM_INSTALL
        // Diálogo do sistema citando o companheiro, e só quando nós o esperamos: logo após atualizar o companheiro
        // ou com o próprio companheiro informando que pediu a permissão (o Fire OS não a mantém após reiniciar).
        now < usbUntil && windowPkg in USB_DIALOG_PKGS && windowText.contains(UpdatePolicy.LABELS.getValue(UpdatePolicy.CABLE), ignoreCase = true) -> Action.ALLOW_USB
        else -> Action.NONE
    }
}
