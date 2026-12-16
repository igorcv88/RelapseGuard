package io.github.igorcv88.relapseguard.core

/**
 * Instantâneo de relógio. [elapsedMs] é monotônico dentro de um boot
 * (Android `SystemClock.elapsedRealtime`); [bootId] muda a cada boot
 * (Android `/proc/sys/kernel/random/boot_id`).
 */
data class Now(val wallMs: Long, val elapsedMs: Long, val bootId: String)

/** Ponto de referência persistido para calcular o tempo restante sem confiar só no relógio de parede. */
data class Anchor(val bootId: String, val elapsedMs: Long, val wallMs: Long, val remainingMs: Long)

data class TrackedSession(
    val event: SessionEvent,
    val local: Boolean,
    val appliedScope: Set<Category>,
    val anchor: Anchor,
)

/** Estado persistível do motor. Imutável: cada operação devolve uma cópia. */
data class EngineState(
    val sessions: List<TrackedSession> = emptyList(),
    /** event_id -> manter até (parede, ms). Só para deduplicação. */
    val seenEvents: Map<String, Long> = emptyMap(),
    /** Eventos locais ainda não confirmados pelo coordenador; expiram com a sessão. */
    val outbox: List<SessionEvent> = emptyList(),
)

sealed interface FlowStatus {
    val blocked: Set<Category>

    data class Ready(override val blocked: Set<Category>) : FlowStatus
    data class Locked(override val blocked: Set<Category>, val remainingMs: Long) : FlowStatus
}

sealed interface StartResult {
    data class Started(val event: SessionEvent) : StartResult
    /** Já existe sessão ativa: nenhum timer é reiniciado ou prolongado. */
    data object AlreadyLocked : StartResult
}

sealed interface RemoteResult {
    data object Accepted : RemoteResult
    data object Duplicate : RemoteResult
    data object Expired : RemoteResult
    /** A mesma origem já tem sessão ativa; não há extensão por gatilho repetido. */
    data object SameOriginActive : RemoteResult
    data class Rejected(val reason: String) : RemoteResult
}

/**
 * Regras de sessão, sem I/O. Invariantes:
 * - prazo restante nunca passa da duração autorizada da sessão;
 * - duplicata, retry ou novo gatilho durante LOCKED não prolonga nem encurta;
 * - evento expirado não ressuscita; outbox não reativa evento antigo;
 * - após reboot o restante é reconciliado pelo relógio de parede, mas nunca cresce
 *   (relógio atrasado não cria sessão infinita; adiantado pode encurtar: limitação documentada).
 */
class SessionEngine(
    private val deviceId: String,
    private val newId: () -> String,
    private val maxClockSkewMs: Long = DEFAULT_SKEW_MS,
) {
    fun remaining(ts: TrackedSession, now: Now): Long {
        val a = ts.anchor
        val left = if (a.bootId == now.bootId) {
            a.remainingMs - (now.elapsedMs - a.elapsedMs).coerceAtLeast(0)
        } else if (now.wallMs >= a.wallMs) {
            a.remainingMs - (now.wallMs - a.wallMs)
        } else {
            // Relógio voltou para trás: o tempo desligado é desconhecido; conta-se zero, sem crescer.
            a.remainingMs
        }
        return left.coerceIn(0, minOf(a.remainingMs, ts.event.durationMs))
    }

    /** Reancora todas as sessões no boot atual e descarta expiradas. Chamar no boot e periodicamente. */
    fun tick(state: EngineState, now: Now): EngineState {
        val live = state.sessions.mapNotNull { ts ->
            val left = remaining(ts, now)
            if (left <= 0) null else ts.copy(anchor = Anchor(now.bootId, now.elapsedMs, now.wallMs, left))
        }
        val liveIds = live.map { it.event.sessionId }.toSet()
        return state.copy(
            sessions = live,
            seenEvents = state.seenEvents.filterValues { it >= now.wallMs },
            outbox = state.outbox.filter { it.sessionId in liveIds },
        )
    }

    fun status(state: EngineState, now: Now, policy: Policy): FlowStatus {
        val active = state.sessions.map { it to remaining(it, now) }.filter { it.second > 0 }
        val base = policy.baselineBlocked()
        if (active.isEmpty()) return FlowStatus.Ready(base)
        val scope = active.flatMap { it.first.appliedScope }.toSet() + base
        return FlowStatus.Locked(scope, active.maxOf { it.second })
    }

    fun startLocal(
        state: EngineState,
        now: Now,
        policy: Policy,
        catalogVersion: Int,
        type: EventType,
        risk: RiskCode,
    ): Pair<EngineState, StartResult> {
        val s = tick(state, now)
        if (s.sessions.isNotEmpty()) return s to StartResult.AlreadyLocked
        val event = SessionEvent(
            eventId = newId(),
            sessionId = newId(),
            deviceId = deviceId,
            eventType = type,
            riskCode = risk,
            policyVersion = policy.version,
            catalogVersion = catalogVersion,
            scope = policy.sessionScope,
            startedAtMs = now.wallMs,
            expiresAtMs = now.wallMs + policy.sessionDurationMs,
        )
        val ts = TrackedSession(
            event, local = true, appliedScope = policy.sessionScope,
            anchor = Anchor(now.bootId, now.elapsedMs, now.wallMs, policy.sessionDurationMs),
        )
        return s.copy(
            sessions = s.sessions + ts,
            seenEvents = s.seenEvents + (event.eventId to event.expiresAtMs + maxClockSkewMs),
            outbox = s.outbox + event,
        ) to StartResult.Started(event)
    }

    @Suppress("ReturnCount")
    fun acceptRemote(state: EngineState, now: Now, event: SessionEvent, policy: Policy): Pair<EngineState, RemoteResult> {
        val s = tick(state, now)
        val seen = s.seenEvents + (event.eventId to event.expiresAtMs + maxClockSkewMs)
        if (event.eventId in s.seenEvents) return s to RemoteResult.Duplicate
        if (s.sessions.any { it.event.sessionId == event.sessionId }) return s.copy(seenEvents = seen) to RemoteResult.Duplicate
        if (event.durationMs !in PolicyLimits.MIN_SESSION_MS..PolicyLimits.MAX_SESSION_MS) {
            return s to RemoteResult.Rejected("duration out of bounds")
        }
        if (event.startedAtMs > now.wallMs + maxClockSkewMs) return s to RemoteResult.Rejected("starts in the future")
        val leftByWall = event.expiresAtMs - now.wallMs
        if (leftByWall <= 0) return s.copy(seenEvents = seen) to RemoteResult.Expired
        if (s.sessions.any { it.event.deviceId == event.deviceId }) {
            return s.copy(seenEvents = seen) to RemoteResult.SameOriginActive
        }
        // Escopo pré-autorizado localmente: o evento não amplia o que esta política aceita.
        val applied = event.scope intersect policy.sessionScope
        val left = minOf(leftByWall, event.durationMs)
        val ts = TrackedSession(
            event, local = event.deviceId == deviceId, appliedScope = applied,
            anchor = Anchor(now.bootId, now.elapsedMs, now.wallMs, left),
        )
        return s.copy(sessions = s.sessions + ts, seenEvents = seen) to RemoteResult.Accepted
    }

    /** Confirmação do coordenador: remove do outbox, nunca altera prazo. */
    fun acknowledge(state: EngineState, eventId: String): EngineState =
        state.copy(outbox = state.outbox.filterNot { it.eventId == eventId })

    companion object {
        const val DEFAULT_SKEW_MS: Long = 5 * 60_000L
    }
}
