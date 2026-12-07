package com.firetvoslight.launcher

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.firetvoslight.launcher.core.InstallConfirmPolicy
import com.firetvoslight.launcher.core.UpdatePkg
import com.firetvoslight.launcher.core.UpdatePolicy
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Atualização automática pelo GitHub Releases: baixa em silêncio (job diário), confere hash/pacote/versão/certificado
 * e só instala com a TV ociosa. A confirmação do instalador é clicada pelo HomeRedirectService (ver InstallConfirmPolicy).
 * Só funciona no Android 9+ (API 28): o APK do TV Light tem a assinatura v1/v2 da chave antiga e a nova só na v3,
 * que antes do 28 não dá para conferir; abaixo disso o atualizador fica inativo.
 */
@SuppressLint("NewApi") // tudo abaixo passa por `supported` (API 28+)
object Updater {
    private const val TAG = "TVLight"
    const val MANIFEST_URL = "https://github.com/eloynunes/fire-tv-os-light/releases/latest/download/update.json"
    const val ACTION_RESULT = "com.firetvoslight.launcher.INSTALL_RESULT"
    private const val JOB_ID = 7301
    private const val DAY_MS = 24 * 60 * 60_000L
    private const val EXPECT_MS = 2 * 60_000L // tempo para o instalador aparecer e ser confirmado
    private const val AFTER_OK_MS = 25_000L // mantém o marcador após o sucesso para fechar a tela "Concluído"
    private const val USB_MS = 15 * 60_000L // janela para o diálogo de USB do companheiro reaparecer
    private const val MAX_JSON = 64L * 1024

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 28

    /** TV Light (MainActivity) na frente; e o instante da última tecla nele. Alimentados pela MainActivity. */
    @Volatile var foreground = false
    @Volatile var lastKeyAt = SystemClock.elapsedRealtime()

    private val io = Executors.newSingleThreadExecutor()

    private fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.filesDir, "updates").apply { mkdirs() }
    private fun file(ctx: Context, pkg: String) = File(dir(ctx), "$pkg.apk")

    // ---------- estado lido pela interface e pelo serviço de acessibilidade ----------

    fun lastCheck(ctx: Context) = prefs(ctx).getLong("last", 0L)
    fun lastOk(ctx: Context) = prefs(ctx).getBoolean("ok", false)

    /** Instalação em andamento que nós iniciamos (nula se vencida). */
    fun marker(ctx: Context): InstallConfirmPolicy.Marker? {
        val p = prefs(ctx)
        val until = p.getLong("exp_until", 0L)
        val label = p.getString("exp_label", null)
        return if (label != null && System.currentTimeMillis() < until) InstallConfirmPolicy.Marker(label, until) else null
    }

    fun usbUntil(ctx: Context) = prefs(ctx).getLong("usb_until", 0L)
    fun armed(ctx: Context) = marker(ctx) != null || System.currentTimeMillis() < usbUntil(ctx)

    /** Baixados, verificados no download e ainda mais novos que o instalado, na ordem de instalação. */
    fun pending(ctx: Context): List<UpdatePkg> {
        if (!supported) return emptyList()
        val all = prefs(ctx).getString("manifest", null)?.let(UpdatePolicy::parse) ?: return emptyList()
        return UpdatePolicy.plan(all) { installedVersion(ctx, it) }.filter { file(ctx, it.pkg).isFile }
    }

    private fun installedVersion(ctx: Context, pkg: String): Long? = try {
        ctx.packageManager.getPackageInfo(pkg, 0).longVersionCode
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    // ---------- agendamento e pontos de entrada ----------

    /** Job diário com rede, que sobrevive ao reboot (RECEIVE_BOOT_COMPLETED). Idempotente. */
    fun schedule(ctx: Context) {
        if (!supported) return
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(DAY_MS).setPersisted(true).build(),
        )
    }

    /** Ao abrir o TV Light: garante o job e verifica na hora se a última verificação passou de 24 h. */
    fun onLauncherStart(ctx: Context) {
        if (!supported) return
        schedule(ctx)
        if (System.currentTimeMillis() - lastCheck(ctx) > DAY_MS) checkAsync(ctx) {}
    }

    /** Verifica/baixa e, se a TV estiver ociosa, instala. [done] roda na thread de trabalho. */
    fun checkAsync(ctx: Context, done: () -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            try {
                if (supported) {
                    check(app)
                    installNext(app, force = false)
                }
            } finally {
                done()
            }
        }
    }

    /** Instala o próximo baixado se ocioso; [force] (o usuário pediu) ignora a ociosidade. */
    fun maybeInstall(ctx: Context, force: Boolean) {
        val app = ctx.applicationContext
        if (supported) io.execute { installNext(app, force) }
    }

    // ---------- verificar e baixar ----------

    private fun check(ctx: Context) {
        val ok = try {
            doCheck(ctx)
            true
        } catch (e: Exception) {
            Log.w(TAG, "update check failed: ${e.javaClass.simpleName}")
            false
        }
        prefs(ctx).edit().putLong("last", System.currentTimeMillis()).putBoolean("ok", ok).apply()
    }

    private fun doCheck(ctx: Context) {
        val text = java.io.ByteArrayOutputStream().also { get(MANIFEST_URL, MAX_JSON, it) }.toString("UTF-8")
        val all = UpdatePolicy.parse(text) ?: throw IOException("manifesto inválido")
        prefs(ctx).edit().putString("manifest", text).apply()
        val todo = UpdatePolicy.plan(all) { installedVersion(ctx, it) }
        // Apaga downloads velhos: tudo que não é o APK de uma atualização ainda necessária.
        dir(ctx).listFiles()?.forEach { f -> if (todo.none { f.name == "${it.pkg}.apk" }) f.delete() }
        for (p in todo) {
            val dest = file(ctx, p.pkg)
            if (dest.isFile && verify(ctx, dest, p)) continue
            val tmp = File(dir(ctx), "${p.pkg}.dl.apk")
            tmp.outputStream().use { get(p.url, p.size, it) }
            if (verify(ctx, tmp, p) && !tmp.renameTo(dest)) tmp.delete()
        }
    }

    /** GET https seguindo redirecionamentos à mão (HttpURLConnection não segue entre hosts). Corpo limitado a [max] bytes. */
    private fun get(first: String, max: Long, sink: java.io.OutputStream) {
        var url = first
        repeat(6) {
            if (!url.startsWith("https://")) throw IOException("só https")
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            try {
                when (val code = c.responseCode) {
                    200 -> return c.inputStream.use { ins ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > max) throw IOException("resposta maior que o esperado")
                            sink.write(buf, 0, n)
                        }
                    }
                    301, 302, 303, 307, 308 ->
                        url = URL(URL(url), c.getHeaderField("Location") ?: throw IOException("redirect sem Location")).toString()
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("redirecionamentos demais")
    }

    /** Hash, pacote da lista, versão maior que a instalada e certificado fixado. Qualquer falha apaga o arquivo. */
    private fun verify(ctx: Context, f: File, p: UpdatePkg): Boolean {
        val why = when {
            !f.isFile -> "ausente"
            sha256(f) != p.sha256 -> "sha256 diferente"
            else -> {
                // Android 9 só coleta os certificados de um APK em arquivo se GET_SIGNATURES vier junto;
                // sem ele, signingInfo volta nulo e todo update seria rejeitado (visto no Fire OS 7).
                @Suppress("DEPRECATION")
                val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                val info = ctx.packageManager.getPackageArchiveInfo(f.path, flags)
                val installed = installedVersion(ctx, p.pkg)
                when {
                    info == null -> "APK ilegível"
                    info.packageName != p.pkg || info.packageName !in UpdatePolicy.LABELS -> "pacote fora da lista"
                    installed == null || info.longVersionCode <= installed -> "versão não é maior"
                    !UpdatePolicy.certOk(signers(info)) -> "certificado diferente do fixado"
                    else -> null
                }
            }
        }
        if (why != null) {
            Log.w(TAG, "update rejeitado ${p.pkg}: $why")
            f.delete()
        }
        return why == null
    }

    /** SHA-256 (hex) do(s) assinante(s) atual(is); com rotação v3 é o certificado novo, não o da cadeia antiga. */
    private fun signers(info: android.content.pm.PackageInfo): List<String> =
        info.signingInfo?.apkContentsSigners?.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.orEmpty()

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(16 * 1024)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        return hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // ---------- instalar ----------

    private fun installNext(ctx: Context, force: Boolean) {
        if (marker(ctx) != null) return // uma instalação por vez
        val p = pending(ctx).firstOrNull() ?: return
        if (!force && !idle(ctx)) return
        // Timer correndo: instalar mataria o app na hora de chamar a Alexa e a TV ficaria ligada. Fica para depois.
        if (!force && SleepTimerController.endAt(ctx) != null) return
        val f = file(ctx, p.pkg)
        if (verify(ctx, f, p)) commit(ctx, f, p)
    }

    private fun idle(ctx: Context) = UpdatePolicy.isIdle(
        foreground,
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive,
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive,
        SystemClock.elapsedRealtime() - lastKeyAt,
    )

    private fun commit(ctx: Context, f: File, p: UpdatePkg) {
        val pi = ctx.packageManager.packageInstaller
        pi.mySessions.forEach { pi.abandonSession(it.sessionId) } // sobras de tentativas anteriores
        val id = pi.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                .apply { setAppPackageName(p.pkg); setSize(f.length()) },
        )
        try {
            pi.openSession(id).use { s ->
                f.inputStream().use { i -> s.openWrite("apk", 0, f.length()).use { o -> i.copyTo(o); s.fsync(o) } }
                // Marcador ANTES do commit: o instalador pode aparecer antes de qualquer outra coisa acontecer.
                val now = System.currentTimeMillis()
                prefs(ctx).edit().putString("exp_label", UpdatePolicy.LABELS.getValue(p.pkg)).putLong("exp_until", now + EXPECT_MS)
                    .apply { if (p.pkg == UpdatePolicy.CABLE) putLong("usb_until", now + USB_MS) }.apply()
                val intent = Intent(ctx, UpdateReceiver::class.java).setAction(ACTION_RESULT)
                // O sistema acrescenta extras ao intent de resultado: precisa ser mutável.
                val pend = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pend.intentSender)
            }
            f.delete() // o sistema já tem a cópia; se falhar, a próxima verificação baixa de novo
        } catch (e: Exception) {
            Log.w(TAG, "install session failed: ${e.javaClass.simpleName}")
            pi.abandonSession(id)
            prefs(ctx).edit().putLong("exp_until", 0L).apply()
        }
    }

    /** Resultado da sessão (receiver não exportado). */
    @Suppress("DEPRECATION")
    fun onInstallResult(ctx: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS ->
                prefs(ctx).edit().putLong("exp_until", System.currentTimeMillis() + AFTER_OK_MS).apply()
            else -> {
                Log.w(TAG, "install status=$st")
                prefs(ctx).edit().putLong("exp_until", 0L).apply()
            }
        }
    }
}

/** Dispara a verificação diária (o job só roda com rede). */
class UpdateJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Updater.checkAsync(applicationContext) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

/** Boot e auto-atualização reagendam o job; o resultado do instalador chega aqui. Não exportado. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Updater.ACTION_RESULT -> Updater.onInstallResult(c, i)
            Intent.ACTION_BOOT_COMPLETED -> { Updater.schedule(c); SleepTimerController.cancel(c) } // timer não sobrevive ao reinício
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Updater.schedule(c)
                SleepTimerController.restore(c) // a atualização apaga os alarmes do app
                // Só traz o TV Light de volta se alguém está assistindo; com a tela apagada, não acende nada.
                if ((c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) {
                    c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }
}
