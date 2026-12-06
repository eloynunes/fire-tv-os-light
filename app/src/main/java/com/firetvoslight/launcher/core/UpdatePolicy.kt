package com.firetvoslight.launcher.core

import org.json.JSONException
import org.json.JSONObject

/** Um pacote anunciado no update.json. */
data class UpdatePkg(val pkg: String, val versionCode: Long, val versionName: String, val url: String, val sha256: String, val size: Long)

/** Regras puras do atualizador (sem Android): manifesto, o que baixar, certificado e ociosidade. */
object UpdatePolicy {
    const val LAUNCHER = "com.firetvoslight.launcher"
    const val CABLE = "com.firetvoslight.ethernet"

    /** Nome na tela do instalador; também é o texto que a janela precisa conter para o auto-confirmar. */
    val LABELS = mapOf(LAUNCHER to "TV Light", CABLE to "Rede por cabo")

    /** Ordem de instalação: o companheiro primeiro, o TV Light por último (ele se mata ao atualizar). */
    val ORDER = listOf(CABLE, LAUNCHER)

    /** SHA-256 público do certificado do projeto (a assinatura do APK novo tem de ser exatamente esta). */
    const val CERT_PIN = "cdf3fbfca79de9b92c6d4242bd90e0f44d34508da5341405706ef1af0f50f1a7"

    const val IDLE_KEY_MS = 2 * 60_000L
    private const val MAX_SIZE = 50L * 1024 * 1024
    private val HEX64 = Regex("[0-9a-f]{64}")

    /** Lê o manifesto. null = inválido (JSON ruim ou schema desconhecido). Entradas ruins ou fora da lista são descartadas. */
    fun parse(text: String): List<UpdatePkg>? = try {
        val root = JSONObject(text)
        if (root.optInt("schema") != 1) null else {
            val arr = root.getJSONArray("packages")
            (0 until arr.length()).mapNotNull { entry(arr.optJSONObject(it)) }.distinctBy { it.pkg }
        }
    } catch (_: JSONException) {
        null
    }

    private fun entry(o: JSONObject?): UpdatePkg? {
        if (o == null) return null
        val p = UpdatePkg(
            o.optString("package"), o.optLong("versionCode"), o.optString("versionName"),
            o.optString("url"), o.optString("sha256").lowercase(), o.optLong("size"),
        )
        val ok = p.pkg in LABELS && p.versionCode > 0 && p.url.startsWith("https://") &&
            HEX64.matches(p.sha256) && p.size in 1..MAX_SIZE
        return if (ok) p else null
    }

    /** O que precisa de atualização, já na ordem de instalação. Só o que já está instalado com versão menor. */
    fun plan(pkgs: List<UpdatePkg>, installed: (String) -> Long?): List<UpdatePkg> =
        ORDER.mapNotNull { name -> pkgs.firstOrNull { it.pkg == name } }
            .filter { p -> installed(p.pkg).let { it != null && p.versionCode > it } }

    /** O APK novo só vale se tiver um único assinante atual e ele for o certificado fixado. */
    fun certOk(currentSigners: List<String>): Boolean =
        currentSigners.size == 1 && currentSigners[0].equals(CERT_PIN, ignoreCase = true)

    /** Ocioso: sem áudio, e (tela apagada ou TV Light na frente sem tecla há 2 min). */
    fun isIdle(foreground: Boolean, musicActive: Boolean, interactive: Boolean, msSinceKey: Long): Boolean =
        !musicActive && (!interactive || (foreground && msSinceKey >= IDLE_KEY_MS))
}
