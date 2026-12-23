package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject

/** Estado local completo do agente Android. Nada aqui identifica perfis ou conteúdo. */
data class PersistedState(
    val deviceId: String,
    val engine: EngineState = EngineState(),
    val ledger: OwnershipLedger = OwnershipLedger(),
    val policy: Policy = Policy(version = 1),
    val pendingPolicy: PendingPolicy? = null,
    /** session_id -> pacote do modo de teste. */
    val testTargets: Map<String, String> = emptyMap(),
    /** Placeholders instalados (ou com instalação pretendida) pelo RelapseGuard. */
    val placeholders: Set<String> = emptySet(),
    /** session_id -> domínio de teste (RFC 2606) do harness. */
    val testDomains: Map<String, String> = emptyMap(),
    /** Perfis conhecidos: apenas resumos com chave do aparelho e rótulos mascarados. */
    val profiles: ProfileRegistry = ProfileRegistry(),
    /** Fluxo voluntário legítimo de desativação/manutenção com carência de 48 h. */
    val lifecycle: AgentLifecycle = AgentLifecycle(),
    /** Estado isolado do modo experimental de 2 min (limpo automaticamente em builds estáveis). */
    val experimentalTest: ExperimentalDetectorTest = ExperimentalDetectorTest(),
)

object StateCodec {
    private const val VERSION = 1

    fun encode(s: PersistedState): String = JSONObject()
        .put("state_version", VERSION)
        .put("device_id", s.deviceId)
        .put("policy", policy(s.policy))
        .put("pending_policy", s.pendingPolicy?.let {
            JSONObject().put("policy", policy(it.policy)).put("anchor", anchor(it.anchor)).put("effective_at", it.effectiveAtWallMs)
        } ?: JSONObject.NULL)
        .put("sessions", JSONArray(s.engine.sessions.map {
            JSONObject().put("event", JSONObject(SessionEventCodec.encode(it.event))).put("local", it.local)
                .put("applied_scope", JSONArray(it.appliedScope.map { c -> c.wire })).put("anchor", anchor(it.anchor))
        }))
        .put("seen_events", JSONObject(s.engine.seenEvents))
        .put("outbox", JSONArray(s.engine.outbox.map { JSONObject(SessionEventCodec.encode(it)) }))
        .put("ledger", JSONObject().put("owned", targets(s.ledger.owned))
            .put("pending_suspend", targets(s.ledger.pendingSuspend)).put("pending_restore", targets(s.ledger.pendingRestore)))
        .put("test_targets", JSONObject(s.testTargets))
        .put("placeholders", JSONArray(s.placeholders.sorted()))
        .put("test_domains", JSONObject(s.testDomains))
        .put("profiles", JSONObject()
            .put("known", JSONArray(s.profiles.profiles.map {
                JSONObject().put("id", it.id).put("digest", it.digest).put("label", it.label).put("added", it.addedWallMs).put("test", it.test)
                    .put("key_check", it.keyCheck ?: JSONObject.NULL)
            }))
            .put("pending_removals", JSONArray(s.profiles.pendingRemovals.map {
                JSONObject().put("id", it.profileId).put("anchor", anchor(it.anchor)).put("effective_at", it.effectiveAtWallMs)
            })))
        .put("lifecycle", JSONObject()
            .put("mode", s.lifecycle.mode.name)
            .put("pending_deactivation", s.lifecycle.pendingDeactivation?.let {
                JSONObject().put("anchor", anchor(it.anchor)).put("effective_at", it.effectiveAtWallMs)
            } ?: JSONObject.NULL)
            .put("deactivation_confirmation", s.lifecycle.confirmation?.let {
                JSONObject().put("anchor", anchor(it.anchor)).put("confirmed", it.confirmed)
            } ?: JSONObject.NULL)
            .put("a07_uninstall_authorized", s.lifecycle.a07UninstallAuthorized)
            .put("uninstall_unlocked_until", s.lifecycle.uninstallUnlockedUntilWallMs ?: JSONObject.NULL))
        .put("experimental_test", encodeExperimental(s.experimentalTest))
        .toString()

    fun decode(raw: String): PersistedState {
        val o = JSONObject(raw)
        require(o.getInt("state_version") == VERSION) { "unsupported state version" }
        val pp = o.optJSONObject("pending_policy")
        val sessions = o.getJSONArray("sessions").let { a ->
            (0 until a.length()).map { i ->
                val j = a.getJSONObject(i)
                TrackedSession(event(j.getJSONObject("event")), j.getBoolean("local"),
                    strings(j.getJSONArray("applied_scope")).mapNotNull(Category::fromWire).toSet(), anchor(j.getJSONObject("anchor")))
            }
        }
        val seen = o.getJSONObject("seen_events").let { j -> j.keySet().associateWith { j.getLong(it) } }
        val outbox = o.getJSONArray("outbox").let { a -> (0 until a.length()).map { event(a.getJSONObject(it)) } }
        val l = o.getJSONObject("ledger")
        val tt = o.getJSONObject("test_targets").let { j -> j.keySet().associateWith { j.getString(it) } }
        return PersistedState(
            deviceId = o.getString("device_id"),
            engine = EngineState(sessions, seen, outbox),
            ledger = OwnershipLedger(targets(l.getJSONArray("owned")), targets(l.getJSONArray("pending_suspend")),
                targets(l.getJSONArray("pending_restore"))),
            policy = policy(o.getJSONObject("policy")),
            pendingPolicy = pp?.let { PendingPolicy(policy(it.getJSONObject("policy")), anchor(it.getJSONObject("anchor")), it.getLong("effective_at")) },
            testTargets = tt,
            placeholders = o.optJSONArray("placeholders")?.let { strings(it).toSet() } ?: emptySet(),
            testDomains = o.optJSONObject("test_domains")?.let { j -> j.keySet().associateWith { j.getString(it) } } ?: emptyMap(),
            profiles = o.optJSONObject("profiles")?.let { j ->
                ProfileRegistry(
                    j.getJSONArray("known").let { a ->
                        (0 until a.length()).map { i ->
                            a.getJSONObject(i).let { k ->
                                KnownProfile(
                                    k.getString("id"), k.getString("digest"), k.getString("label"), k.getLong("added"), k.optBoolean("test"),
                                    keyCheck = if (k.isNull("key_check")) null else k.getString("key_check"),
                                )
                            }
                        }
                    },
                    j.getJSONArray("pending_removals").let { a ->
                        (0 until a.length()).map { i ->
                            a.getJSONObject(i).let { r -> PendingRemoval(r.getString("id"), anchor(r.getJSONObject("anchor")), r.getLong("effective_at")) }
                        }
                    },
                )
            } ?: ProfileRegistry(),
            lifecycle = o.optJSONObject("lifecycle")?.let { j ->
                val mode = runCatching { AgentMode.valueOf(j.optString("mode", AgentMode.ACTIVE.name)) }.getOrDefault(AgentMode.ACTIVE)
                val pd = j.optJSONObject("pending_deactivation")?.let { p ->
                    PendingDeactivation(anchor(p.getJSONObject("anchor")), p.getLong("effective_at"))
                }
                AgentLifecycle(
                    mode = mode,
                    pendingDeactivation = pd,
                    confirmation = j.optJSONObject("deactivation_confirmation")?.let { c ->
                        DeactivationConfirmation(anchor(c.getJSONObject("anchor")), c.getBoolean("confirmed"))
                    },
                    a07UninstallAuthorized = j.optBoolean("a07_uninstall_authorized", false),
                    uninstallUnlockedUntilWallMs = if (!j.has("uninstall_unlocked_until") || j.isNull("uninstall_unlocked_until")) {
                        null
                    } else {
                        j.getLong("uninstall_unlocked_until")
                    },
                )
            } ?: AgentLifecycle(),
            experimentalTest = o.optJSONObject("experimental_test")?.let(::decodeExperimental) ?: ExperimentalDetectorTest(),
        )
    }

    private fun encodeExperimental(e: ExperimentalDetectorTest) = JSONObject()
        .put("state", e.state.name)
        .put("target_digest", e.targetDigest ?: JSONObject.NULL)
        .put("target_label", e.targetLabel ?: JSONObject.NULL)
        .put("anchor", e.anchor?.let(::anchor) ?: JSONObject.NULL)
        .put("last_metrics", e.lastMetrics?.let { m ->
            JSONObject()
                .put("surface", m.surface ?: JSONObject.NULL)
                .put("context_kind", m.contextKind ?: JSONObject.NULL)
                .put("decision_latency_ms", m.decisionLatencyMs)
                .put("protection_start_latency_ms", m.protectionStartLatencyMs)
                .put("effective_apply_latency_ms", m.effectiveApplyLatencyMs)
                .put("restore_latency_ms", m.restoreLatencyMs)
        } ?: JSONObject.NULL)

    private fun decodeExperimental(j: JSONObject): ExperimentalDetectorTest {
        val st = runCatching { ExperimentalState.valueOf(j.optString("state", ExperimentalState.DISARMED.name)) }
            .getOrDefault(ExperimentalState.DISARMED)
        val m = j.optJSONObject("last_metrics")?.let { mj ->
            ExperimentalMetrics(
                surface = if (mj.isNull("surface")) null else mj.optString("surface").takeIf { it.isNotEmpty() },
                contextKind = if (mj.isNull("context_kind")) null else mj.optString("context_kind").takeIf { it.isNotEmpty() },
                decisionLatencyMs = mj.optLong("decision_latency_ms", -1),
                protectionStartLatencyMs = mj.optLong("protection_start_latency_ms", -1),
                effectiveApplyLatencyMs = mj.optLong("effective_apply_latency_ms", -1),
                restoreLatencyMs = mj.optLong("restore_latency_ms", -1),
            )
        }
        return ExperimentalDetectorTest(
            state = st,
            targetDigest = if (j.isNull("target_digest")) null else j.optString("target_digest").takeIf { it.isNotEmpty() },
            targetLabel = if (j.isNull("target_label")) null else j.optString("target_label").takeIf { it.isNotEmpty() },
            anchor = j.optJSONObject("anchor")?.let(::anchor),
            lastMetrics = m,
        )
    }

    private fun event(j: JSONObject) = when (val d = SessionEventCodec.decode(j.toString())) {
        is Decoded.Ok -> d.event
        is Decoded.Invalid -> error("invalid stored event: ${d.reason}")
    }

    private fun policy(p: Policy) = JSONObject().put("version", p.version).put("duration_ms", p.sessionDurationMs)
        .put("scope", JSONArray(p.sessionScope.map { it.wire }))
        .put("dating_always_blocked", p.datingAlwaysBlocked)
        .put("detector_desired_enabled", p.detectorDesiredEnabled)

    private fun policy(j: JSONObject) = Policy(
        version = j.getInt("version"),
        sessionDurationMs = j.getLong("duration_ms"),
        sessionScope = strings(j.getJSONArray("scope")).mapNotNull(Category::fromWire).toSet(),
        datingAlwaysBlocked = j.getBoolean("dating_always_blocked"),
        detectorDesiredEnabled = j.optBoolean("detector_desired_enabled", true),
    )

    internal fun anchor(a: Anchor) = JSONObject().put("boot_id", a.bootId).put("elapsed_ms", a.elapsedMs).put("remaining_ms", a.remainingMs)
        .put("trusted_wall_ms", a.trustedWallMs ?: JSONObject.NULL)
        .put("trusted_remaining_ms", a.trustedRemainingMs ?: JSONObject.NULL)
        .put("trusted_boot_id", a.trustedBootId ?: JSONObject.NULL)

    internal fun anchor(j: JSONObject) = Anchor(
        j.getString("boot_id"), j.getLong("elapsed_ms"), j.getLong("remaining_ms"),
        if (j.isNull("trusted_wall_ms")) null else j.getLong("trusted_wall_ms"),
        if (j.isNull("trusted_remaining_ms")) null else j.getLong("trusted_remaining_ms"),
        if (!j.has("trusted_boot_id") || j.isNull("trusted_boot_id")) null else j.getString("trusted_boot_id"),
    )

    private fun targets(t: Set<PackageTarget>) =
        JSONArray(t.sortedWith(compareBy({ it.userId }, { it.packageName })).map { JSONObject().put("user", it.userId).put("package", it.packageName) })

    private fun targets(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
        .map { PackageTarget(it.getInt("user"), it.getString("package")) }.toSet()

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
}
