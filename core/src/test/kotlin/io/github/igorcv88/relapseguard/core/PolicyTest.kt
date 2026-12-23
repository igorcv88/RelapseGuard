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

    @Test fun repeatedIdenticalReductionPreservesAnchorWhileDeeperResets48h() {
        val store = PolicyStore(Policy(version = 1, sessionDurationMs = 8 * h))
        store.propose(Policy(version = 2, sessionDurationMs = 6 * h), n0)
        // Após 20 h, repetir a mesma redução (6 h) preserva o restante de 28 h.
        store.propose(Policy(version = 3, sessionDurationMs = 6 * h), at(20 * h))
        assertEquals(28 * h, store.graceRemainingMs(at(20 * h)))
        // Redução ainda maior (4 h) reinicia carência completa de 48 h.
        store.propose(Policy(version = 4, sessionDurationMs = 4 * h), at(20 * h))
        assertEquals(48 * h, store.graceRemainingMs(at(20 * h)))
    }

    @Test fun concurrentExpansionOnAnotherAxisDoesNotReleaseUnrelatedPendingReduction() {
        val store = PolicyStore(Policy(version = 1, sessionDurationMs = 6 * h, datingAlwaysBlocked = true))
        // Agenda desativação do bloqueio permanente (48 h).
        store.propose(Policy(version = 2, sessionDurationMs = 6 * h, datingAlwaysBlocked = false), n0)
        // Após 10 h, aumenta duração para 12 h mantendo datingAlwaysBlocked = true.
        val r = store.propose(Policy(version = 3, sessionDurationMs = 12 * h, datingAlwaysBlocked = true), at(10 * h))
        assertIs<ProposalResult.Applied>(r)
        assertEquals(12 * h, store.current.sessionDurationMs)
        assertEquals(true, store.current.datingAlwaysBlocked)
        // A redução pendente de datingAlwaysBlocked continua com 38 h restantes e já carrega 12 h.
        assertEquals(38 * h, store.graceRemainingMs(at(10 * h)))
        assertEquals(12 * h, store.pending?.policy?.sessionDurationMs)
        assertEquals(false, store.pending?.policy?.datingAlwaysBlocked)
        // Cancelamento explícito restaura proteção imediatamente.
        assertEquals(true, store.cancelPending())
        assertEquals(null, store.pending)
    }

    @Test fun detectorDisableAndAgentDeactivationRequire48hGrace() {
        val store = PolicyStore(Policy(version = 1, detectorDesiredEnabled = true))
        assertIs<ProposalResult.Scheduled>(store.propose(Policy(version = 2, detectorDesiredEnabled = false), n0))
        assertEquals(true, store.current.detectorDesiredEnabled)
        assertEquals(false, store.promote(at(48 * h)).detectorDesiredEnabled)
        // Reativar é imediato.
        assertIs<ProposalResult.Applied>(store.propose(Policy(version = 3, detectorDesiredEnabled = true), at(48 * h)))
        assertEquals(true, store.current.detectorDesiredEnabled)

        // Desativação voluntária do agente (recuperação local sem custodiante).
        var lc = AgentLifecycle().requestDeactivation(n0)
        assertEquals(AgentMode.ACTIVE, lc.mode)
        assertEquals(48 * h, lc.graceRemainingMs(n0))
        // Solicitação repetida não reinicia prazo.
        lc = lc.promote(at(10 * h), false).requestDeactivation(at(10 * h))
        assertEquals(38 * h, lc.graceRemainingMs(at(10 * h)))
        val done = lc.confirmDeactivation(at(48 * h), 0)
        assertEquals(AgentMode.DEACTIVATED_BY_GRACE, done.mode)
        assertEquals(AgentMode.ACTIVE, done.cancelOrReactivate().mode)
    }

    @Test fun activeSessionIsNeverShortenedWhenPolicyGraceExpires() {
        val eng = SessionEngine("dev-1", { "id-${System.nanoTime()}" })
        val store = PolicyStore(Policy(version = 1, sessionDurationMs = 8 * h))
        store.propose(Policy(version = 2, sessionDurationMs = 4 * h), n0)
        // Inicia sessão real de 8 h quando faltam 1 h para a carência vencer.
        val (es, _) = eng.startLocal(EngineState(), at(47 * h), store.current, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        // Na hora 48, a carência vence e a política futura cai para 4 h, mas a sessão ativa mantém 7 h restantes!
        val promoted = store.promote(at(48 * h))
        assertEquals(4 * h, promoted.sessionDurationMs)
        val st = assertIs<FlowStatus.Locked>(eng.status(es, at(48 * h), promoted))
        assertEquals(7 * h, st.remainingMs)
    }

    @Test fun expiredGraceOnlyOpensConfirmationWhichLapses() {
        val lc = AgentLifecycle().requestDeactivation(n0)
        assertEquals(lc.promote(at(47 * h), false), lc.confirmDeactivation(at(47 * h), 0)) // cedo demais: sem efeito
        val open = lc.promote(at(48 * h), false)
        assertEquals(AgentMode.ACTIVE, open.mode)
        assertEquals(false, open.isUninstallAuthorized())
        assertEquals(24 * h, open.confirmationRemainingMs(at(48 * h)))
        assertEquals(open, open.requestDeactivation(at(48 * h)))
        assertEquals(AgentMode.DEACTIVATED_BY_GRACE, open.confirmDeactivation(at(71 * h), 0).mode)
        // Sem confirmação: caduca, e um novo pedido recomeça as 48 h.
        val lapsed = open.promote(at(72 * h), false)
        assertEquals(AgentLifecycle(), lapsed)
        assertEquals(AgentLifecycle(), open.confirmDeactivation(at(72 * h), 0))
        assertEquals(48 * h, lapsed.requestDeactivation(at(72 * h)).graceRemainingMs(at(72 * h)))
        // Relógio do sistema adiantado não consome a janela.
        assertEquals(24 * h, open.confirmationRemainingMs(Now(t0 + 999 * h, 48 * h, "boot-1")))
    }

    @Test fun confirmedDeactivationWaitsCurrentSessionOnceAndIsBounded() {
        val open = AgentLifecycle().requestDeactivation(n0).promote(at(48 * h), true)
        val waiting = open.confirmDeactivation(at(49 * h), 5 * h)
        assertEquals(AgentMode.ACTIVE, waiting.mode)
        assertEquals(false, waiting.isUninstallAuthorized())
        // Confirmar de novo, ou outra sessão mais longa, não prolonga a espera.
        assertEquals(4 * h, waiting.confirmDeactivation(at(50 * h), 24 * h).confirmationRemainingMs(at(50 * h)))
        assertEquals(AgentMode.ACTIVE, waiting.promote(at(53 * h), true).mode)
        assertEquals(AgentMode.DEACTIVATED_BY_GRACE, waiting.promote(at(54 * h), true).mode)
        // Sessão encerrada antes: não há o que esperar.
        assertEquals(AgentMode.DEACTIVATED_BY_GRACE, waiting.promote(at(50 * h), false).mode)
        // Teto de 24 h e cancelamento sempre disponível.
        assertEquals(24 * h, open.confirmDeactivation(at(49 * h), 40 * h).confirmationRemainingMs(at(49 * h)))
        assertEquals(AgentLifecycle(), waiting.cancelOrReactivate())
    }

    @Test fun custodianAuthorizationDoesNotDependOnConfirmation() {
        assertEquals(true, AgentLifecycle().requestDeactivation(n0).authorizeA07Uninstall().promote(at(1), true).isUninstallAuthorized())
    }
}
