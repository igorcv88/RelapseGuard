package io.github.igorcv88.relapseguard

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * Diagnóstico sanitizado dos eventos do watchdog: só nomes de ação e contagens, nunca package IDs.
 * Mantido em memória desde o início do processo; exportado no status.json a cada reconciliação.
 */
object EventStats {
    val counts = ConcurrentHashMap<String, Int>()
    @Volatile var mode: String = "not_registered"
    @Volatile var registeredAtElapsed: Long = 0
    @Volatile private var firstPendingAt: Long = 0
    @Volatile var lastEventToReconcileMs: Long = -1
        private set

    fun received(action: String?) {
        counts.merge(action?.substringAfterLast('.') ?: "null", 1, Int::plus)
        if (firstPendingAt == 0L) firstPendingAt = SystemClock.elapsedRealtime()
    }

    /** Chamado ao fim de uma reconciliação disparada pelo watchdog. */
    fun reconciled() {
        val t = firstPendingAt
        if (t != 0L) lastEventToReconcileMs = SystemClock.elapsedRealtime() - t
        firstPendingAt = 0
    }
}
