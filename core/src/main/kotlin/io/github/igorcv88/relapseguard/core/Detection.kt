package io.github.igorcv88.relapseguard.core

import java.security.MessageDigest

/**
 * C02 — Perfis conhecidos. O cadastro guarda apenas um resumo (no app: HMAC-SHA256 com chave não
 * exportável do AndroidKeyStore) do nome de usuário normalizado e um rótulo mascarado; o texto original não é persistido nem
 * registrado. Adição é imediata; remoção de perfil real só vale após a carência de 48 h.
 */
object ProfileNormalizer {
    private val USERNAME = Regex("^[a-z0-9._]{1,30}$")

    /** Nome de usuário do Instagram normalizado, ou null quando o texto não pode ser um usuário. */
    fun normalize(raw: String): String? {
        val s = raw.trim().removePrefix("@").trim().lowercase()
        if (!USERNAME.matches(s) || s.startsWith('.') || s.endsWith('.') || ".." in s) return null
        // Só dígitos e pontos não é usuário plausível (horários, contagens).
        if (s.all { it.isDigit() || it == '.' }) return null
        return s
    }

    fun mask(normalized: String): String = normalized.first() + "…" + " (" + normalized.length + ")"
}

data class KnownProfile(
    val id: String,
    val digest: String,
    val label: String,
    val addedWallMs: Long,
    /** Perfil sintético do harness: só casa em pacotes de laboratório e pode ser removido de imediato. */
    val test: Boolean = false,
)

data class PendingRemoval(val profileId: String, val anchor: Anchor, val effectiveAtWallMs: Long)

sealed interface ProfileChange {
    data class Added(val profile: KnownProfile) : ProfileChange
    data class Rejected(val reason: String) : ProfileChange
    data class RemovalScheduled(val effectiveAtWallMs: Long) : ProfileChange
    data object Removed : ProfileChange
}

/** Função de resumo do nome normalizado; no app, HMAC com chave do AndroidKeyStore. */
fun interface ProfileDigest {
    fun of(normalized: String): String
}

data class ProfileRegistry(
    val profiles: List<KnownProfile> = emptyList(),
    val pendingRemovals: List<PendingRemoval> = emptyList(),
) {
    fun match(normalized: String, digest: ProfileDigest): KnownProfile? {
        if (profiles.isEmpty()) return null
        val d = digest.of(normalized)
        return profiles.firstOrNull { it.digest == d }
    }

    fun add(raw: String, id: String, now: Now, digest: ProfileDigest, test: Boolean = false): Pair<ProfileRegistry, ProfileChange> {
        val n = ProfileNormalizer.normalize(raw) ?: return this to ProfileChange.Rejected("nome de usuário inválido")
        if (match(n, digest) != null) return this to ProfileChange.Rejected("perfil já cadastrado")
        if (profiles.size >= MAX_PROFILES) return this to ProfileChange.Rejected("limite de perfis")
        val p = KnownProfile(id, digest.of(n), ProfileNormalizer.mask(n), now.wallMs, test)
        return copy(profiles = profiles + p) to ProfileChange.Added(p)
    }

    /** Reduz a proteção: perfis reais saem só após a carência; perfis de teste saem de imediato. */
    fun requestRemoval(profileId: String, now: Now): Pair<ProfileRegistry, ProfileChange> {
        val p = profiles.firstOrNull { it.id == profileId } ?: return this to ProfileChange.Rejected("perfil inexistente")
        if (p.test) return copy(profiles = profiles - p) to ProfileChange.Removed
        pendingRemovals.firstOrNull { it.profileId == profileId }?.let { return this to ProfileChange.RemovalScheduled(it.effectiveAtWallMs) }
        val at = (now.trustedWallMs ?: now.wallMs) + PolicyLimits.REDUCTION_GRACE_MS
        val r = PendingRemoval(profileId, Countdown.start(now, PolicyLimits.REDUCTION_GRACE_MS), at)
        return copy(pendingRemovals = pendingRemovals + r) to ProfileChange.RemovalScheduled(at)
    }

    fun removeTestProfiles() = copy(profiles = profiles.filterNot { it.test })

    /** Aplica remoções vencidas e reancora as demais. Chamar a cada reconciliação. */
    fun promote(now: Now): ProfileRegistry {
        val (due, waiting) = pendingRemovals.partition { Countdown.remaining(it.anchor, now) <= 0 }
        val gone = due.map { it.profileId }.toSet()
        return copy(
            profiles = profiles.filterNot { it.id in gone },
            pendingRemovals = waiting.map { it.copy(anchor = Countdown.reanchor(it.anchor, now)) },
        )
    }

    companion object {
        const val MAX_PROFILES = 200

        /** Resumo com sal, para testes e ferramentas fora do aparelho. */
        fun saltedSha256(salt: String) = ProfileDigest { n ->
            MessageDigest.getInstance("SHA-256").digest("$salt:$n".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}

/** C03/C04/C05 — Sinal de contexto extraído da tela (sem texto livre: só candidatos a usuário). */
enum class ContextKind {
    /** Nome no cabeçalho da tela: perfil aberto ou conversa. */
    HEADER,
    /** Texto digitado no campo de busca/entrada focado. */
    SEARCH,
    /** Reavaliação determinística do cabeçalho ao focar/compor em conversa (C05, sem ler corpo da mensagem). */
    COMPOSE,
}

data class ContextSignal(
    val packageName: String,
    val kind: ContextKind,
    /** Candidatos já normalizados por [ProfileNormalizer]. */
    val candidates: Set<String>,
    /** Identifica a janela/tela; mudança de janela invalida a deduplicação anterior (C06). */
    val windowKey: String,
    val elapsedMs: Long,
)

sealed interface Decision {
    data object None : Decision
    /** Repetição na mesma janela; [act] = falso para observação (perfil de teste em app real). */
    data class Duplicate(val profileId: String, val act: Boolean = true) : Decision
    data class Trigger(val profileId: String, val kind: ContextKind, val test: Boolean) : Decision

    /**
     * Perfil de TESTE reconhecido num app real monitorado: só observação (validação do detector
     * na versão real do app), nunca ação. Sujeito à mesma deduplicação.
     */
    data class Observed(val profileId: String, val kind: ContextKind) : Decision
}

/**
 * C04/C06 — Motor determinístico, offline, sem IA. Dispara somente com correspondência exata de um
 * perfil cadastrado em cabeçalho (perfil/conversa) ou no texto do campo focado (busca). Palavras
 * isoladas, menções em listas ou textos longos não são considerados. Perfis de teste só casam em
 * pacotes de laboratório e perfis reais nunca casam neles.
 */
class RiskEngine(
    private val monitored: Set<String>,
    private val labPackages: Set<String>,
    private val dedupeMs: Long = 60_000,
) {
    private data class RecentHit(val packageName: String, val windowKey: String, val elapsedMs: Long)

    private val recent = HashMap<String, RecentHit>() // profileId -> último acerto

    fun evaluate(signal: ContextSignal, registry: ProfileRegistry, digest: ProfileDigest): Decision {
        if (signal.packageName !in monitored || signal.candidates.isEmpty()) return Decision.None
        val lab = signal.packageName in labPackages
        val matches = signal.candidates.asSequence().mapNotNull { registry.match(it, digest) }.toList()
        // Real dispara só em app real; teste dispara só no laboratório e, em app real, apenas observa.
        val hit = matches.firstOrNull { it.test == lab } ?: matches.firstOrNull { it.test && !lab } ?: return Decision.None
        val last = recent[hit.id]
        if (last != null && last.windowKey == signal.windowKey && signal.elapsedMs - last.elapsedMs < dedupeMs) {
            return Decision.Duplicate(hit.id, act = !(hit.test && !lab))
        }
        recent[hit.id] = RecentHit(signal.packageName, signal.windowKey, signal.elapsedMs)
        return if (hit.test && !lab) Decision.Observed(hit.id, signal.kind) else Decision.Trigger(hit.id, signal.kind, hit.test)
    }

    /** C06: mudança de contexto/tela invalida vereditos anteriores daquele pacote (apps single-Activity). */
    fun invalidatePackage(packageName: String): Int {
        val before = recent.size
        recent.entries.removeIf { it.value.packageName == packageName }
        return before - recent.size
    }
}

/** Extração determinística de candidatos a usuário a partir de rótulos curtos de tela. */
object CandidateExtractor {
    private const val MAX_LABEL = 64

    /** Um rótulo de cabeçalho vira candidato só se for curto; textos longos (posts, mensagens) são ignorados. */
    fun fromLabels(labels: List<String>): Set<String> = labels.asSequence()
        .filter { it.length in 1..MAX_LABEL }
        .flatMap { l -> sequenceOf(l) + l.split(' ', '•', '·', '\n', '\t').asSequence() }
        .mapNotNull { ProfileNormalizer.normalize(it) }
        .take(32)
        .toSet()
}
