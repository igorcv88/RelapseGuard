package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * D05 — lógica do cliente de sincronização, sem I/O (transporte MQTT fica no app).
 *
 * - Publica eventos locais do outbox (nunca `synthetic_test`) em envelopes D03, seq crescente.
 * - Recebe estado retido do coordenador e aplica cada sessão com [SessionEngine.acceptRemote]:
 *   o estado remoto só acrescenta sessões; nunca encurta nem encerra uma sessão local.
 * - Recibo do coordenador remove o evento do outbox ([SessionEngine.acknowledge]).
 * - Custodiante (A07): fixado na primeira vez, ou após 48 h se já houver restrição ativa; troca só com concessão `change_custodian` do atual
 *   ou após 48 h observando o mesmo candidato. Quem controla o coordenador não troca a autoridade.
 * - Concessões de recuperação verificadas aqui com [RecoveryVerifier], uso único.
 */
data class SyncState(
    val outSeq: Long = 0,
    /** Último seq aceito por tipo de mensagem recebida (state, receipt, recovery_grant). */
    val inSeq: Map<String, Long> = emptyMap(),
    val custodian: Custodian? = null,
    val candidate: Custodian? = null,
    val candidateAnchor: Anchor? = null,
    val changeAuthorized: Boolean = false,
    val pendingRequests: Map<String, RecoveryRequest> = emptyMap(),
    /** request_id -> manter até (ms) */
    val usedRequests: Map<String, Long> = emptyMap(),
    val lastCounter: Long = 0,
    val lastStateSeq: Long = 0,
    val counters: Map<String, Int> = emptyMap(),
) {
    fun count(key: String) = copy(counters = counters + (key to (counters[key] ?: 0) + 1))
}

/**
 * Quando a configuração de sincronização pode mudar. Sem restrição, sempre. Só com bloqueio permanente,
 * apenas a primeira configuração. Durante sessão, nunca. Remover ou trocar não encerra proteção.
 */
object SyncConfigRule {
    fun allowed(flow: FlowStatus, hasConfig: Boolean, removing: Boolean): Boolean =
        flow is FlowStatus.Ready && (flow.blocked.isEmpty() || (!hasConfig && !removing))
}

sealed interface Inbound {
    data class State(val seq: Long, val sessions: List<SessionEvent>, val custodian: Custodian?) : Inbound
    data class Receipt(val eventId: String, val result: String) : Inbound
    data class Grant(val grant: RecoveryGrant) : Inbound
    data class Invalid(val reason: String) : Inbound
}

sealed interface GrantResult {
    data class Apply(val action: String) : GrantResult
    data class Refused(val reason: String) : GrantResult
}

@Suppress("TooManyFunctions")
class SyncCore(private val deviceId: String, private val mac: EnvelopeMac) {
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms / 1000 * 1000).toString()

    private fun next(sync: SyncState, nowMs: Long): Pair<SyncState, Long> {
        val seq = maxOf(sync.outSeq + 1, nowMs)
        return sync.copy(outSeq = seq) to seq
    }

    private fun seal(sync: SyncState, kind: String, body: String, nowMs: Long): Pair<SyncState, String> {
        val (s, seq) = next(sync, nowMs)
        return s to EnvelopeCodec.seal(mac, Envelope(kind, deviceId, seq, iso(nowMs), body))
    }

    /** Envelopes para todos os eventos não confirmados (o coordenador deduplica por event_id). */
    fun outgoing(engine: EngineState, sync: SyncState, nowMs: Long): Pair<SyncState, List<String>> {
        var s = sync
        val out = engine.outbox.filter { it.riskCode != RiskCode.SYNTHETIC_TEST && it.deviceId == deviceId }.map { e ->
            val (n, raw) = seal(s, "event", SessionEventCodec.encode(e), nowMs)
            s = n
            raw
        }
        return s to out
    }

    /** Confirmação do estado recebido com cobertura por capacidade e telemetria sanitizada opcional (sem dados pessoais). */
    fun ack(
        sync: SyncState,
        stateSeq: Long,
        coverage: Map<String, String>,
        nowMs: Long,
        health: Map<String, Any>? = null,
    ): Pair<SyncState, String> {
        val body = JSONObject().put("state_seq", stateSeq).put("coverage", JSONObject(coverage))
        if (!health.isNullOrEmpty()) body.put("health", JSONObject(health))
        return seal(sync, "ack", body.toString(), nowMs)
    }

    fun requestRecovery(sync: SyncState, action: String, requestId: String, nowMs: Long, validityMs: Long = DEFAULT_VALIDITY_MS): Pair<SyncState, String>? {
        val r = RecoveryRequest(requestId, deviceId, action, iso(nowMs), iso(nowMs + validityMs))
        if (RecoveryVerifier.checkRequest(r).isNotEmpty()) return null
        val body = JSONObject().put("request_id", r.requestId).put("device_id", r.deviceId).put("action", r.action)
            .put("created_at", r.createdAt).put("expires_at", r.expiresAt).toString()
        val (s, raw) = seal(sync.copy(pendingRequests = sync.pendingRequests + (requestId to r)), "recovery_request", body, nowMs)
        return s to raw
    }

    /** Abre e valida uma mensagem do coordenador. Seq só avança para mensagens autênticas e novas. */
    @Suppress("ReturnCount")
    fun open(sync: SyncState, raw: String, nowMs: Long): Pair<SyncState, Inbound> {
        val e = when (val o = EnvelopeCodec.open(mac, raw)) {
            is Opened.Invalid -> return sync.count("invalid") to Inbound.Invalid(o.reason)
            is Opened.Ok -> o.envelope
        }
        if (e.deviceId != deviceId) return sync.count("invalid") to Inbound.Invalid("device")
        if (e.kind !in INBOUND) return sync.count("invalid") to Inbound.Invalid("kind")
        if (e.seq <= (sync.inSeq[e.kind] ?: 0)) return sync.count("replay") to Inbound.Invalid("replay")
        val sent = runCatching { Instant.parse(e.sentAt).toEpochMilli() }.getOrNull()
        if (sent == null || kotlin.math.abs(sent - nowMs) > WINDOW_MS) return sync.count("window") to Inbound.Invalid("window")
        val parsed = runCatching { parse(e) }.getOrNull() ?: return sync.count("invalid") to Inbound.Invalid("body")
        return sync.copy(inSeq = sync.inSeq + (e.kind to e.seq)) to parsed
    }

    private fun parse(e: Envelope): Inbound {
        val b = JSONObject(e.body)
        return when (e.kind) {
            "state" -> {
                val arr = b.getJSONArray("sessions")
                val sessions = (0 until arr.length()).map { session(arr.getJSONObject(it)) }
                Inbound.State(e.seq, sessions, b.optJSONObject("custodian")?.let(::custodian))
            }
            "receipt" -> Inbound.Receipt(b.getString("event_id"), b.getString("result"))
            else -> Inbound.Grant(
                RecoveryGrant(
                    b.getString("request_id"), b.getString("credential_id"), b.getString("authenticator_data"),
                    b.getString("client_data_json"), b.getString("signature"),
                ),
            )
        }
    }

    private fun session(j: JSONObject): SessionEvent {
        val risk = RiskCode.fromWire(j.getString("risk_code")) ?: error("risk")
        val scope = (0 until j.getJSONArray("scope").length()).map { j.getJSONArray("scope").getString(it) }
        return SessionEvent(
            eventId = j.getString("event_id"),
            sessionId = j.getString("session_id"),
            deviceId = j.getString("origin"),
            eventType = if (risk == RiskCode.VOLUNTARY) EventType.VOLUNTARY else EventType.RISK_TRIGGER,
            riskCode = risk,
            policyVersion = 0,
            catalogVersion = 0,
            scope = scope.mapNotNull(Category::fromWire).toSet(),
            startedAtMs = Instant.parse(j.getString("started_at")).toEpochMilli(),
            expiresAtMs = Instant.parse(j.getString("expires_at")).toEpochMilli(),
        )
    }

    private fun custodian(j: JSONObject) = Custodian(
        j.getString("credential_id"), j.getString("public_key_spki"), j.getString("rp_id"), j.getString("origin"),
    )

    /** Aplica o estado do coordenador: só acrescenta sessões; fixa/troca custodiante conforme A07. */
    fun applyState(engine: EngineState, sync: SyncState, st: Inbound.State, eng: SessionEngine, now: Now, policy: Policy): Pair<EngineState, SyncState> {
        var es = engine
        var s = sync.copy(lastStateSeq = st.seq)
        val restricted = eng.status(engine, now, policy).blocked.isNotEmpty()
        for (ev in st.sessions) {
            val (n, r) = eng.acceptRemote(es, now, ev, policy)
            es = n
            s = s.count("remote_" + r.javaClass.simpleName.lowercase())
        }
        return es to custodianStep(s, st.custodian, now, restricted)
    }

    private fun custodianStep(s: SyncState, offered: Custodian?, now: Now, restricted: Boolean): SyncState = when {
        offered == null || offered == s.custodian -> s.copy(candidate = null, candidateAnchor = null)
        s.custodian == null && !restricted -> s.copy(custodian = offered, candidate = null, candidateAnchor = null).count("custodian_pinned")
        s.changeAuthorized -> s.copy(custodian = offered, changeAuthorized = false, candidate = null, candidateAnchor = null).count("custodian_changed")
        offered != s.candidate -> s.copy(candidate = offered, candidateAnchor = Countdown.start(now, PolicyLimits.REDUCTION_GRACE_MS)).count("custodian_candidate")
        Countdown.remaining(s.candidateAnchor!!, now) <= 0 ->
            s.copy(custodian = offered, candidate = null, candidateAnchor = null).count("custodian_changed_grace")
        else -> s.copy(candidateAnchor = Countdown.reanchor(s.candidateAnchor!!, now))
    }

    /** Restante da carência para trocar de custodiante sem concessão, se houver candidato. */
    fun candidateRemainingMs(s: SyncState, now: Now): Long? = s.candidateAnchor?.let { Countdown.remaining(it, now) }

    /** Recibo: qualquer resultado definitivo remove o evento do outbox (rejeição não é repetida). */
    fun applyReceipt(engine: EngineState, sync: SyncState, r: Inbound.Receipt, eng: SessionEngine): Pair<EngineState, SyncState> =
        eng.acknowledge(engine, r.eventId) to sync.count("receipt_" + r.result.take(MAX_KEY))

    /** Verifica a concessão do custodiante fixado. Ação devolvida só se válida; pedido consumido. */
    fun applyGrant(sync: SyncState, g: RecoveryGrant, nowMs: Long): Pair<SyncState, GrantResult> {
        val used = sync.usedRequests.filterValues { it > nowMs }
        val req = sync.pendingRequests[g.requestId] ?: return sync.count("grant_unknown") to GrantResult.Refused("unknown request")
        val c = sync.custodian ?: return sync.count("grant_no_custodian") to GrantResult.Refused("no custodian")
        return when (val v = RecoveryVerifier.verify(req, g, c, nowMs, used.keys, sync.lastCounter)) {
            is RecoveryCheck.Invalid -> sync.count("grant_invalid") to GrantResult.Refused(v.reason)
            is RecoveryCheck.Valid -> {
                val keep = Instant.parse(req.expiresAt).toEpochMilli() + WINDOW_MS
                val s = sync.copy(
                    pendingRequests = sync.pendingRequests - g.requestId,
                    usedRequests = used + (g.requestId to keep),
                    lastCounter = v.counter,
                    changeAuthorized = sync.changeAuthorized || req.action == "change_custodian",
                ).count("grant_valid")
                s to GrantResult.Apply(req.action)
            }
        }
    }

    /** Descarta pedidos vencidos. */
    fun prune(sync: SyncState, nowMs: Long) = sync.copy(
        pendingRequests = sync.pendingRequests.filterValues { Instant.parse(it.expiresAt).toEpochMilli() > nowMs },
        usedRequests = sync.usedRequests.filterValues { it > nowMs },
    )

    companion object {
        val INBOUND = setOf("state", "receipt", "recovery_grant")
        const val WINDOW_MS = 10 * 60_000L
        const val DEFAULT_VALIDITY_MS = 12 * 3_600_000L
        private const val MAX_KEY = 24
    }
}

object SyncCodec {
    fun encode(s: SyncState): String = JSONObject()
        .put("v", 1).put("out_seq", s.outSeq).put("in_seq", JSONObject(s.inSeq))
        .put("custodian", s.custodian?.let(::cust) ?: JSONObject.NULL)
        .put("candidate", s.candidate?.let(::cust) ?: JSONObject.NULL)
        .put("candidate_anchor", s.candidateAnchor?.let(StateCodec::anchor) ?: JSONObject.NULL)
        .put("change_authorized", s.changeAuthorized)
        .put("pending", JSONArray(s.pendingRequests.values.map {
            JSONObject().put("request_id", it.requestId).put("device_id", it.deviceId).put("action", it.action)
                .put("created_at", it.createdAt).put("expires_at", it.expiresAt)
        }))
        .put("used", JSONObject(s.usedRequests)).put("last_counter", s.lastCounter).put("last_state_seq", s.lastStateSeq)
        .put("counters", JSONObject(s.counters))
        .toString()

    fun decode(raw: String): SyncState {
        val o = JSONObject(raw)
        require(o.getInt("v") == 1)
        fun longs(j: JSONObject) = j.keySet().associateWith { j.getLong(it) }
        val pending = o.getJSONArray("pending").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                RecoveryRequest(it.getString("request_id"), it.getString("device_id"), it.getString("action"), it.getString("created_at"), it.getString("expires_at"))
            }
        }
        return SyncState(
            outSeq = o.getLong("out_seq"),
            inSeq = longs(o.getJSONObject("in_seq")),
            custodian = o.optJSONObject("custodian")?.let(::cust),
            candidate = o.optJSONObject("candidate")?.let(::cust),
            candidateAnchor = o.optJSONObject("candidate_anchor")?.let(StateCodec::anchor),
            changeAuthorized = o.getBoolean("change_authorized"),
            pendingRequests = pending.associateBy { it.requestId },
            usedRequests = longs(o.getJSONObject("used")),
            lastCounter = o.getLong("last_counter"),
            lastStateSeq = o.getLong("last_state_seq"),
            counters = o.getJSONObject("counters").let { j -> j.keySet().associateWith { j.getInt(it) } },
        )
    }

    private fun cust(c: Custodian) = JSONObject().put("credential_id", c.credentialId).put("public_key_spki", c.publicKeySpki)
        .put("rp_id", c.rpId).put("origin", c.origin)

    private fun cust(j: JSONObject) = Custodian(j.getString("credential_id"), j.getString("public_key_spki"), j.getString("rp_id"), j.getString("origin"))
}
