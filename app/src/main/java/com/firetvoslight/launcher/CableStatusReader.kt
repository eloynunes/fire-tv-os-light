package com.firetvoslight.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.firetvoslight.launcher.core.CableStatus

/** Lê o status do app companheiro de rede por cabo. Qualquer falha significa "não disponível". */
object CableStatusReader {
    const val PACKAGE = "com.firetvoslight.ethernet"
    private val URI: Uri = Uri.parse("content://$PACKAGE.status/status")

    /** Bloqueante (pode iniciar o processo do companheiro): chamar fora da thread principal. */
    fun read(ctx: Context): CableStatus? = try {
        ctx.contentResolver.query(URI, arrayOf("title", "ok"), null, null, null)?.use { c ->
            // Por nome: o provider devolve todas as colunas (fase, título, ...) mesmo com projeção.
            if (c.moveToFirst()) CableStatus.from(c.getString(c.getColumnIndexOrThrow("title")), c.getInt(c.getColumnIndexOrThrow("ok"))) else null
        }
    } catch (_: Exception) {
        null
    }

    /** Fase bruta do companheiro ("ONLINE", "NEEDS_PERMISSION", ...); null se indisponível. Bloqueante. */
    fun phase(ctx: Context): String? = try {
        ctx.contentResolver.query(URI, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow("phase")) else null
        }
    } catch (_: Exception) {
        null
    }

    /** True quando o companheiro está esperando a autorização USB que ele mesmo pediu. Bloqueante. */
    fun needsUsbPermission(ctx: Context): Boolean = phase(ctx) == "NEEDS_PERMISSION"

    fun detailsIntent(): Intent =
        Intent().setComponent(ComponentName(PACKAGE, "$PACKAGE.StatusActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
