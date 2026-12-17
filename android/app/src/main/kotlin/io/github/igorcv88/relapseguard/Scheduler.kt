package io.github.igorcv88.relapseguard

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.igorcv88.relapseguard.core.FlowStatus

/**
 * Um único alarme no relógio monotônico: no fim da sessão ou, no máximo, a cada 15 min durante
 * a sessão (fallback do watchdog). Sem sessão e sem pendências, nenhum alarme fica agendado.
 */
object Scheduler {
    private const val CHECK_MS = 15 * 60_000L
    private const val SESSION_CHECK_MS = 5 * 60_000L
    private const val RETRY_MS = 5 * 60_000L

    fun schedule(context: Context, flow: FlowStatus, pendingWork: Boolean) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val delay = when {
            // Em sessão, o fallback é curto; eventos continuam sendo o mecanismo principal.
            flow is FlowStatus.Locked -> minOf(flow.remainingMs + 1_000, SESSION_CHECK_MS)
            flow.blocked.isNotEmpty() -> CHECK_MS // bloqueio permanente: mesmo fallback de 15 min
            pendingWork -> RETRY_MS
            else -> {
                am.cancel(pi)
                return
            }
        }
        val at = SystemClock.elapsedRealtime() + delay
        if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Enforcer.get(context).reconcileAsync("alarm") { pending.finish() }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync()
        Enforcer.get(context).reconcileAsync("boot") { pending.finish() }
    }
}
