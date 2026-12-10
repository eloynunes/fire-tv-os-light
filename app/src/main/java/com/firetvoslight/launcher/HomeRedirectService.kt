package com.firetvoslight.launcher

import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.firetvoslight.launcher.core.AppEntry
import com.firetvoslight.launcher.core.HomeRedirectPolicy
import com.firetvoslight.launcher.core.InstallConfirmPolicy
import com.firetvoslight.launcher.core.KeyAction
import com.firetvoslight.launcher.core.KeyMap
import com.firetvoslight.launcher.core.LiveEscape
import com.firetvoslight.launcher.core.RemoteKey
import com.firetvoslight.launcher.core.Section
import com.firetvoslight.launcher.core.SystemStart
import com.firetvoslight.launcher.core.TvWake

/**
 * Faz o botão Home abrir o TV Light. O Fire OS não deixa desativar a Home da Amazon nem entrega o botão Home
 * a apps, e o Android segura aberturas de apps por alguns segundos após o Home. Por isso, quando a Home da
 * Amazon aparece, mostramos na hora uma "cortina" que é o próprio TV Light, funcionando (o controle já navega),
 * e pedimos a abertura da Activity; a cortina sai quando ela assume. Ativado/desativado via scripts/home-lock.sh.
 */
class HomeRedirectService : AccessibilityService(), LauncherScreen.Host {

    private val main = Handler(Looper.getMainLooper())
    private var screen: LauncherScreen? = null
    private var curtain: FrameLayout? = null
    private var notice: TextView? = null
    private var shown = false
    private var launchingPkg: String? = null
    private var pendingAppIntent: Intent? = null
    private var timer: TimerOverlay? = null
    @Volatile private var tvOnRequestAt = 0L
    private var liveTries = 0
    private var liveDoneAt = 0L
    private var liveStartedAt = 0L
    private var liveSeen = false
    private var liveReturns = 0
    /** App que estava na tela quando o botão de TV ao vivo foi apertado (para reabrir por cima do guia). */
    private var livePrevPkg: String? = null
    /** Pacote do último evento de janela (quem está na frente, mesmo atrás da cobertura). */
    private var topPkg: String? = null
    /** Último app aberto de verdade (com ícone), visto pelos eventos de janela. */
    private var lastAppPkg: String? = null
    private val launchable = HashMap<String, Boolean>()
    private var logWatcher: SystemLogWatcher? = null
    private var livePicker = false
    private val dropCurtain = Runnable {
        cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
        cancelPendingApp()
        hideCurtain()
    }

    private fun cancelPendingApp() {
        pendingAppIntent?.let { cancelAlarm(this, it, REQ_APP) }
        pendingAppIntent = null
    }

    override fun onServiceConnected() {
        instance = this
        timer = TimerOverlay(this)
        // Registro do sistema (com READ_LOGS): reage ao botão no instante do aperto, antes de a tela mudar.
        logWatcher = SystemLogWatcher(this, ::onSystemStart, ::onRemoteKey).also { it.start() }
        LauncherRepo.init(this)
        LauncherRepo.store.homeLockDesired = true
        // A conexão do serviço não altera preferências de Home por root.
        // O redirecionamento por acessibilidade abaixo permanece como alternativa.
        // Monta a cortina com antecedência para o primeiro Home já ser instantâneo.
        main.postDelayed({ if (instance === this) ensureCurtain() }, 2000)
        // Após reiniciar, o pedido de USB do companheiro pode já estar na tela antes de o serviço ligar.
        main.postDelayed({ if (instance === this) checkUsbDialog() }, 3000)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
        cancelPendingApp()
        hideCurtain()
        timer?.hideAll()
        timer = null
        logWatcher?.stop()
        logWatcher = null
        screen?.let { LauncherRepo.removeListener(it) }
        screen = null
        curtain = null
        notice = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()
        trackTop(pkg, event.className?.toString())
        if (pkg == LIVE_TV && livePicker) liveSeen = true
        if (pkg == LIVE_TV && LauncherRepo.store.liveButtonTimer && logWatcher?.active != true) {
            // Sem o registro do sistema, este evento é o primeiro sinal do botão (chega ~2 s depois do aperto).
            // Com o registro ativo, só o aperto do botão (linha do sistema) abre o timer; o guia aberto
            // por outro caminho (home da Amazon, app) fica.
            onLiveButton()
            return
        }
        if (pkg in InstallConfirmPolicy.USB_DIALOG_PKGS) checkUsbDialog()
        // Leitura de preferências e varredura de janelas só quando a janela é de instalador ou do pedido de USB.
        if ((pkg in installers || pkg in InstallConfirmPolicy.USB_DIALOG_PKGS) && Updater.armed(this)) {
            confirmTries = 0
            main.removeCallbacks(confirmTick)
            tryConfirm()
        }
        when (HomeRedirectPolicy.decide(event.packageName?.toString(), packageName, bypass, launchingPkg, event.className?.toString())) {
            HomeRedirectPolicy.Action.REDIRECT -> {
                showCurtain()
                openViaAlarm(Intent(this, MainActivity::class.java), REQ_LAUNCHER)
            }
            // O app escolhido na cortina abriu: a cortina já pode sair.
            HomeRedirectPolicy.Action.DISMISS -> {
                cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
                cancelPendingApp()
                hideCurtain()
            }
            // Saiu da Home da Amazon para outro app: o desvio pedido pelo usuário termina.
            HomeRedirectPolicy.Action.LEAVE -> {
                cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
                cancelPendingApp()
                hideCurtain()
                if (event.packageName?.toString() != AMAZON_HOME) bypass = false
            }
            HomeRedirectPolicy.Action.IGNORE -> Unit
        }
    }

    override fun onInterrupt() {
        cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
        cancelPendingApp()
        hideCurtain()
    }

    // ---------- timer ----------

    /**
     * O botão de TV ao vivo abre o app de TV ao vivo da Amazon (o Fire OS não entrega a tecla a apps).
     * Quando ele aparece, voltamos para o que estava na tela e abrimos a escolha do timer por cima.
     */
    /** Linha "START" do registro do sistema: botão de TV ao vivo ou Home, no instante do aperto. */
    private fun onSystemStart(kind: SystemStart.Kind) {
        when (kind) {
            SystemStart.Kind.LIVE_TV -> if (LauncherRepo.store.liveButtonTimer) onLiveButton()
            // O guia desenhou a tela: está na frente (o evento de janela pode não chegar atrás da cobertura).
            SystemStart.Kind.LIVE_TV_SHOWN -> { topPkg = LIVE_TV; if (livePicker) liveSeen = true }
            // Home: a cortina entra antes de a Home da Amazon aparecer (sem o "pisca" da Amazon).
            SystemStart.Kind.HOME -> if (!bypass && launchingPkg == null) {
                Log.i(TAG, "Home pelo registro do sistema")
                showCurtain()
                openViaAlarm(Intent(this, MainActivity::class.java), REQ_LAUNCHER)
            }
        }
    }

    /**
     * Botão do microfone com a TV desligada: pede à Alexa para ligá-la (rotina do Voice Monkey). A tela da
     * Alexa no Fire abre do mesmo jeito; o app não consegue impedir. Com a TV ligada, nada muda.
     */
    private fun onRemoteKey(name: String) {
        if (name != RemoteKey.MIC) return
        val app = applicationContext
        Thread {
            if (!TvPowerOff.onConfigured(app)) return@Thread
            val now = SystemClock.elapsedRealtime()
            val since = tvOnRequestAt.takeIf { it > 0 }?.let { now - it }
            val tvOn = TvPowerOff.tvOn(app)
            if (!TvWake.shouldTurnOn(tvOn, since)) {
                if (tvOn == false) TimerLog.add(app, "microfone: pedido recente, aguardando")
                return@Thread
            }
            tvOnRequestAt = now
            TimerLog.add(app, "microfone com TV desligada: chamando a Alexa para ligar")
            TimerLog.add(app, "Alexa (ligar) ${if (TvPowerOff.triggerOn(app)) "aceitou" else "falhou"}")
            // A Alexa às vezes perde o pedido (09/12): se a TV não voltou ao HDMI, pede de novo uma vez.
            Thread.sleep(TvWake.RETRY_MS)
            if (TvPowerOff.tvOn(app) == false) {
                TimerLog.add(app, "Alexa (ligar), 2º pedido ${if (TvPowerOff.triggerOn(app)) "aceito" else "falhou"}")
            }
        }.start()
    }

    private fun onLiveButton() {
        val now = SystemClock.uptimeMillis()
        // O guia manda vários eventos enquanto abre; um aperto só, e nada com a escolha já na tela.
        if (livePicker || timer?.cardShown == true || now - liveDoneAt < LIVE_COOLDOWN_MS) return
        if (!liveGuideEnabled()) {
            // Guia da Amazon desativado: o aperto não abre nada e o vídeo segue intacto. Só o cartão, na hora.
            Log.i(TAG, "botão TV ao vivo: timer (guia desativado)")
            liveDoneAt = now
            timer?.picker(cover = false)
            return
        }
        // Quem estava na tela antes do guia: a janela de app visível agora (o guia ainda não abriu) ou o último app.
        livePrevPkg = (appWindowPkg()?.takeIf { it != LIVE_TV && isLaunchable(it) } ?: lastAppPkg)?.takeIf { it != LIVE_TV }
        Log.i(TAG, "botão TV ao vivo: timer (antes: ${livePrevPkg ?: "?"})")
        livePicker = true
        liveStartedAt = now
        // Pelo registro, o aperto chega antes do guia; pelo evento de janela (sem registro), o guia já está na frente.
        liveSeen = topPkg == LIVE_TV
        liveTries = 0
        liveReturns = 0
        // Cobre a tela já, opaca e sem pegar o controle; o guia abre e é tirado da frente por trás dela.
        timer?.picker(cover = true)
        main.removeCallbacks(liveEscape)
        main.postDelayed(liveEscape, LIVE_POLL_MS)
    }

    /**
     * Acompanha o guia atrás da cobertura (ver [LiveEscape]): quando ele aparece, reabre o app que estava na tela;
     * só revela a escolha do timer quando o guia saiu da frente (ou se nunca aparecer).
     */
    private val liveEscape: Runnable = object : Runnable {
        override fun run() {
            val windowSaysLive = appWindowPkg() == LIVE_TV
            if (windowSaysLive) liveSeen = true
            val onTop = windowSaysLive || topPkg == LIVE_TV
            val elapsed = SystemClock.uptimeMillis() - liveStartedAt
            when (LiveEscape.next(elapsed, liveSeen, onTop, livePrevPkg != null, liveReturns, liveTries)) {
                LiveEscape.Step.WAIT -> main.postDelayed(this, LIVE_POLL_MS)
                LiveEscape.Step.RETURN -> {
                    liveReturns++
                    reopenPrevious()
                    main.postDelayed(this, LIVE_RETURN_CHECK_MS)
                }
                LiveEscape.Step.BACK -> {
                    liveTries++
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    main.postDelayed(this, LIVE_RETRY_MS)
                }
                LiveEscape.Step.DONE -> {
                    livePicker = false
                    liveDoneAt = SystemClock.uptimeMillis()
                    Log.i(TAG, "TV ao vivo: ${if (onTop) "não saiu" else if (liveSeen) "saiu" else "não apareceu"} " +
                        "após $liveReturns reabrir e $liveTries voltar em $elapsed ms")
                    // O guia fica parado em 2º plano; encerra para não voltar por engano nem gastar memória.
                    if (liveSeen && !onTop) runCatching {
                        (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).killBackgroundProcesses(LIVE_TV)
                    }
                    timer?.reveal(showBehind = !onTop)
                }
            }
        }
    }

    /** O app do guia da Amazon está ativo (com ele desativado, o botão não abre nada). */
    private fun liveGuideEnabled(): Boolean = runCatching {
        when (packageManager.getApplicationEnabledSetting(LIVE_TV)) {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
            else -> true
        }
    }.getOrDefault(true)

    /** Reabre o app de antes (a tarefa dele volta inteira, como ao abrir pelo TV Light). */
    private fun reopenPrevious() {
        val pkg = livePrevPkg ?: return
        val i = if (pkg == packageName) Intent(this, MainActivity::class.java)
        else packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) { livePrevPkg = null; return }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        Log.i(TAG, "TV ao vivo: reabrindo $pkg")
        openViaAlarm(i, REQ_LIVE_RETURN)
    }

    /** Pacote da janela de app na tela (null se não der para ver, por exemplo atrás da cobertura). */
    private fun appWindowPkg(): String? = runCatching {
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root?.packageName?.toString()
    }.getOrNull()

    /** Eventos de janela: quem está na frente e qual foi o último app de verdade (ignora as nossas camadas). */
    private fun trackTop(pkg: String?, cls: String?) {
        if (pkg == null) return
        // Nossas camadas (cortina, cartão do timer) também geram eventos: só a tela do TV Light conta como app.
        if (pkg == packageName && cls != MainActivity::class.java.name) return
        if (pkg == LIVE_TV || isLaunchable(pkg)) topPkg = pkg
        if (pkg != LIVE_TV && !livePicker && isLaunchable(pkg)) lastAppPkg = pkg
    }

    private fun isLaunchable(pkg: String): Boolean = pkg == packageName || launchable.getOrPut(pkg) {
        packageManager.getLeanbackLaunchIntentForPackage(pkg) != null || packageManager.getLaunchIntentForPackage(pkg) != null
    }

    // ---------- auto-confirmação das atualizações (só com marcador ativo; ver InstallConfirmPolicy) ----------

    @Volatile private var cableUsbUntil = 0L

    /** Janela da System UI: se o companheiro está pedindo USB, libera o clique em "Permitir sempre" por 1 min. */
    private fun checkUsbDialog() {
        Thread {
            if (CableStatusReader.needsUsbPermission(this)) main.post {
                cableUsbUntil = System.currentTimeMillis() + 60_000
                confirmTries = 0
                main.removeCallbacks(confirmTick)
                tryConfirm()
            }
        }.start()
    }

    private var confirmTries = 0
    private val confirmTick = Runnable { tryConfirm() }

    // Pacotes que atendem a instalação de APK (nomes conhecidos + o que o sistema resolve).
    private val installers: Set<String> by lazy {
        val probe = Intent("android.intent.action.INSTALL_PACKAGE").setDataAndType(android.net.Uri.parse("content://x/a.apk"), "application/vnd.android.package-archive")
        InstallConfirmPolicy.INSTALLERS + packageManager.queryIntentActivities(probe, 0).map { it.activityInfo.packageName }
    }

    /** O conteúdo da janela pode demorar a aparecer: tenta algumas vezes em vez de ouvir todo evento de conteúdo. */
    private fun tryConfirm() {
        // O diálogo de USB é janela de sistema (tipo alerta): não é a "janela ativa"; procura em todas as janelas.
        val roots = (listOf(rootInActiveWindow) + windows.map { it.root }).filterNotNull().distinctBy { it.windowId }
        for (root in roots) {
            val text = StringBuilder().also { collectText(root, it, 0) }
            val action = InstallConfirmPolicy.decide(
                Updater.marker(this), maxOf(Updater.usbUntil(this), cableUsbUntil), System.currentTimeMillis(),
                root.packageName?.toString(), installers, text.toString(),
            )
            val target = when (action) {
                InstallConfirmPolicy.Action.CONFIRM_INSTALL ->
                    findNode(root, 0) { InstallConfirmPolicy.isConfirmButton(it.viewIdResourceName, it.text?.toString(), it.isClickable) }
                InstallConfirmPolicy.Action.ALLOW_USB ->
                    findNode(root, 0) { it.viewIdResourceName == InstallConfirmPolicy.USB_ALWAYS_ID }
                InstallConfirmPolicy.Action.NONE -> null
            }
            if (target != null && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.i(TAG, "confirmado automaticamente: $action")
                return
            }
        }
        if (++confirmTries < 6) main.postDelayed(confirmTick, 500)
    }

    private fun collectText(n: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        n.text?.let { out.append(it).append('\n') }
        if (depth < MAX_DEPTH) for (i in 0 until n.childCount) n.getChild(i)?.let { collectText(it, out, depth + 1) }
    }

    private fun findNode(n: AccessibilityNodeInfo, depth: Int, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(n)) return n
        if (depth < MAX_DEPTH) for (i in 0 until n.childCount) {
            n.getChild(i)?.let { c -> findNode(c, depth + 1, match)?.let { return it } }
        }
        return null
    }

    // ---------- cortina ----------

    private fun ensureCurtain(): FrameLayout {
        curtain?.let { return it }
        val s = LauncherScreen(this, this)
        LauncherRepo.addListener(s)
        if (LauncherRepo.installed.isNotEmpty()) s.render(LauncherRepo.lastFocus)
        val dp = resources.displayMetrics.density
        val frame = object : FrameLayout(this) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                // Voltar e ☰ não fazem nada aqui; navegação e OK funcionam normalmente.
                if (launchingPkg != null) return true
                return when (KeyMap.map(e.keyCode)) {
                    KeyAction.BACK, KeyAction.OPTIONS -> true
                    else -> super.dispatchKeyEvent(e)
                }
            }
        }
        frame.addView(s.root, FrameLayout.LayoutParams(-1, -1))
        val n = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(0xCC000000.toInt()) }
            visibility = View.GONE
        }
        frame.addView(n, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, (40 * dp).toInt(), (32 * dp).toInt())
        })
        screen = s
        notice = n
        curtain = frame
        return frame
    }

    private fun showCurtain() {
        if (shown) return
        val frame = ensureCurtain()
        val s = screen ?: return
        if (s.isEmpty && LauncherRepo.installed.isNotEmpty()) s.render(null)
        s.updateClock()
        StatusMonitor.init(this)
        s.showStatus(StatusMonitor.state)
        notice?.visibility = View.GONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.OPAQUE,
        ).apply { windowAnimations = 0 }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(frame, lp)
            shown = true
            s.focus(LauncherRepo.lastFocus)
            main.postDelayed(dropCurtain, CURTAIN_MAX_MS)
        } catch (t: Throwable) {
            Log.w(TAG, "curtain failed", t)
        }
    }

    private fun hideCurtain() {
        main.removeCallbacks(dropCurtain)
        launchingPkg = null
        if (!shown) return
        shown = false
        screen?.focusedTag()?.let { LauncherRepo.lastFocus = it }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeViewImmediate(curtain)
        } catch (_: Throwable) {
        }
    }

    // ---------- Host (cortina) ----------

    override fun launch(e: AppEntry) {
        // O usuário escolheu um app antes do TV Light assumir: não traz mais o TV Light, abre o app.
        cancelAlarm(this, Intent(this, MainActivity::class.java), REQ_LAUNCHER)
        launchingPkg = e.packageName
        notice?.apply {
            text = getString(R.string.curtain_opening, e.label)
            visibility = View.VISIBLE
        }
        val i = Intent(Intent.ACTION_MAIN).setComponent(ComponentName(e.packageName, e.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        cancelPendingApp()
        pendingAppIntent = i
        openViaAlarm(i, REQ_APP)
        main.removeCallbacks(dropCurtain)
        main.postDelayed(dropCurtain, CURTAIN_MAX_MS)
    }

    // Menus ficam para o TV Light real (aparece em instantes).
    override fun options(section: Section, e: AppEntry) {}
    override fun settings() {}
    override fun network() {}

    private fun openViaAlarm(i: Intent, req: Int) {
        val now = SystemClock.uptimeMillis()
        if (req == REQ_LAUNCHER && now - lastOpen < 400) return
        lastOpen = now
        Log.i(TAG, "redirect: req=$req")
        try {
            // startActivity direto ficaria retido pela regra de "app switch" após o Home;
            // o alarme é entregue pelo sistema e chega antes.
            val pi = PendingIntent.getActivity(this, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            (getSystemService(ALARM_SERVICE) as AlarmManager)
                .setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime(), pi)
        } catch (t: Throwable) {
            Log.w(TAG, "redirect failed", t)
            cancelPendingApp()
            hideCurtain()
        }
    }

    companion object {
        private const val TAG = "TVLight"
        const val AMAZON_HOME = "com.amazon.tv.launcher"
        private const val LIVE_TV = "com.amazon.tv.livetv"
        private const val LIVE_POLL_MS = 150L
        private const val LIVE_RETRY_MS = 450L
        private const val LIVE_RETURN_CHECK_MS = 1_000L
        private const val LIVE_COOLDOWN_MS = 2_500L
        private const val CURTAIN_MAX_MS = 10_000L
        private const val MAX_DEPTH = 12
        private const val REQ_LAUNCHER = 0
        private const val REQ_APP = 1
        private const val REQ_LIVE_RETURN = 2
        private var lastOpen = 0L
        private var instance: HomeRedirectService? = null

        /** true enquanto o usuário pediu para ver a Home da Amazon (menu Ajustes). */
        @Volatile var bypass = false

        /** true quando o serviço de acessibilidade está vinculado (a trava do Home está ativa). */
        val isActive: Boolean get() = instance != null

        fun timerNotice(text: String) { instance?.timer?.notice(text) }
        fun timerPrompt() { instance?.timer?.lastWarning() }
        fun timerPicker() { instance?.timer?.picker() }

        /**
         * Põe o Fire TV para dormir (Android 9+: o mesmo caminho de "bloquear tela" da acessibilidade).
         * A televisão desliga junto se ela e o Fire TV estiverem com HDMI-CEC ligado.
         */
        fun sleepNow(): Boolean {
            val s = instance ?: return false
            s.timer?.hideAll()
            s.hideCurtain()
            return android.os.Build.VERSION.SDK_INT >= 28 && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }

        private fun cancelAlarm(ctx: Context, i: Intent, req: Int) {
            PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { pi ->
                (ctx.getSystemService(ALARM_SERVICE) as AlarmManager).cancel(pi)
                pi.cancel()
            }
        }

        /**
         * Chamado quando o TV Light real já está na tela: cancela o alarme pendente e tira a cortina.
         * Retorna o item focado na cortina, para a Activity continuar exatamente nele.
         */
        fun onLauncherVisible(ctx: Context): Pair<Section, String>? {
            cancelAlarm(ctx, Intent(ctx, MainActivity::class.java), REQ_LAUNCHER)
            val s = instance ?: return null
            if (!s.shown || s.launchingPkg != null) return null
            val tag = s.screen?.focusedTag()
            // Pequeno atraso: a Activity desenha primeiro, então a troca não pisca.
            s.main.removeCallbacks(s.dropCurtain)
            s.main.postDelayed(s.dropCurtain, 120)
            return tag
        }
    }
}
