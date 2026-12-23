package io.github.igorcv88.relapseguard

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import io.github.igorcv88.relapseguard.core.AccessibilityList
import io.github.igorcv88.relapseguard.core.DetectorGate
import io.github.igorcv88.relapseguard.core.ForegroundTracker

/**
 * C03/B13: liga a acessibilidade do detector só enquanto um app monitorado está em primeiro plano e a
 * religa se for desligada por fora. Vive no [WatchdogService]; consulta o histórico de uso a cada
 * [POLL_MS], só com a tela ligada. Usa apenas nomes dos pacotes monitorados; nada é gravado.
 *
 * Depois de concedidas uma vez via root, as duas permissões valem também sem root.
 */
class DetectorGuard(private val context: Context) {
    private val component = ContextMonitor.component(context.packageName)
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val tracker = ForegroundTracker(ContextMonitor.MONITORED)
    private val thread = HandlerThread("rg-detector-guard").apply { start() }
    private val handler = Handler(thread.looper)
    private var lastQueryWall = 0L
    private var lastTarget = false
    private val poll = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            runCatching { step() }.onFailure { Log.w(TAG, "detector guard: ${it.javaClass.simpleName}") }
            if (power.isInteractive) handler.postDelayed(this, POLL_MS)
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            handler.post(poll)
        }
    }

    fun start() {
        val f = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }
        context.registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED)
        handler.post(poll)
    }

    /** Sem o guarda não há quem religue: deixa o detector ligado se a política o exige. */
    fun stop() {
        runCatching { context.unregisterReceiver(screen) }
        handler.removeCallbacksAndMessages(null)
        handler.post { runCatching { apply(DetectorGate.shouldEnable(wanted().first, wanted().second, null, false)) } }
        thread.quitSafely()
    }

    private fun wanted() = Enforcer.get(context).detectorNeed ?: (false to false)

    private fun step() {
        val need = Enforcer.get(context).detectorNeed ?: return // estado ainda não carregado
        val fg = foreground()
        DetectorStats.monitoredForeground = fg
        val hold = SystemClock.elapsedRealtime() < DetectorStats.holdUntilElapsed
        apply(DetectorGate.shouldEnable(need.first, need.second, fg, hold))
    }

    /** null = histórico de uso indisponível. */
    private fun foreground(): Boolean? {
        if (!users.isUserUnlocked) return false // apps monitorados não abrem antes do desbloqueio
        if (!canSense(context)) {
            lastQueryWall = 0
            return null
        }
        val now = System.currentTimeMillis()
        // Primeira leitura ou relógio atrasado: reconstrói desde o boot, limitado a 24 h.
        val from = if (lastQueryWall == 0L || now < lastQueryWall) {
            tracker.reset()
            now - minOf(SystemClock.elapsedRealtime(), INITIAL_WINDOW_MS)
        } else {
            lastQueryWall - OVERLAP_MS
        }
        val events: UsageEvents = usage.queryEvents(from, now + OVERLAP_MS) ?: return null
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> tracker.onEvent(e.packageName, true)
                UsageEvents.Event.ACTIVITY_PAUSED -> tracker.onEvent(e.packageName, false)
                UsageEvents.Event.DEVICE_STARTUP -> tracker.reset()
            }
        }
        lastQueryWall = now
        return tracker.active
    }

    private fun apply(on: Boolean) {
        val cr = context.contentResolver
        val cur = Settings.Secure.getString(cr, LIST)
        val isOn = AccessibilityList.contains(cur, component)
        if (on && !isOn && lastTarget) DetectorStats.guardHeals.incrementAndGet()
        lastTarget = on
        if (on == isOn || !canWrite(context)) return
        if (on) DetectorStats.guardEnabledAt = SystemClock.elapsedRealtime()
        Settings.Secure.putString(cr, LIST, if (on) AccessibilityList.with(cur, component) else AccessibilityList.without(cur, component))
        if (on) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Enforcer.get(context).refreshDetectorAsync()
    }

    companion object {
        private const val TAG = "RelapseGuard"
        private const val LIST = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        private const val POLL_MS = 1_000L
        private const val OVERLAP_MS = 5_000L
        private const val INITIAL_WINDOW_MS = 24 * 60 * 60_000L

        fun canWrite(c: Context) =
            c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

        fun canSense(c: Context) = c.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED

        /** Verdadeiro quando o guarda está em execução e consegue observar e alterar. */
        fun active(c: Context) = WatchdogService.running && canWrite(c) && canSense(c)
    }
}
