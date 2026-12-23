package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** D05: mensagens reais do coordenador Python aplicadas pelo cliente. */
class SyncTest {
    private val doc = JSONObject(File(System.getProperty("relapseguard.syncCases")).readText())
    private val dev = doc.getString("device_id")
    private val mac = EnvelopeCodec.hmac(EnvelopeCodec.unhex(doc.getString("key_hex")))
    private val nowMs = doc.getLong("now_ms")
    private val now = Now(nowMs, 1_000_000, "boot-1", nowMs)
    private val core = SyncCore(dev, mac)
    private var n = 0
    private val eng = SessionEngine(dev, { "id-%08d".format(++n) })
    private val policy = Policy(version = 1)
    private val req = doc.getJSONObject("request").let {
        RecoveryRequest(it.getString("request_id"), it.getString("device_id"), it.getString("action"), it.getString("created_at"), it.getString("expires_at"))
    }

    @Test fun stateFromCoordinatorAddsRemoteSessionAndPinsCustodian() {
        val (s1, inb) = core.open(SyncState(), doc.getString("state"), nowMs)
        val st = assertIs<Inbound.State>(inb)
        assertEquals(1, st.sessions.size)
        assertEquals("pc-bbbbbbbb", st.sessions[0].deviceId)
        val (es, s2) = core.applyState(EngineState(), s1, st, eng, now, policy)
        assertEquals(listOf("ses-pc-000001"), es.sessions.map { it.event.sessionId })
        assertTrue(es.sessions[0].appliedScope.contains(Category.INSTAGRAM))
        assertEquals(st.custodian, s2.custodian)
        // Replay do mesmo estado é recusado; e reaplicar não duplica sessões.
        assertEquals(Inbound.Invalid("replay"), core.open(s2, doc.getString("state"), nowMs).second)
        assertEquals(1, core.applyState(es, s2, st, eng, now, policy).first.sessions.size)
    }

    @Test fun stateWindowAndWrongKey() {
        assertEquals(Inbound.Invalid("window"), core.open(SyncState(), doc.getString("state"), nowMs + 11 * 60_000).second)
        val other = SyncCore(dev, EnvelopeCodec.hmac(ByteArray(32)))
        assertEquals(Inbound.Invalid("mac"), other.open(SyncState(), doc.getString("state"), nowMs).second)
    }

    @Test fun receiptAcknowledgesOutbox() {
        val (es0, _) = eng.startLocal(EngineState(), now, policy, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        val ev = es0.outbox.single()
        val (_, out) = core.outgoing(es0, SyncState(), nowMs)
        assertEquals(1, out.size)
        val (_, inb) = core.open(SyncState(), doc.getString("receipt"), nowMs)
        val r = assertIs<Inbound.Receipt>(inb)
        val (es1, _) = core.applyReceipt(es0, SyncState(), r.copy(eventId = ev.eventId), eng)
        assertTrue(es1.outbox.isEmpty())
        assertEquals(1, es1.sessions.size)       // recibo nunca altera prazo
    }

    @Test fun syntheticTestNeverPublished() {
        val (es0, _) = eng.startLocal(EngineState(), now, policy, 1, EventType.RISK_TRIGGER, RiskCode.SYNTHETIC_TEST)
        assertTrue(core.outgoing(es0, SyncState(), nowMs).second.isEmpty())
    }

    @Test fun outboundSeqStrictlyIncreasing() {
        val (es0, _) = eng.startLocal(EngineState(), now, policy, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        val (s1, a) = core.outgoing(es0, SyncState(), nowMs)
        val (_, b) = core.outgoing(es0, s1, nowMs)
        val sa = JSONObject(a.single()).getLong("seq")
        val sb = JSONObject(b.single()).getLong("seq")
        assertTrue(sb > sa)
    }

    private fun pinned(): SyncState {
        val (s1, inb) = core.open(SyncState(), doc.getString("state"), nowMs)
        return core.applyState(EngineState(), s1, inb as Inbound.State, eng, now, policy).second
            .copy(pendingRequests = mapOf(req.requestId to req))
    }

    @Test fun grantVerifiedOnDeviceAndSingleUse() {
        val (s1, inb) = core.open(pinned(), doc.getString("grant"), nowMs)
        val g = assertIs<Inbound.Grant>(inb)
        val (s2, res) = core.applyGrant(s1, g.grant, nowMs)
        assertEquals(GrantResult.Apply("end_sessions"), res)
        assertEquals(GrantResult.Refused("reused"), core.applyGrant(s2.copy(pendingRequests = mapOf(req.requestId to req)), g.grant, nowMs).second)
        assertEquals(GrantResult.Refused("unknown request"), core.applyGrant(s2, g.grant, nowMs).second)
    }

    @Test fun grantWithoutPinnedCustodianOrFromOtherKeyRefused() {
        val (s1, inb) = core.open(SyncState(pendingRequests = mapOf(req.requestId to req)), doc.getString("grant"), nowMs)
        assertEquals(GrantResult.Refused("no custodian"), core.applyGrant(s1, (inb as Inbound.Grant).grant, nowMs).second)
        val impostor = Custodian("Y3JlZGVudGlhbC10ZXN0LTAwMDE", "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAAAA", "custodia.example.org", "https://custodia.example.org")
        val res = core.applyGrant(s1.copy(custodian = impostor), inb.grant, nowMs).second
        assertIs<GrantResult.Refused>(res)
    }

    @Test fun custodianChangeNeedsGrantOrGrace() {
        val base = pinned()
        val c2 = base.custodian!!.copy(credentialId = "b3RoZXI")
        val st = Inbound.State(1, emptyList(), c2)
        val (_, s1) = core.applyState(EngineState(), base, st, eng, now, policy)
        assertEquals(base.custodian, s1.custodian)              // não troca na hora
        assertEquals(c2, s1.candidate)
        val later = now.copy(elapsedMs = now.elapsedMs + 47 * 3_600_000L, trustedWallMs = nowMs + 47 * 3_600_000L)
        assertEquals(base.custodian, core.applyState(EngineState(), s1, st, eng, later, policy).second.custodian)
        val after = now.copy(elapsedMs = now.elapsedMs + 49 * 3_600_000L, trustedWallMs = nowMs + 49 * 3_600_000L)
        assertEquals(c2, core.applyState(EngineState(), s1, st, eng, after, policy).second.custodian)
        // Com concessão change_custodian do atual, troca imediata.
        assertEquals(c2, core.applyState(EngineState(), base.copy(changeAuthorized = true), st, eng, now, policy).second.custodian)
        // Estado sem custodiante não apaga o fixado.
        assertEquals(base.custodian, core.applyState(EngineState(), base, Inbound.State(2, emptyList(), null), eng, now, policy).second.custodian)
    }

    @Test fun codecRoundTrip() {
        val s = core.requestRecovery(pinned(), "disable_detector", "req-abcdef01", nowMs)!!.first
            .copy(candidateAnchor = Countdown.start(now, 1000), usedRequests = mapOf("x" to 5L))
        assertEquals(s, SyncCodec.decode(SyncCodec.encode(s)))
        assertNull(core.requestRecovery(SyncState(), "format_disk", "req-abcdef02", nowMs))
    }

    @Test fun firstConfigurationAllowedUnderPermanentBlockOnly() {
        val permanent = FlowStatus.Ready(setOf(Category.DATING))
        assertTrue(SyncConfigRule.allowed(permanent, hasConfig = false, removing = false))
        assertEquals(false, SyncConfigRule.allowed(permanent, hasConfig = true, removing = false))
        assertEquals(false, SyncConfigRule.allowed(permanent, hasConfig = true, removing = true))
        assertEquals(false, SyncConfigRule.allowed(permanent, hasConfig = false, removing = true))
        assertEquals(false, SyncConfigRule.allowed(FlowStatus.Locked(emptySet(), 1), hasConfig = false, removing = false))
        assertTrue(SyncConfigRule.allowed(FlowStatus.Ready(emptySet()), hasConfig = true, removing = true))
    }

    @Test fun firstCustodianUnderRestrictionWaits48h() {
        val restricted = Policy(version = 2, datingAlwaysBlocked = true)
        val st = core.open(SyncState(), doc.getString("state"), nowMs).second as Inbound.State
        val s1 = core.applyState(EngineState(), SyncState(), st, eng, now, restricted).second
        assertNull(s1.custodian)
        assertEquals(PolicyLimits.REDUCTION_GRACE_MS, core.candidateRemainingMs(s1, now))
        val later = Now(nowMs, 1_000_000 + PolicyLimits.REDUCTION_GRACE_MS, "boot-1")
        assertEquals(st.custodian, core.applyState(EngineState(), s1, st, eng, later, restricted).second.custodian)
    }
}
