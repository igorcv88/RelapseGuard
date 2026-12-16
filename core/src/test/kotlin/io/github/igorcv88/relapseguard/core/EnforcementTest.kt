package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals

class EnforcementTest {
    private val a = PackageTarget(0, "com.example.a")
    private val b = PackageTarget(0, "com.example.b")
    private val clone = PackageTarget(95, "com.example.a")

    @Test fun preexistingSuspensionIsNeverOwnedNorRestored() {
        val ledger = OwnershipLedger()
        val plan = ledger.planApply(setOf(a, b, clone), currentlySuspended = setOf(b))
        assertEquals(setOf(a, clone), plan.toSuspend)
        assertEquals(setOf(b), plan.alreadySuspendedByOthers)
        val after = ledger.recordSuspended(plan.toSuspend)
        assertEquals(setOf(a, clone), after.planRestore())
    }

    @Test fun ownTargetReactivatedIsSuspendedAgain() {
        val ledger = OwnershipLedger(setOf(a))
        assertEquals(setOf(a), ledger.planApply(setOf(a), currentlySuspended = emptySet()).toSuspend)
        assertEquals(emptySet(), ledger.planApply(setOf(a), currentlySuspended = setOf(a)).alreadySuspendedByOthers)
    }

    @Test fun partialRestoreKeepsUnconfirmedOwnership() {
        val ledger = OwnershipLedger(setOf(a, clone)).recordRestored(setOf(a))
        assertEquals(setOf(clone), ledger.owned)
    }

    @Test fun postInstallFallbackIsDegradedNotApplied() {
        assertEquals(CoverageStatus.DEGRADED, CoverageReport.installStatus(InstallOutcome.POST_INSTALL_SUSPENDED))
        assertEquals(CoverageStatus.APPLIED, CoverageReport.installStatus(InstallOutcome.INSTALL_DENIED))
        val r = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.APPLIED)
        assertEquals(false, r.complete)
        val full = Capability.entries.fold(CoverageReport.unknown()) { acc, c -> acc.with(c, CoverageStatus.APPLIED) }
        assertEquals(true, full.complete)
    }
}
