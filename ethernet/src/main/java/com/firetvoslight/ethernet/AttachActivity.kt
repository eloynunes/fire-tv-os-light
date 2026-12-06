package com.firetvoslight.ethernet

import android.app.Activity
import android.os.Bundle

/**
 * Tela invisível que o Android abre quando o adaptador é conectado (USB_DEVICE_ATTACHED só é entregue a
 * Activities). Como o app é o padrão para esse adaptador, o Android já concede o acesso USB ao abri-la.
 * Ela só acorda o serviço e some, sem aparecer na TV.
 */
class AttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CableService.start(this)
        finish()
        overridePendingTransition(0, 0)
    }
}
