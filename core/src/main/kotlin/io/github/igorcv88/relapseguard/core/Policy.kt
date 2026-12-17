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
) {
    init {
        require(version >= 1) { "policy version must be >= 1" }
        val allowed = if (testPackage != null) PolicyLimits.TEST_SESSION_MS else PolicyLimits.ALLOWED_SESSION_MS
        require(sessionDurationMs in allowed) { "duration not in allowed set" }
        require(Category.INSTAGRAM in sessionScope) { "instagram is always part of a session" }
    }

    /** Categorias bloqueadas fora de sessão. Instagram nunca é bloqueado só pela base. */
    fun baselineBlocked(): Set<Category> = if (datingAlwaysBlocked) setOf(Category.DATING) else emptySet()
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
 * Política efetiva com carência para reduções. Expansões são imediatas e cancelam
 * uma redução pendente (o usuário pediu mais proteção; a redução precisa ser reproposta).
 * Sessões ativas guardam a própria versão e escopo, portanto nada aqui as encerra.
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
            ChangeKind.NONE, ChangeKind.EXPANSION -> {
                current = new
                pending = null
                ProposalResult.Applied(new)
            }
            ChangeKind.REDUCTION -> {
                val at = (now.trustedWallMs ?: now.wallMs) + PolicyLimits.REDUCTION_GRACE_MS
                pending = PendingPolicy(new, Countdown.start(now, PolicyLimits.REDUCTION_GRACE_MS), at)
                ProposalResult.Scheduled(at)
            }
        }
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
}
