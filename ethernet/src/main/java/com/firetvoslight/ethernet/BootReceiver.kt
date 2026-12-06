package com.firetvoslight.ethernet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Liga o serviço ao iniciar o aparelho e depois de atualizar o app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        CableService.log("boot: ${intent.action}")
        CableService.start(context)
    }
}
