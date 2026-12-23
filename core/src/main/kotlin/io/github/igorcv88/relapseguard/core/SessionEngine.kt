package io.github.igorcv88.relapseguard.core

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
 * - gatilho real sem sessão protetora ativa sempre inicia a sessão completa; sessão de teste cede lugar;
 * - evento expirado não ressuscita; outbox não reativa evento antigo;
 * - prazo controlado por [Countdown]: relógio do sistema não encurta nem prolonga sessões.
 */
class SessionEngine(
    private val deviceId: String,
    private val newId: () -> String,
    private val maxClockSkewMs: Long = DEFAULT_SKEW_MS,
) {
    fun remaining(ts: TrackedSession, now: Now): Long = Countdown.remaining(ts.anchor, now, ts.event.durationMs)

    /** Reancora todas as sessões no boot atual e descarta expiradas. Chamar no boot e periodicamente. */
    fun tick(state: EngineState, now: Now): EngineState {
        val live = state.sessions.mapNotNull { ts ->
            val left = remaining(ts, now)
            if (left <= 0) null else ts.copy(anchor = Countdown.reanchor(ts.anchor, now, ts.event.durationMs))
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
        val current = tick(state, now)
        val s = if (risk == RiskCode.SYNTHETIC_TEST) current else withoutTests(current)
        val busy = if (risk == RiskCode.SYNTHETIC_TEST) s.sessions.isNotEmpty() else s.sessions.any(::protects)
        if (busy) return s to StartResult.AlreadyLocked
        val event = SessionEvent(
            eventId = newId(),
            sessionId = newId(),
            deviceId = deviceId,
            eventType = type,
            riskCode = risk,
            policyVersion = policy.version,
            catalogVersion = catalogVersion,
            scope = policy.sessionScope,
            startedAtMs = now.trustedWallMs ?: now.wallMs,
            expiresAtMs = (now.trustedWallMs ?: now.wallMs) + policy.sessionDurationMs,
        )
        // Sessão de teste bloqueia só o app de teste escolhido, nunca as categorias reais.
        val applied = if (risk == RiskCode.SYNTHETIC_TEST) emptySet() else policy.sessionScope
        val ts = TrackedSession(
            event, local = true, appliedScope = applied,
            anchor = Countdown.start(now, policy.sessionDurationMs),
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
        if (event.startedAtMs > (now.trustedWallMs ?: now.wallMs) + maxClockSkewMs) return s to RemoteResult.Rejected("starts in the future")
        // Entre dispositivos só há o relógio absoluto; prefere-se a fonte confiável.
        val reference = now.trustedWallMs ?: now.wallMs
        val leftByWall = event.expiresAtMs - reference
        if (leftByWall <= 0) return s.copy(seenEvents = seen) to RemoteResult.Expired
        if (s.sessions.any { it.event.deviceId == event.deviceId && it.event.riskCode != RiskCode.SYNTHETIC_TEST }) {
            return s.copy(seenEvents = seen) to RemoteResult.SameOriginActive
        }
        // Escopo pré-autorizado localmente: o evento não amplia o que esta política aceita.
        val applied = event.scope intersect policy.sessionScope
        val left = minOf(leftByWall, event.durationMs)
        val ts = TrackedSession(
            event, local = event.deviceId == deviceId, appliedScope = applied,
            anchor = Countdown.start(now, left),
        )
        return s.copy(sessions = s.sessions + ts, seenEvents = seen) to RemoteResult.Accepted
    }

    /** Maior prazo restante entre as sessões que restringem categorias reais; 0 quando não há nenhuma. */
    fun protectiveRemainingMs(state: EngineState, now: Now): Long =
        state.sessions.filter(::protects).maxOfOrNull { remaining(it, now) } ?: 0L

    private fun protects(ts: TrackedSession) = ts.appliedScope.isNotEmpty()

    private fun withoutTests(s: EngineState) = s.copy(
        sessions = s.sessions.filterNot { it.event.riskCode == RiskCode.SYNTHETIC_TEST },
        outbox = s.outbox.filterNot { it.riskCode == RiskCode.SYNTHETIC_TEST },
    )

    /** Confirmação do coordenador: remove do outbox, nunca altera prazo. */
    fun acknowledge(state: EngineState, eventId: String): EngineState =
        state.copy(outbox = state.outbox.filterNot { it.eventId == eventId })

    companion object {
        const val DEFAULT_SKEW_MS: Long = 5 * 60_000L
    }
}
