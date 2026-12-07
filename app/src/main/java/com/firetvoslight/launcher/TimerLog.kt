package com.firetvoslight.launcher

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro curto do timer num arquivo da pasta do app (`timer-log.txt`, lido por ADB). O registro do sistema
 * do Fire se apaga em poucas horas; este guarda as últimas linhas para entender a noite seguinte.
 * Sem token nem nada privado: só horário e resultado.
 */
object TimerLog {
    private const val FILE = "timer-log.txt"
    private const val KEEP = 80

    @Synchronized
    fun add(ctx: Context, msg: String) {
        runCatching {
            val f = File(ctx.getExternalFilesDir(null) ?: return, FILE)
            val stamp = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            val lines = (if (f.isFile) f.readLines() else emptyList()) + "$stamp $msg"
            f.writeText(lines.takeLast(KEEP).joinToString("\n", postfix = "\n"))
        }
    }
}
