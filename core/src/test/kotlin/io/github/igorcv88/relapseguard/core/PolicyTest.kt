package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PolicyTest {
    private val h = PolicyLimits.HOUR_MS
    private val t0 = 1_800_000_000_000L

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
        val r = store.propose(Policy(version = 2, sessionDurationMs = 12 * h), t0)
        assertIs<ProposalResult.Applied>(r)
        assertEquals(12 * h, store.current.sessionDurationMs)
    }

    @Test fun reductionWaits48h() {
        val store = PolicyStore(Policy(version = 1))
        val r = assertIs<ProposalResult.Scheduled>(store.propose(Policy(version = 2, sessionDurationMs = 4 * h), t0))
        assertEquals(t0 + 48 * h, r.effectiveAtMs)
        assertEquals(6 * h, store.promote(t0 + 47 * h).sessionDurationMs)
        assertEquals(4 * h, store.promote(t0 + 48 * h).sessionDurationMs)
    }

    @Test fun mixedChangeCountsAsReduction() {
        val old = Policy(version = 1)
        val new = Policy(version = 2, sessionDurationMs = 24 * h, sessionScope = setOf(Category.INSTAGRAM))
        assertEquals(ChangeKind.REDUCTION, PolicyDiff.classify(old, new))
    }

    @Test fun permanentDatingNeedsConfirmationAndRemovalWaits() {
        val store = PolicyStore(Policy(version = 1))
        assertIs<ProposalResult.Rejected>(store.propose(Policy(version = 2, datingAlwaysBlocked = true), t0))
        assertIs<ProposalResult.Applied>(store.propose(Policy(version = 2, datingAlwaysBlocked = true), t0, confirmedDatingPermanent = true))
        assertIs<ProposalResult.Scheduled>(store.propose(Policy(version = 3), t0))
        assertEquals(true, store.current.datingAlwaysBlocked)
    }

    @Test fun versionMustIncrease() {
        val store = PolicyStore(Policy(version = 3))
        assertIs<ProposalResult.Rejected>(store.propose(Policy(version = 3, sessionDurationMs = 8 * h), t0))
    }
}
