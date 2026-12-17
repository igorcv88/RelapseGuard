package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PolicyTest {
    private val h = PolicyLimits.HOUR_MS
    private val t0 = 1_800_000_000_000L
    private val n0 = Now(t0, 0, "boot-1")
    private fun at(ms: Long) = Now(t0 + ms, ms, "boot-1")

    @Test fun defaultsMatchSpec() {
        val p = Policy(version = 1)
        assertEquals(6 * h, p.sessionDurationMs)
        assertEquals(setOf(Category.INSTAGRAM, Category.DATING), p.sessionScope)
        assertEquals(false, p.datingAlwaysBlocked)
    }

    @Test fun invalidPoliciesRejected() {
        assertFailsWith<IllegalArgumentException> { Policy(version = 1, sessionDurationMs = 2 * h) }
        assertFailsWith<IllegalArgumentException> { Policy(version = 1, sessionDurationMs = 48 * h) }
        assertFailsWith<IllegalArgumentException> { Policy(version = 1, sessionScope = setOf(Category.DATING)) }
    }

    @Test fun expansionIsImmediate() {
        val store = PolicyStore(Policy(version = 1))
        val r = store.propose(Policy(version = 2, sessionDurationMs = 12 * h), n0)
        assertIs<ProposalResult.Applied>(r)
        assertEquals(12 * h, store.current.sessionDurationMs)
    }

    @Test fun reductionWaits48h() {
        val store = PolicyStore(Policy(version = 1))
        val r = assertIs<ProposalResult.Scheduled>(store.propose(Policy(version = 2, sessionDurationMs = 4 * h), n0))
        assertEquals(t0 + 48 * h, r.effectiveAtMs)
        assertEquals(6 * h, store.promote(at(47 * h)).sessionDurationMs)
        assertEquals(4 * h, store.promote(at(48 * h)).sessionDurationMs)
    }

    @Test fun mixedChangeCountsAsReduction() {
        val old = Policy(version = 1)
        val new = Policy(version = 2, sessionDurationMs = 24 * h, sessionScope = setOf(Category.INSTAGRAM))
        assertEquals(ChangeKind.REDUCTION, PolicyDiff.classify(old, new))
    }

    @Test fun permanentDatingNeedsConfirmationAndRemovalWaits() {
        val store = PolicyStore(Policy(version = 1))
        assertIs<ProposalResult.Rejected>(store.propose(Policy(version = 2, datingAlwaysBlocked = true), n0))
        assertIs<ProposalResult.Applied>(store.propose(Policy(version = 2, datingAlwaysBlocked = true), n0, confirmedDatingPermanent = true))
        assertIs<ProposalResult.Scheduled>(store.propose(Policy(version = 3), n0))
        assertEquals(true, store.current.datingAlwaysBlocked)
    }

    @Test fun graceIgnoresWallClockJumps() {
        val store = PolicyStore(Policy(version = 1))
        store.propose(Policy(version = 2, sessionDurationMs = 4 * h), n0)
        // Relógio do sistema adiantado 3 dias, 1 h real: a carência continua.
        assertEquals(6 * h, store.promote(Now(t0 + 72 * h, h, "boot-1")).sessionDurationMs)
        // Reboot sem hora confiável: tempo desligado não conta.
        assertEquals(6 * h, store.promote(Now(t0 + 99 * h, 10, "boot-2")).sessionDurationMs)
        assertEquals(47 * h, store.graceRemainingMs(Now(t0, 10, "boot-2")))
    }

    @Test fun testPoliciesAreShortAndNeverStored() {
        val test = Policy(version = 1, sessionDurationMs = 2 * 60_000L, testPackage = "com.example.test")
        assertFailsWith<IllegalArgumentException> { Policy(version = 1, sessionDurationMs = 2 * 60_000L) }
        assertFailsWith<IllegalArgumentException> { PolicyStore(test) }
        assertIs<ProposalResult.Rejected>(PolicyStore(Policy(version = 1)).propose(test.copy(version = 2), n0))
    }

    @Test fun versionMustIncrease() {
        val store = PolicyStore(Policy(version = 3))
        assertIs<ProposalResult.Rejected>(store.propose(Policy(version = 3, sessionDurationMs = 8 * h), n0))
    }
}
