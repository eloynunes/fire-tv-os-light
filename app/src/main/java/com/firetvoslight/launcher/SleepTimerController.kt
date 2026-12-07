package com.firetvoslight.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.firetvoslight.launcher.core.SleepTimer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Timer para desligar a TV. Guarda o fim marcado, agenda um alarme por etapa (aviso de 5 min,
 * aviso de 1 min, desligar) e pede ao serviço de acessibilidade os avisos e o desligamento.
 * Sem o serviço ativo não há como desligar: o timer é cancelado na hora marcada.
 */
object SleepTimerController {
    private const val TAG = "TVLightTimer"
    private const val PREFS = "sleep_timer"
    private const val KEY_END = "end_at"
    private const val KEY_OPTION = "option"
    private const val KEY_HANDLED = "handled"
    private const val REQ = 41
    private const val ALEXA_SETTLE_MS = 6_000L

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Fim marcado (relógio de parede, ms) ou null sem timer. */
    fun endAt(ctx: Context): Long? = sp(ctx).getLong(KEY_END, 0L).takeIf { it > 0 }

    /** Tempo escolhido por último (para o próximo OK avançar a partir dele). */
    fun option(ctx: Context): Int? = endAt(ctx)?.let { sp(ctx).getInt(KEY_OPTION, 0).takeIf { o -> o > 0 } }

    /** OK no item da home: avança 15 → 30 → … → 120 → desligado. */
    fun cycle(ctx: Context) = set(ctx, SleepTimer.next(option(ctx)))

    /** Liga com [minutes] a partir de agora, ou cancela com null. */
    fun set(ctx: Context, minutes: Int?) {
        if (minutes == null) { cancel(ctx); return }
        start(ctx, System.currentTimeMillis() + minutes * 60_000L, minutes)
    }

    /** Teste pelo ADM/ADB: timer curto de [seconds] (não aparece na interface). */
    fun test(ctx: Context, seconds: Int) {
        start(ctx, System.currentTimeMillis() + seconds.coerceIn(10, 600) * 1000L, 1)
    }

    fun cancel(ctx: Context) {
        sp(ctx).edit().clear().apply()
        alarms(ctx).cancel(pending(ctx))
        Log.i(TAG, "timer cancelado")
        changed()
    }

    /** Reagenda depois de uma atualização do app (que apaga os alarmes). */
    fun restore(ctx: Context) {
        val end = endAt(ctx) ?: return
        if (end <= System.currentTimeMillis()) cancel(ctx) else schedule(ctx, end, handled(ctx))
    }

    private fun start(ctx: Context, endAt: Long, option: Int) {
        sp(ctx).edit().putLong(KEY_END, endAt).putInt(KEY_OPTION, option).remove(KEY_HANDLED).apply()
        schedule(ctx, endAt, null)
        Log.i(TAG, "timer: $option min")
        changed()
    }

    private fun schedule(ctx: Context, endAt: Long, handled: SleepTimer.Stage?) {
        val at = SleepTimer.nextAlarm(endAt, System.currentTimeMillis(), handled)
        val am = alarms(ctx)
        if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
        else am.setExact(AlarmManager.RTC_WAKEUP, at, pending(ctx))
    }

    /** Alarme tocou: faz a etapa da vez e agenda a próxima. */
    fun onAlarm(ctx: Context) {
        val end = endAt(ctx) ?: return
        val now = System.currentTimeMillis()
        val stage = SleepTimer.stage(end, now) ?: run { schedule(ctx, end, handled(ctx)); return }
        // A TV já está dormindo (desligada pelo controle): nada a fazer.
        if (!(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) { cancel(ctx); return }
        if (stage == handled(ctx)) { schedule(ctx, end, stage); return }
        sp(ctx).edit().putString(KEY_HANDLED, stage.name).apply()
        when (stage) {
            SleepTimer.Stage.WARN_EARLY -> HomeRedirectService.timerNotice(ctx.getString(R.string.timer_warn_early))
            SleepTimer.Stage.WARN_LAST -> HomeRedirectService.timerPrompt()
            SleepTimer.Stage.OFF -> {
                cancel(ctx)
                // Primeiro a TV (pela Alexa, precisa de rede), depois o Fire dorme.
                val app = ctx.applicationContext
                Thread {
                    val viaAlexa = TvPowerOff.trigger(app)
                    // O "desligar TV" da Alexa abre a home da Amazon ~1 s depois. O Fire espera acordado para o
                    // TV Light voltar à frente antes de dormir; a TV já está apagada, ninguém vê a troca.
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        // Marcou outro timer enquanto a Alexa era chamada: o Fire continua ligado.
                        if (endAt(app) != null) { Log.i(TAG, "desligar: timer novo, Fire segue ligado"); return@postDelayed }
                        val ok = HomeRedirectService.sleepNow()
                        Log.i(TAG, "desligar: ${if (ok) "pedido" else "serviço inativo"}")
                    }, if (viaAlexa) ALEXA_SETTLE_MS else 0L)
                }.start()
                return
            }
        }
        schedule(ctx, end, stage)
        changed()
    }

    private fun handled(ctx: Context): SleepTimer.Stage? =
        sp(ctx).getString(KEY_HANDLED, null)?.let { n -> SleepTimer.Stage.values().firstOrNull { it.name == n } }

    private fun alarms(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx.applicationContext, REQ, Intent(ctx.applicationContext, SleepTimerReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun changed() = listeners.forEach { it() }
}

class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = SleepTimerController.onAlarm(c)
}

/** Só o ADB manda (exige DUMP): `am broadcast -a com.firetvoslight.launcher.TIMER_TEST --ei seconds 60`. */
class SleepTimerTestReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = SleepTimerController.test(c, i.getIntExtra("seconds", 60))
}
