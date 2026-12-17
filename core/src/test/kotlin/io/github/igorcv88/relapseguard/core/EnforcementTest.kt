package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EnforcementTest {
    private val own = "io.github.igorcv88.relapseguard"
    private val a = PackageTarget(0, "com.example.a")
    private val b = PackageTarget(0, "com.example.b")
    private val clone = PackageTarget(150, "com.example.a")

    @Test fun preexistingSuspensionIsNeverOwnedNorRestored() {
        val plan = ReconcilePlanner.plan(setOf(a, b, clone), suspended = setOf(b), ledger = OwnershipLedger(), ownPackage = own)
        assertEquals(setOf(a, clone), plan.toSuspend)
        assertEquals(setOf(b), plan.foreign)
        val ledger = OwnershipLedger().beginSuspend(plan.toSuspend).resolve(suspended = setOf(a, b, clone), observed = setOf(a, b, clone))
        assertEquals(setOf(a, clone), ledger.owned)
        val release = ReconcilePlanner.plan(emptySet(), setOf(a, b, clone), ledger, own)
        assertEquals(setOf(a, clone), release.toRestore)
    }

    @Test fun intentClosesCrashWindow() {
        val l = OwnershipLedger().beginSuspend(setOf(a, b))
        // Processo morreu: a foi suspenso, b não. Próximo início observa e resolve.
        val r = l.resolve(suspended = setOf(a), observed = setOf(a, b))
        assertEquals(setOf(a), r.owned)
        assertTrue(!r.hasPending)
        // Estado não observado (falha de leitura) mantém a intenção.
        assertEquals(setOf(a, b), l.resolve(emptySet(), observed = emptySet()).pendingSuspend)
    }

    @Test fun failedRestoreKeepsOwnership() {
        val l = OwnershipLedger(owned = setOf(a, clone)).beginRestore(setOf(a, clone, b))
        assertEquals(setOf(a, clone), l.pendingRestore, "restore only what is ours")
        val r = l.resolve(suspended = setOf(clone), observed = setOf(a, clone))
        assertEquals(setOf(clone), r.owned)
    }

    @Test fun watchdogResuspendsOwnTargetReleasedByThirdParty() {
        val plan = ReconcilePlanner.plan(setOf(a), suspended = emptySet(), ledger = OwnershipLedger(owned = setOf(a)), ownPackage = own)
        assertEquals(setOf(a), plan.toSuspend)
    }

    @Test fun staleOwnershipIsForgottenWithoutTouchingPackage() {
        val plan = ReconcilePlanner.plan(emptySet(), suspended = emptySet(), ledger = OwnershipLedger(owned = setOf(a)), ownPackage = own)
        assertEquals(setOf(a), plan.stale)
        assertTrue(plan.toRestore.isEmpty())
    }

    @Test fun essentialAndRecoveryToolsAreRefused() {
        val targets = setOf("com.whatsapp", "com.termux", "me.weishu.kernelsu", own, "com.android.vending").map { PackageTarget(0, it) }.toSet()
        val plan = ReconcilePlanner.plan(targets, emptySet(), OwnershipLedger(), own)
        assertTrue(plan.toSuspend.isEmpty())
        assertEquals(targets, plan.refused)
    }

    @Test fun invalidTargetsCannotBeBuilt() {
        assertFailsWith<IllegalArgumentException> { PackageTarget(0, "com.x; reboot") }
        assertFailsWith<IllegalArgumentException> { PackageTarget(-1, "com.example.a") }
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
