package io.github.igorcv88.relapseguard.core

/** Categorias de intervenção. O protocolo transporta apenas estes códigos. */
enum class Category(val wire: String) {
    INSTAGRAM("instagram"),
    DATING("dating");

    companion object {
        fun fromWire(code: String): Category? = entries.firstOrNull { it.wire == code }
    }
}

object PolicyLimits {
    const val HOUR_MS: Long = 3_600_000L
    const val DEFAULT_SESSION_MS: Long = 6 * HOUR_MS
    const val MIN_SESSION_MS: Long = 4 * HOUR_MS
    const val MAX_SESSION_MS: Long = 24 * HOUR_MS
    const val REDUCTION_GRACE_MS: Long = 48 * HOUR_MS
    val ALLOWED_SESSION_MS: Set<Long> = setOf(4, 6, 8, 12, 24).map { it * HOUR_MS }.toSet()

    /** Modo de teste controlado: só com app não essencial escolhido, nunca com o catálogo. */
    val TEST_SESSION_MS: Set<Long> = setOf(2L, 5L, 15L).map { it * 60_000L }.toSet()
}

/**
 * Política de base. Uma sessão LOCKED aplica [sessionScope] durante [sessionDurationMs].
 * [datingAlwaysBlocked] é a opção separada de bloqueio permanente de relacionamento,
 * desligada por padrão e ativável somente com confirmação explícita.
 */
data class Policy(
    val version: Int,
    val sessionDurationMs: Long = PolicyLimits.DEFAULT_SESSION_MS,
    val sessionScope: Set<Category> = setOf(Category.INSTAGRAM, Category.DATING),
    val datingAlwaysBlocked: Boolean = false,
    /** Se presente, a política é uma execução de teste: alvo único, duração reduzida, fora do PolicyStore. */
    val testPackage: String? = null,
    /** C07/C4: desejo governado do detector local (desativar exige carência de 48 h; reativar é imediato). */
    val detectorDesiredEnabled: Boolean = true,
) {
    init {
        require(version >= 1) { "policy version must be >= 1" }
        val allowed = if (testPackage != null) PolicyLimits.TEST_SESSION_MS else PolicyLimits.ALLOWED_SESSION_MS
        require(sessionDurationMs in allowed) { "duration not in allowed set" }
        require(Category.INSTAGRAM in sessionScope) { "instagram is always part of a session" }
    }

    /** Categorias bloqueadas fora de sessão. Instagram nunca é bloqueado só pela base. */
    fun baselineBlocked(): Set<Category> = if (datingAlwaysBlocked) setOf(Category.DATING) else emptySet()

    fun sameEffectiveSettings(other: Policy): Boolean =
        sessionDurationMs == other.sessionDurationMs &&
            sessionScope == other.sessionScope &&
            datingAlwaysBlocked == other.datingAlwaysBlocked &&
            detectorDesiredEnabled == other.detectorDesiredEnabled
}

enum class ChangeKind { NONE, EXPANSION, REDUCTION }

object PolicyDiff {
    /** Qualquer componente que diminua proteção torna a mudança inteira uma redução. */
    fun classify(old: Policy, new: Policy): ChangeKind {
        var expands = false
        var reduces = false
        when {
            new.sessionDurationMs > old.sessionDurationMs -> expands = true
            new.sessionDurationMs < old.sessionDurationMs -> reduces = true
        }
        if ((new.sessionScope - old.sessionScope).isNotEmpty()) expands = true
        if ((old.sessionScope - new.sessionScope).isNotEmpty()) reduces = true
        if (new.datingAlwaysBlocked && !old.datingAlwaysBlocked) expands = true
        if (!new.datingAlwaysBlocked && old.datingAlwaysBlocked) reduces = true
        if (new.detectorDesiredEnabled && !old.detectorDesiredEnabled) expands = true
        if (!new.detectorDesiredEnabled && old.detectorDesiredEnabled) reduces = true
        return when {
            reduces -> ChangeKind.REDUCTION
            expands -> ChangeKind.EXPANSION
            else -> ChangeKind.NONE
        }
    }
}

sealed interface ProposalResult {
    data class Applied(val policy: Policy) : ProposalResult
    data class Scheduled(val effectiveAtMs: Long) : ProposalResult
    data class Rejected(val reason: String) : ProposalResult
}

/** Redução agendada: a carência conta como uma sessão (ver [Countdown]), não pelo relógio do sistema. */
data class PendingPolicy(val policy: Policy, val anchor: Anchor, val effectiveAtWallMs: Long)

/**
 * Política efetiva com carência universal de 48 h para reduções.
 * - Expansões são imediatas; se houver redução pendente em outro eixo, a expansão é aplicada
 *   imediatamente em [current] e propagada ao alvo pendente sem liberar nem cancelar
 *   indevidamente a redução em andamento no eixo não expandido.
 * - Solicitação repetida da mesma redução é idempotente (não reinicia nem encurta o prazo).
 * - Redução diferente/mais profunda reinicia um novo prazo completo de 48 h.
 * - Cancelamento explícito de redução pendente ([cancelPending]) é imediato.
 * - Sessões ativas guardam a própria versão e escopo, portanto nada aqui as encerra ou reduz.
 */
class PolicyStore(initial: Policy, pending: PendingPolicy? = null) {
    init {
        require(initial.testPackage == null && pending?.policy?.testPackage == null) { "test policies are not stored" }
    }

    var current: Policy = initial
        private set
    var pending: PendingPolicy? = pending
        private set

    fun propose(new: Policy, now: Now, confirmedDatingPermanent: Boolean = false): ProposalResult {
        promote(now)
        if (new.testPackage != null) return ProposalResult.Rejected("test policies are not stored")
        if (new.version <= current.version) return ProposalResult.Rejected("version must increase")
        if (new.datingAlwaysBlocked && !current.datingAlwaysBlocked && !confirmedDatingPermanent) {
            return ProposalResult.Rejected("permanent dating block requires explicit confirmation")
        }
        return when (PolicyDiff.classify(current, new)) {
            ChangeKind.NONE -> {
                current = new
                ProposalResult.Applied(new)
            }
            ChangeKind.EXPANSION -> {
                val prev = current
                current = new
                pending = mergeExpansionIntoPending(prev, new, pending)
                ProposalResult.Applied(new)
            }
            ChangeKind.REDUCTION -> {
                val existing = pending
                if (existing != null && existing.policy.sameEffectiveSettings(new)) {
                    // Idempotência: preserva o Anchor original sem reiniciar nem encurtar a carência.
                    ProposalResult.Scheduled(existing.effectiveAtWallMs)
                } else {
                    val at = (now.trustedWallMs ?: now.wallMs) + PolicyLimits.REDUCTION_GRACE_MS
                    pending = PendingPolicy(new, Countdown.start(now, PolicyLimits.REDUCTION_GRACE_MS), at)
                    ProposalResult.Scheduled(at)
                }
            }
        }
    }

    /** Cancela imediatamente qualquer redução pendente, mantendo a proteção atual. */
    fun cancelPending(): Boolean {
        if (pending == null) return false
        pending = null
        return true
    }

    /** Reancora a carência e aplica a redução pendente se ela terminou. Chamar no boot e periodicamente. */
    fun promote(now: Now): Policy {
        val p = pending ?: return current
        if (Countdown.remaining(p.anchor, now) <= 0) {
            current = p.policy
            pending = null
        } else {
            pending = p.copy(anchor = Countdown.reanchor(p.anchor, now))
        }
        return current
    }

    fun graceRemainingMs(now: Now): Long? = pending?.let { Countdown.remaining(it.anchor, now) }

    private fun mergeExpansionIntoPending(old: Policy, expanded: Policy, p: PendingPolicy?): PendingPolicy? {
        if (p == null) return null
        val merged = p.policy.copy(
            version = maxOf(p.policy.version, expanded.version + 1),
            sessionDurationMs = if (expanded.sessionDurationMs > old.sessionDurationMs) expanded.sessionDurationMs else p.policy.sessionDurationMs,
            sessionScope = if ((expanded.sessionScope - old.sessionScope).isNotEmpty()) p.policy.sessionScope + (expanded.sessionScope - old.sessionScope) else p.policy.sessionScope,
            datingAlwaysBlocked = if (expanded.datingAlwaysBlocked && !old.datingAlwaysBlocked) true else p.policy.datingAlwaysBlocked,
            detectorDesiredEnabled = if (expanded.detectorDesiredEnabled && !old.detectorDesiredEnabled) true else p.policy.detectorDesiredEnabled,
        )
        return if (PolicyDiff.classify(expanded, merged) == ChangeKind.REDUCTION) p.copy(policy = merged) else null
    }
}

/**
 * Fluxo voluntário legítimo de desativação/manutenção do agente com carência de 48 h (funciona
 * localmente, inclusive sem custodiante configurado ou após recuperação de estado).
 */
enum class AgentMode { ACTIVE, DEACTIVATED_BY_GRACE }

enum class UninstallStage { PROTECTED, READY_TO_CLEAN, CLEANING, UNINSTALL_UNLOCKED }

data class PendingDeactivation(val anchor: Anchor, val effectiveAtWallMs: Long)

/**
 * Etapa posterior à carência. [confirmed] falso: janela para confirmar; ao fim dela o pedido caduca.
 * Verdadeiro: confirmado, aguardando a sessão que corria na confirmação; [anchor] é o teto dessa espera.
 */
data class DeactivationConfirmation(val anchor: Anchor, val confirmed: Boolean)

data class AgentLifecycle(
    val mode: AgentMode = AgentMode.ACTIVE,
    val pendingDeactivation: PendingDeactivation? = null,
    val confirmation: DeactivationConfirmation? = null,
    /** B14: autorização antecipada concedida pela autoridade A07 (`uninstall_agent`). */
    val a07UninstallAuthorized: Boolean = false,
    /** B14: janela temporária (15 min) em que o DeviceAdmin foi liberado após limpeza verificada. */
    val uninstallUnlockedUntilWallMs: Long? = null,
) {
    fun isUninstallAuthorized(): Boolean = mode == AgentMode.DEACTIVATED_BY_GRACE || a07UninstallAuthorized

    fun stage(nowWallMs: Long): UninstallStage = when {
        uninstallUnlockedUntilWallMs != null && nowWallMs < uninstallUnlockedUntilWallMs -> UninstallStage.UNINSTALL_UNLOCKED
        isUninstallAuthorized() -> UninstallStage.READY_TO_CLEAN
        else -> UninstallStage.PROTECTED
    }

    fun requestDeactivation(now: Now): AgentLifecycle {
        if (mode == AgentMode.DEACTIVATED_BY_GRACE || pendingDeactivation != null || confirmation != null) return this
        val at = (now.trustedWallMs ?: now.wallMs) + PolicyLimits.REDUCTION_GRACE_MS
        return copy(pendingDeactivation = PendingDeactivation(Countdown.start(now, PolicyLimits.REDUCTION_GRACE_MS), at))
    }

    /**
     * Confirma um pedido cuja carência venceu. Com sessão em curso, vale ao fim dela; a espera é fixada
     * uma única vez, limitada a [CONFIRM_WINDOW_MS]: sessões posteriores não a prolongam.
     */
    fun confirmDeactivation(now: Now, sessionRemainingMs: Long): AgentLifecycle {
        val cur = promote(now, sessionRemainingMs > 0)
        val c = cur.confirmation ?: return cur
        return when {
            c.confirmed -> cur
            sessionRemainingMs <= 0 -> cur.deactivated()
            else -> cur.copy(
                confirmation = DeactivationConfirmation(Countdown.start(now, minOf(sessionRemainingMs, CONFIRM_WINDOW_MS)), confirmed = true),
            )
        }
    }

    private fun deactivated() = copy(mode = AgentMode.DEACTIVATED_BY_GRACE, pendingDeactivation = null, confirmation = null)

    fun authorizeA07Uninstall(): AgentLifecycle = copy(a07UninstallAuthorized = true)

    fun markUninstallUnlocked(nowWallMs: Long, windowMs: Long = UNINSTALL_WINDOW_MS): AgentLifecycle =
        copy(uninstallUnlockedUntilWallMs = nowWallMs + windowMs)

    fun cancelOrReactivate(): AgentLifecycle = AgentLifecycle()

    /** Avança prazos. A carência vencida só abre a confirmação; nunca desativa por si. */
    fun promote(now: Now, sessionActive: Boolean): AgentLifecycle {
        val clearedWindow = if (uninstallUnlockedUntilWallMs != null && now.wallMs >= uninstallUnlockedUntilWallMs) {
            copy(uninstallUnlockedUntilWallMs = null)
        } else {
            this
        }
        clearedWindow.confirmation?.let { return clearedWindow.promoteConfirmation(it, now, sessionActive) }
        val p = clearedWindow.pendingDeactivation ?: return clearedWindow
        return if (Countdown.remaining(p.anchor, now) <= 0) {
            clearedWindow.copy(
                pendingDeactivation = null,
                confirmation = DeactivationConfirmation(Countdown.start(now, CONFIRM_WINDOW_MS), confirmed = false),
            )
        } else {
            clearedWindow.copy(pendingDeactivation = p.copy(anchor = Countdown.reanchor(p.anchor, now)))
        }
    }

    private fun promoteConfirmation(c: DeactivationConfirmation, now: Now, sessionActive: Boolean): AgentLifecycle {
        val expired = Countdown.remaining(c.anchor, now) <= 0
        return when {
            c.confirmed && (expired || !sessionActive) -> deactivated()
            expired -> copy(confirmation = null)
            else -> copy(confirmation = c.copy(anchor = Countdown.reanchor(c.anchor, now)))
        }
    }

    fun graceRemainingMs(now: Now): Long? = pendingDeactivation?.let { Countdown.remaining(it.anchor, now) }

    fun confirmationRemainingMs(now: Now): Long? = confirmation?.let { Countdown.remaining(it.anchor, now) }

    companion object {
        const val CONFIRM_WINDOW_MS: Long = 24 * PolicyLimits.HOUR_MS
        const val UNINSTALL_WINDOW_MS: Long = 15 * 60_000L
    }
}

/**
 * B14 — Portão determinístico de limpeza ordenada. Só autoriza liberar a proteção administrativa
 * quando há autorização válida (48 h vencidas ou concessão A07) E observação real comprova zero
 * resíduos próprios (suspensões, placeholders e regras web).
 */
object UninstallGate {
    fun canUnlock(authorized: Boolean, ownedSuspensions: Int, ownedPlaceholders: Int, webRules: Int): Boolean =
        authorized && ownedSuspensions == 0 && ownedPlaceholders == 0 && webRules == 0
}
