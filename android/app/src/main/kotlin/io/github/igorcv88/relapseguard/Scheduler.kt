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

    fun schedule(
        context: Context,
        flow: FlowStatus,
        pendingWork: Boolean,
        nextGraceRemainingMs: Long? = null,
        experimentalRemainingMs: Long? = null,
    ) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val candidates = ArrayList<Long>(4)
        if (experimentalRemainingMs != null && experimentalRemainingMs > 0) {
            candidates.add(experimentalRemainingMs + 500L)
        }
        if (flow is FlowStatus.Locked) {
            candidates.add(minOf(flow.remainingMs + 1_000L, SESSION_CHECK_MS))
        } else if (flow.blocked.isNotEmpty()) {
            candidates.add(CHECK_MS)
        }
        if (nextGraceRemainingMs != null && nextGraceRemainingMs > 0) {
            candidates.add(minOf(nextGraceRemainingMs + 1_000L, CHECK_MS))
        }
        if (pendingWork) {
            candidates.add(RETRY_MS)
        }
        val delay = candidates.minOrNull()
        if (delay == null) {
            am.cancel(pi)
            return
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
