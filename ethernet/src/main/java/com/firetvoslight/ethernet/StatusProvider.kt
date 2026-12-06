package com.firetvoslight.ethernet

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Resumo do status para o TV Light (Ajustes). Protegido por permissão de assinatura:
 * só apps assinados com a mesma chave conseguem ler. Uma linha: fase, título, detalhes, ok(1/0).
 */
class StatusProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        // Se o processo nasceu pela consulta, garante que o serviço também está de pé.
        context?.let { runCatching { CableService.start(it) } }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val s = CableState.current
        val (headline, ok) = StatusText.headline(s)
        return MatrixCursor(arrayOf("phase", "title", "details", "ok")).apply {
            addRow(arrayOf(s.phase.name, headline, StatusText.details(s).joinToString("\n"), if (ok) 1 else 0))
        }
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.item/vnd.firetvoslight.cable"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
