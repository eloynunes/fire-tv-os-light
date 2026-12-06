package com.firetvoslight.ethernet.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

object EcmCandidates {
    const val REALTEK_VID = 0x0bda
    const val RTL8153_PID = 0x8153

    /** Realtek 0bda:8153 primeiro; depois qualquer dispositivo com interface CDC-ECM (classe 2/subclasse 6). Não abre o dispositivo. */
    fun find(usb: UsbManager): UsbDevice? {
        val all = usb.deviceList.values
        return all.firstOrNull { it.vendorId == REALTEK_VID && it.productId == RTL8153_PID }
            ?: all.firstOrNull { hasEcmInterface(it) }
    }

    /**
     * Adaptadores falados pelo driver de fabricante [Rtl8153Device] (configuração 1). Só o RTL8153B
     * tem a inicialização implementada; se o chip for outro, a sessão cai para o modo ECM.
     */
    fun usesRealtekDriver(d: UsbDevice): Boolean = d.vendorId == REALTEK_VID && d.productId == RTL8153_PID

    fun hasEcmInterface(d: UsbDevice): Boolean {
        for (i in 0 until d.configurationCount) {
            val cfg = d.getConfiguration(i)
            for (j in 0 until cfg.interfaceCount) {
                val itf = cfg.getInterface(j)
                if (itf.interfaceClass == UsbConstants.USB_CLASS_COMM && itf.interfaceSubclass == 6) return true
            }
        }
        return false
    }
}
