package io.github.igorcv88.relapseguard.core

/**
 * Instantâneo de relógio.
 * - [elapsedMs]: monotônico dentro de um boot (Android `SystemClock.elapsedRealtime`).
 * - [bootId]: muda a cada boot (Android `/proc/sys/kernel/random/boot_id`).
 * - [trustedWallMs]: hora de fonte confiável, se houver (Android `SystemClock.currentNetworkTimeClock`).
 *   Independe do relógio que o usuário ajusta.
 * - [wallMs]: relógio do sistema; usado só para exibição e para eventos entre dispositivos.
 */
data class Now(val wallMs: Long, val elapsedMs: Long, val bootId: String, val trustedWallMs: Long? = null)

/**
 * Ponto de referência persistido de uma contagem regressiva.
 * [trustedWallMs]/[trustedRemainingMs] guardam a última leitura confiável, mantida entre boots
 * até surgir uma nova, para creditar o tempo em que o aparelho ficou desligado.
 */
data class Anchor(
    val bootId: String,
    val elapsedMs: Long,
    val remainingMs: Long,
    val trustedWallMs: Long? = null,
    val trustedRemainingMs: Long? = null,
)

/**
 * Contagem regressiva resistente a manipulação de relógio, sem rede obrigatória.
 * - No mesmo boot conta o tempo monotônico.
 * - Entre boots, sem fonte confiável, o tempo desligado não é creditado. A sessão nunca
 *   encurta por relógio adiantado; pode durar mais (limitado ao restante, nunca infinito).
 * - Com fonte confiável nas duas pontas, credita o tempo real decorrido. Vale o menor
 *   entre os dois cálculos, portanto o restante nunca cresce.
 */
object Countdown {
    fun start(now: Now, durationMs: Long) =
        Anchor(now.bootId, now.elapsedMs, durationMs, now.trustedWallMs, now.trustedWallMs?.let { durationMs })

    fun remaining(a: Anchor, now: Now, capMs: Long = a.remainingMs): Long {
        val mono = if (a.bootId == now.bootId) a.remainingMs - (now.elapsedMs - a.elapsedMs).coerceAtLeast(0) else a.remainingMs
        val tw = a.trustedWallMs
        val tr = a.trustedRemainingMs
        val nt = now.trustedWallMs
        val left = if (tw != null && tr != null && nt != null && nt >= tw) minOf(mono, tr - (nt - tw)) else mono
        return left.coerceIn(0, minOf(a.remainingMs, capMs))
    }

    /** Reancora no boot atual. A referência confiável é renovada só quando há leitura nova. */
    fun reanchor(a: Anchor, now: Now, capMs: Long = a.remainingMs): Anchor {
        val left = remaining(a, now, capMs)
        return if (now.trustedWallMs != null) {
            Anchor(now.bootId, now.elapsedMs, left, now.trustedWallMs, left)
        } else {
            Anchor(now.bootId, now.elapsedMs, left, a.trustedWallMs, a.trustedRemainingMs)
        }
    }
}
