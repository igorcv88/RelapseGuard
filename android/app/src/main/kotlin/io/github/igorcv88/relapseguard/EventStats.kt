package io.github.igorcv88.relapseguard

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Diagnóstico sanitizado dos eventos do watchdog: só nomes de ação e contagens, nunca package IDs.
 * Mantido em memória desde o início do processo; exportado no status.json a cada reconciliação.
 */
object EventStats {
    val counts = ConcurrentHashMap<String, Int>()
    val sessionsAbandoned = AtomicInteger()
    val sessionAbandonFailures = AtomicInteger()
    val watchdogStarts = AtomicInteger()
    val watchdogRestarts = AtomicInteger()
    @Volatile var mode: String = "not_registered"
    @Volatile var registeredAtElapsed: Long = 0
    @Volatile private var firstPendingAt: Long = 0
    @Volatile var lastEventToReconcileMs: Long = -1
        private set

    @Volatile private var lastEventAt: Long = 0
    @Volatile private var debounceFiredAt: Long = 0

    fun received(action: String?) {
        counts.merge(action?.substringAfterLast('.') ?: "null", 1, Int::plus)
        val now = SystemClock.elapsedRealtime()
        if (firstPendingAt == 0L) firstPendingAt = now
        lastEventAt = now
    }

    fun debounceFired() {
        debounceFiredAt = SystemClock.elapsedRealtime()
    }

    /** (primeiro evento pendente, último evento, disparo do debounce) em elapsedRealtime; null se não há rajada pendente. */
    fun timeline(): Triple<Long?, Long?, Long?> {
        val f = firstPendingAt
        return if (f == 0L) Triple(null, null, null) else Triple(f, lastEventAt.takeIf { it != 0L }, debounceFiredAt.takeIf { it >= f })
    }

    /** Chamado ao fim de uma reconciliação disparada pelo watchdog. */
    fun reconciled() {
        val t = firstPendingAt
        if (t != 0L) lastEventToReconcileMs = SystemClock.elapsedRealtime() - t
        firstPendingAt = 0
    }
}
