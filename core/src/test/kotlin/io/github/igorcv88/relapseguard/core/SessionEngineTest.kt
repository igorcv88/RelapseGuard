package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SessionEngineTest {
    private val h = PolicyLimits.HOUR_MS
    private val policy = Policy(version = 1)
    private var counter = 0
    private val engine = SessionEngine("device-aaaa", newId = { "id-%08d".format(++counter) })
    private val t0 = 1_800_000_000_000L

    private fun now(wall: Long, elapsed: Long, boot: String = "boot-1") = Now(wall, elapsed, boot)

    private fun started(at: Now = now(t0, 1_000)): Pair<EngineState, SessionEvent> {
        val (s, r) = engine.startLocal(EngineState(), at, policy, 1, EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE)
        return s to assertIs<StartResult.Started>(r).event
    }

    private fun remote(device: String, startedAt: Long, durationMs: Long = 6 * h, id: String = "ev-$device-$startedAt") =
        SessionEvent(id, "ss-$device-$startedAt", device, EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE, 1, 1,
            setOf(Category.INSTAGRAM, Category.DATING), startedAt, startedAt + durationMs)

    @Test fun localTriggerLocksBothGroupsForDefaultDuration() {
        val (s, e) = started()
        assertEquals(6 * h, e.durationMs)
        val st = assertIs<FlowStatus.Locked>(engine.status(s, now(t0, 1_000), policy))
        assertEquals(setOf(Category.INSTAGRAM, Category.DATING), st.blocked)
        assertEquals(6 * h, st.remainingMs)
        assertEquals(listOf(e), s.outbox)
    }

    @Test fun repeatedTriggerDoesNotExtend() {
        val (s, _) = started()
        val later = now(t0 + h, 1_000 + h)
        val (s2, r) = engine.startLocal(s, later, policy, 1, EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE)
        assertEquals(StartResult.AlreadyLocked, r)
        assertEquals(5 * h, (engine.status(s2, later, policy) as FlowStatus.Locked).remainingMs)
    }

    @Test fun monotonicClockIgnoresWallChangesWithinBoot() {
        val (s, _) = started()
        // Relógio de parede adiantado 10 h, mas só 1 h monotônica passou.
        val st = engine.status(s, now(t0 + 10 * h, 1_000 + h), policy)
        assertEquals(5 * h, (st as FlowStatus.Locked).remainingMs)
    }

    @Test fun expiresAndRestoresBaseline() {
        val (s, _) = started()
        val after = now(t0 + 6 * h, 1_000 + 6 * h)
        val s2 = engine.tick(s, after)
        assertTrue(s2.sessions.isEmpty())
        assertTrue(s2.outbox.isEmpty(), "outbox expires with session")
        assertEquals(FlowStatus.Ready(emptySet()), engine.status(s2, after, policy))
    }

    @Test fun baselineDatingBlockSurvivesExpiry() {
        val p = Policy(version = 2, datingAlwaysBlocked = true)
        val (s, _) = started()
        val after = engine.tick(s, now(t0 + 7 * h, 1_000 + 7 * h))
        assertEquals(FlowStatus.Ready(setOf(Category.DATING)), engine.status(after, now(t0 + 7 * h, 1_000 + 7 * h), p))
    }

    @Test fun rebootWithoutTrustedTimeNeverShortens() {
        val (s, _) = started()
        val checkpoint = engine.tick(s, now(t0 + h, 1_000 + h)) // 5 h restantes
        // Reboot com relógio do sistema adiantado 3 dias: nada muda, tempo desligado não é creditado.
        val forward = now(t0 + 72 * h, 5_000, "boot-2")
        assertEquals(5 * h, (engine.status(checkpoint, forward, policy) as FlowStatus.Locked).remainingMs)
        val re = engine.tick(checkpoint, forward)
        assertEquals(4 * h, (engine.status(re, now(t0 + 73 * h, 5_000 + h, "boot-2"), policy) as FlowStatus.Locked).remainingMs)
    }

    @Test fun trustedTimeCreditsDowntimeAcrossReboot() {
        val start = Now(t0, 1_000, "boot-1", trustedWallMs = t0)
        val (s0, r) = engine.startLocal(EngineState(), start, policy, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        assertIs<StartResult.Started>(r)
        val cp = engine.tick(s0, Now(t0 + h, 1_000 + h, "boot-1", t0 + h))
        // Desligado 2 h; após o boot ainda sem rede: 5 h. Quando a hora confiável chega: 3 h.
        val offline = engine.tick(cp, Now(t0 + 99 * h, 2_000, "boot-2", null))
        assertEquals(5 * h, (engine.status(offline, Now(t0 + 99 * h, 2_000, "boot-2"), policy) as FlowStatus.Locked).remainingMs)
        val online = Now(t0 + 3 * h, 2_000, "boot-2", t0 + 3 * h)
        assertEquals(3 * h, (engine.status(offline, online, policy) as FlowStatus.Locked).remainingMs)
    }

    @Test fun remoteSessionAcceptedOnceAndDuplicatesIgnored() {
        val n = now(t0, 1_000)
        val ev = remote("device-bbbb", t0 - h)
        val (s1, r1) = engine.acceptRemote(EngineState(), n, ev, policy)
        assertEquals(RemoteResult.Accepted, r1)
        assertEquals(5 * h, (engine.status(s1, n, policy) as FlowStatus.Locked).remainingMs)
        val (s2, r2) = engine.acceptRemote(s1, now(t0 + h, 1_000 + h), ev, policy)
        assertEquals(RemoteResult.Duplicate, r2)
        assertEquals(4 * h, (engine.status(s2, now(t0 + h, 1_000 + h), policy) as FlowStatus.Locked).remainingMs)
        // Mesmo session_id com outro event_id (retry) também não prolonga.
        val retry = ev.copy(eventId = "ev-retry-0001", expiresAtMs = ev.expiresAtMs + 3 * h, startedAtMs = ev.startedAtMs + 3 * h)
        assertEquals(RemoteResult.Duplicate, engine.acceptRemote(s2, now(t0 + h, 1_000 + h), retry, policy).second)
    }

    @Test fun expiredRemoteDoesNotResurrect() {
        val ev = remote("device-bbbb", t0 - 7 * h)
        assertEquals(RemoteResult.Expired, engine.acceptRemote(EngineState(), now(t0, 1_000), ev, policy).second)
    }

    @Test fun sameOriginCannotChainSessions() {
        val n = now(t0, 1_000)
        val (s1, _) = engine.acceptRemote(EngineState(), n, remote("device-bbbb", t0 - h), policy)
        val (_, r) = engine.acceptRemote(s1, n, remote("device-bbbb", t0), policy)
        assertEquals(RemoteResult.SameOriginActive, r)
    }

    @Test fun distinctOfflineSessionsReconcileWithoutShortening() {
        val (local, _) = started(now(t0, 1_000))
        val n = now(t0 + h, 1_000 + h)
        val (s, r) = engine.acceptRemote(local, n, remote("device-bbbb", t0 + 30 * 60_000), policy)
        assertEquals(RemoteResult.Accepted, r)
        // Local: 5 h; remota: 5 h 30 min. Vale a maior, nenhuma é encurtada.
        assertEquals(5 * h + 30 * 60_000, (engine.status(s, n, policy) as FlowStatus.Locked).remainingMs)
        assertEquals(2, s.sessions.size)
    }

    @Test fun remoteBoundsAndScopeAreValidatedLocally() {
        val n = now(t0, 1_000)
        assertIs<RemoteResult.Rejected>(engine.acceptRemote(EngineState(), n, remote("device-bbbb", t0, 48 * h), policy).second)
        assertIs<RemoteResult.Rejected>(engine.acceptRemote(EngineState(), n, remote("device-bbbb", t0 + h), policy).second)
        val igOnly = Policy(version = 1, sessionScope = setOf(Category.INSTAGRAM))
        val (s, _) = engine.acceptRemote(EngineState(), n, remote("device-bbbb", t0), igOnly)
        assertEquals(setOf(Category.INSTAGRAM), engine.status(s, n, igOnly).blocked)
    }

    @Test fun testSessionLocksWithoutCategories() {
        val test = Policy(version = 1, sessionDurationMs = 5 * 60_000L, testPackage = "com.example.test")
        val n = now(t0, 1_000)
        val (s, r) = engine.startLocal(EngineState(), n, test, 1, EventType.VOLUNTARY, RiskCode.SYNTHETIC_TEST)
        assertIs<StartResult.Started>(r)
        val st = assertIs<FlowStatus.Locked>(engine.status(s, n, policy))
        assertEquals(emptySet(), st.blocked)
        assertEquals(5 * 60_000L, st.remainingMs)
    }

    @Test fun acknowledgeOnlyDrainsOutbox() {
        val (s, e) = started()
        val acked = engine.acknowledge(s, e.eventId)
        assertTrue(acked.outbox.isEmpty())
        assertEquals(s.sessions, acked.sessions)
    }

    @Test fun sameBootTrustedClockJumpNeverShortensOrLengthensSession() {
        val start = Now(t0, 1_000, "boot-1", trustedWallMs = t0)
        val (s, _) = started(start)
        // Salto brusco de +5 h em trustedWallMs e +30 dias em wallMs dentro do MESMO boot (só 1 h monotônica passou).
        val jumpFwd = Now(t0 + 30 * 24 * h, 1_000 + h, "boot-1", trustedWallMs = t0 + 5 * h)
        assertEquals(5 * h, (engine.status(s, jumpFwd, policy) as FlowStatus.Locked).remainingMs)
        // Salto para trás de trustedWallMs no mesmo boot também não altera o tempo monotônico.
        val jumpBack = Now(t0 - 30 * 24 * h, 1_000 + 2 * h, "boot-1", trustedWallMs = t0 - 5 * h)
        assertEquals(4 * h, (engine.status(s, jumpBack, policy) as FlowStatus.Locked).remainingMs)
    }

    private fun withTest(at: Now): EngineState {
        val test = Policy(version = 1, sessionDurationMs = 5 * 60_000L, testPackage = "com.example.test")
        return engine.startLocal(EngineState(), at, test, 1, EventType.VOLUNTARY, RiskCode.SYNTHETIC_TEST).first
    }

    @Test fun realTriggerAlwaysStartsFullSession() {
        val n = now(t0, 1_000)
        for ((type, risk) in listOf(EventType.RISK_TRIGGER to RiskCode.KNOWN_PROFILE, EventType.VOLUNTARY to RiskCode.VOLUNTARY)) {
            val (s, r) = engine.startLocal(withTest(n), n, policy, 1, type, risk)
            val e = assertIs<StartResult.Started>(r).event
            assertEquals(listOf(e), s.sessions.map { it.event })
            assertEquals(listOf(e), s.outbox)
            assertEquals(FlowStatus.Locked(setOf(Category.INSTAGRAM, Category.DATING), 6 * h), engine.status(s, n, policy))
        }
    }

    @Test fun sessionWithoutLocalScopeDoesNotReplaceAFullOne() {
        val n = now(t0, 1_000)
        val igOnly = Policy(version = 1, sessionScope = setOf(Category.INSTAGRAM))
        val datingOnly = remote("device-bbbb", t0).copy(scope = setOf(Category.DATING))
        val (s, _) = engine.acceptRemote(EngineState(), n, datingOnly, igOnly)
        val (s2, r) = engine.startLocal(s, n, igOnly, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        assertIs<StartResult.Started>(r)
        assertEquals(setOf(Category.INSTAGRAM), engine.status(s2, n, igOnly).blocked)
    }

    @Test fun testNeverStartsDuringAnySessionAndDoesNotHideOwnRemoteSession() {
        val n = now(t0, 1_000)
        val (real, _) = started(n)
        assertEquals(StartResult.AlreadyLocked, engine.startLocal(real, n, policy, 1, EventType.VOLUNTARY, RiskCode.SYNTHETIC_TEST).second)
        assertEquals(StartResult.AlreadyLocked, engine.startLocal(withTest(n), n, policy, 1, EventType.VOLUNTARY, RiskCode.SYNTHETIC_TEST).second)
        assertEquals(RemoteResult.Accepted, engine.acceptRemote(withTest(n), n, remote("device-aaaa", t0), policy).second)
        assertEquals(0L, engine.protectiveRemainingMs(withTest(n), n))
        assertEquals(6 * h, engine.protectiveRemainingMs(real, n))
    }
}
