package io.github.igorcv88.relapseguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import io.github.igorcv88.relapseguard.core.FlowStatus

/**
 * PolicyWatchdog orientado a eventos. Só roda durante uma sessão LOCKED. Reage à liberação de
 * pacotes e a instalações/atualizações, reconciliando com debounce. Sem wakelock e sem polling:
 * o fallback periódico é o alarme do [Scheduler]. A notificação mostra a contagem regressiva
 * pelo cronômetro do sistema, sem atualizações do app.
 *
 * Limitação: broadcasts de pacotes chegam só para o usuário Android em que o app roda (0).
 * Divergências no usuário 150 são corrigidas pelo alarme periódico.
 */
class WatchdogService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val reconcile = Runnable { Enforcer.get(this).reconcileAsync("watchdog") }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.removeCallbacks(reconcile)
            handler.postDelayed(reconcile, DEBOUNCE_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerReceiver(receiver, IntentFilter(Intent.ACTION_PACKAGES_UNSUSPENDED), RECEIVER_EXPORTED)
        registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            },
            RECEIVER_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val remaining = intent?.getLongExtra(EXTRA_REMAINING, 0L) ?: 0L
        val test = intent?.getStringExtra(EXTRA_TEST)
        try {
            startForeground(NOTIFICATION_ID, notification(remaining, test), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: IllegalStateException) {
            // Início em segundo plano negado pelo sistema: o alarme periódico continua cobrindo.
            Log.w("RelapseGuard", "watchdog not started: ${e.javaClass.simpleName}")
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        handler.removeCallbacks(reconcile)
        super.onDestroy()
    }

    private fun notification(remainingMs: Long, test: String?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Proteção ativa", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(if (test != null) "RelapseGuard · teste" else "RelapseGuard · proteção ativa")
            .setContentText(if (test != null) "App de teste suspenso" else "Instagram e serviços de relacionamento bloqueados")
            .setWhen(System.currentTimeMillis() + remainingMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "protection"
        private const val NOTIFICATION_ID = 1
        private const val DEBOUNCE_MS = 1_500L
        private const val EXTRA_REMAINING = "remaining_ms"
        private const val EXTRA_TEST = "test"

        fun sync(context: Context, flow: FlowStatus, testPackage: String?) {
            val intent = Intent(context, WatchdogService::class.java)
            if (flow is FlowStatus.Locked) {
                intent.putExtra(EXTRA_REMAINING, flow.remainingMs).putExtra(EXTRA_TEST, testPackage)
                try {
                    context.startForegroundService(intent)
                } catch (e: IllegalStateException) {
                    Log.w("RelapseGuard", "watchdog start denied: ${e.javaClass.simpleName}")
                }
            } else {
                context.stopService(intent)
            }
        }
    }
}
