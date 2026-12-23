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
    /** [ProfileKeyCheck] da chave que gerou [digest]; null quando ainda não comprovado (cadastro antigo). */
    val keyCheck: String? = null,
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

/** Verificador público da chave de perfis: resumo de uma constante que nunca é nome de usuário válido. */
object ProfileKeyCheck {
    private const val INPUT = "#profile-key-check-v1"

    fun of(digest: ProfileDigest): String = digest.of(INPUT)
}

/** Capacidade comprovada de reconhecer os perfis reais cadastrados com a chave em uso. */
enum class ProfileRecognition { NO_PROFILES, VERIFIED, UNVERIFIED, REENROLL }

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
        val check = ProfileKeyCheck.of(digest)
        match(n, digest)?.let { known ->
            if (known.keyCheck == check) return this to ProfileChange.Rejected("perfil já cadastrado")
            return confirm(known.id, check) to ProfileChange.Rejected("perfil já cadastrado; reconhecimento confirmado")
        }
        if (profiles.size >= MAX_PROFILES) return this to ProfileChange.Rejected("limite de perfis")
        val p = KnownProfile(id, digest.of(n), ProfileNormalizer.mask(n), now.wallMs, test, check)
        return copy(profiles = profiles + p) to ProfileChange.Added(p)
    }

    /** Registra que o perfil acabou de ser reconhecido com a chave cujo verificador é [check]. */
    fun confirm(profileId: String, check: String) =
        copy(profiles = profiles.map { if (it.id == profileId) it.copy(keyCheck = check) else it })

    /** [check]: verificador da chave em uso, ou null se ela não pôde ser lida. */
    fun recognition(check: String?): ProfileRecognition {
        val real = profiles.filterNot { it.test }
        return when {
            real.isEmpty() -> ProfileRecognition.NO_PROFILES
            check == null -> ProfileRecognition.UNVERIFIED
            real.any { it.keyCheck != null && it.keyCheck != check } -> ProfileRecognition.REENROLL
            real.any { it.keyCheck == null } -> ProfileRecognition.UNVERIFIED
            else -> ProfileRecognition.VERIFIED
        }
    }

    /**
     * Decide se a chave derivada do cofre deve substituir a do aparelho. Vence a que comprovadamente
     * gerou mais perfis; em empate, [preferExisting]. Sem perfis, usa a derivada, que sobrevive à reinstalação.
     */
    fun shouldImportDerivedKey(existingCheck: String?, derivedCheck: String, preferExisting: Boolean): Boolean {
        if (existingCheck == null) return true
        if (existingCheck == derivedCheck) return false
        if (profiles.isEmpty()) return true
        val existing = profiles.count { it.keyCheck == existingCheck }
        val derived = profiles.count { it.keyCheck == derivedCheck }
        return if (existing == derived) !preferExisting else derived > existing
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

    /** Cancela imediatamente uma remoção pendente (preserva a proteção). */
    fun cancelRemoval(profileId: String): Pair<ProfileRegistry, Boolean> {
        val rest = pendingRemovals.filterNot { it.profileId == profileId }
        return if (rest.size == pendingRemovals.size) this to false else copy(pendingRemovals = rest) to true
    }

    fun nextGraceRemainingMs(now: Now): Long? =
        pendingRemovals.mapNotNull { Countdown.remaining(it.anchor, now).takeIf { ms -> ms > 0 } }.minOrNull()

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

/**
 * Extração determinística de candidatos a usuário a partir de rótulos curtos de tela.
 * Regra anti-ambiguidade: nomes de exibição compostos separados por espaço simples (ex.: "Ana Silva")
 * NÃO são divididos em palavras para virar handles — posição na tela e nome de exibição isolados
 * não provam identidade de perfil. Aceitam-se:
 *  (a) o rótulo inteiro trimado quando normaliza diretamente como handle único sem espaços;
 *  (b) segmentos separados por delimitadores estruturais (`\n`, `•`, `·`, `\t`) cujo conteúdo
 *      trimado seja um handle único sem espaços;
 *  (c) tokens explicitamente prefixados por `@` (ex.: `@usuario_alvo`).
 */
object CandidateExtractor {
    private const val MAX_LABEL = 64
    private val AT_HANDLE = Regex("(?<![A-Za-z0-9._])@([A-Za-z0-9._]{1,30})")

    fun fromLabels(labels: List<String>): Set<String> = labels.asSequence()
        .filter { it.length in 1..MAX_LABEL }
        .flatMap { l ->
            val trimmed = l.trim()
            val direct = if (' ' !in trimmed) sequenceOf(trimmed) else emptySequence()
            val structural = l.split('\n', '•', '·', '\t').asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && ' ' !in it }
            val explicitAt = AT_HANDLE.findAll(l).map { it.groupValues[1] }
            direct + structural + explicitAt
        }
        .mapNotNull { ProfileNormalizer.normalize(it) }
        .take(32)
        .toSet()
}

/**
 * Classificação estrutural de superfície do Instagram (C03/C04/C05).
 * Opera exclusivamente sobre metadados estruturais sanitizados da janela ativa (sem texto livre).
 * Invariantes obrigatórias:
 * - Posição na tela e nome de exibição, isoladamente, não provam identidade de perfil (`UNKNOWN`).
 * - Janela modal (`isModalWindow`) só é classificada como `MANAGEMENT_MENU` quando houver
 *   evidência concreta de ações de gerenciamento/moderação (ex.: excluir/bloquear/silenciar/denunciar),
 *   nunca suprimindo indiscriminadamente qualquer diálogo ou overlay modal.
 * - `THREAD_HEADER` (abertura de conversa) e `DM_COMPOSER` (foco/interação no compositor) são
 *   superfícies distintas para comprovação independente nos testes.
 */
enum class InstagramSurface {
    MANAGEMENT_MENU,
    FEED_OR_STORIES,
    INBOX_LIST,
    SEARCH_INPUT,
    PROFILE_HEADER,
    THREAD_HEADER,
    DM_COMPOSER,
    UNKNOWN,
}

enum class EventHint { WINDOW_OR_CONTENT, TEXT_CHANGED, FOCUSED }

data class ScreenSnapshot(
    val isModalWindow: Boolean = false,
    val managementActionCount: Int = 0,
    val hasManagementMenuId: Boolean = false,
    val hasFeedOrStoriesShell: Boolean = false,
    val hasInboxListShell: Boolean = false,
    val hasSearchInputCue: Boolean = false,
    val hasComposerCue: Boolean = false,
    val hasCommentOrCaptionCue: Boolean = false,
    val hasProfileStructuralCue: Boolean = false,
    val hasThreadStructuralCue: Boolean = false,
    val isLabPackage: Boolean = false,
)

object SurfaceClassifier {
    /** Verbos estáticos de UI para menus de gerenciamento/moderação (PT/EN), nunca conteúdo de usuário. */
    val MANAGEMENT_ACTION_LABELS: Set<String> = setOf(
        "excluir", "apagar", "excluir conversa", "apagar conversa",
        "bloquear", "restringir", "silenciar", "silenciar mensagens", "denunciar",
        "mover para geral", "marcar como não lida",
        "delete", "delete chat", "block", "restrict", "mute", "mute messages", "report",
        "move to general", "mark as unread",
    )

    fun isManagementActionLabel(raw: String): Boolean {
        val n = raw.trim().lowercase()
        if (n.isEmpty() || n.length > 40) return false
        return n in MANAGEMENT_ACTION_LABELS
    }

    fun classify(s: ScreenSnapshot, hint: EventHint): InstagramSurface {
        // Menu de gerenciamento: exige evidência concreta de ações de moderação/gestão,
        // nunca apenas o fato de a janela ser modal.
        val hasManagementEvidence = s.hasManagementMenuId || s.managementActionCount >= 2
        if (hasManagementEvidence && (s.isModalWindow || s.hasInboxListShell || s.hasManagementMenuId)) {
            return InstagramSurface.MANAGEMENT_MENU
        }
        // Comentários/legendas/bio nunca entram em SEARCH_INPUT nem DM_COMPOSER.
        if (s.hasCommentOrCaptionCue && (hint == EventHint.TEXT_CHANGED || hint == EventHint.FOCUSED)) {
            return InstagramSurface.UNKNOWN
        }
        if (hint == EventHint.TEXT_CHANGED && s.hasSearchInputCue) {
            return InstagramSurface.SEARCH_INPUT
        }
        if ((hint == EventHint.FOCUSED || hint == EventHint.TEXT_CHANGED) &&
            s.hasComposerCue && (s.hasThreadStructuralCue || s.isLabPackage)
        ) {
            return InstagramSurface.DM_COMPOSER
        }
        if (s.hasFeedOrStoriesShell && !s.hasProfileStructuralCue && !s.hasThreadStructuralCue) {
            return InstagramSurface.FEED_OR_STORIES
        }
        if (s.hasInboxListShell && !s.hasThreadStructuralCue) {
            return InstagramSurface.INBOX_LIST
        }
        if (s.hasThreadStructuralCue) {
            return InstagramSurface.THREAD_HEADER
        }
        if (s.hasProfileStructuralCue || s.isLabPackage) {
            return InstagramSurface.PROFILE_HEADER
        }
        return InstagramSurface.UNKNOWN
    }

    fun contextKindFor(surface: InstagramSurface): ContextKind? = when (surface) {
        InstagramSurface.SEARCH_INPUT -> ContextKind.SEARCH
        InstagramSurface.PROFILE_HEADER, InstagramSurface.THREAD_HEADER -> ContextKind.HEADER
        InstagramSurface.DM_COMPOSER -> ContextKind.COMPOSE
        InstagramSurface.MANAGEMENT_MENU,
        InstagramSurface.FEED_OR_STORIES,
        InstagramSurface.INBOX_LIST,
        InstagramSurface.UNKNOWN,
        -> null
    }
}

/**
 * Modo experimental isolado ("Teste real do detector — 2 minutos", C3).
 * Compilado apenas quando `BuildConfig.EXPERIMENTAL_E2E_BUILD == true`.
 * Em builds estáveis (`experimentalBuildEnabled = false`), todo estado experimental pré-existente
 * é descartado/desarmado imediatamente para que atualizações de build experimental para estável
 * jamais deixem suspensões ou estados experimentais órfãos.
 */
enum class ExperimentalState { DISARMED, ARMED, RUNNING }

data class ExperimentalMetrics(
    val surface: String? = null,
    val contextKind: String? = null,
    val decisionLatencyMs: Long = -1,
    val protectionStartLatencyMs: Long = -1,
    val effectiveApplyLatencyMs: Long = -1,
    val restoreLatencyMs: Long = -1,
)

data class ExperimentalDetectorTest(
    val state: ExperimentalState = ExperimentalState.DISARMED,
    val targetDigest: String? = null,
    val targetLabel: String? = null,
    val anchor: Anchor? = null,
    val lastMetrics: ExperimentalMetrics? = null,
) {
    sealed interface ArmResult {
        data class Armed(val next: ExperimentalDetectorTest) : ArmResult
        data class Rejected(val reason: String) : ArmResult
    }

    fun isRunning(now: Now, experimentalBuildEnabled: Boolean): Boolean =
        experimentalBuildEnabled && state == ExperimentalState.RUNNING && anchor != null &&
            Countdown.remaining(anchor, now, DURATION_MS) > 0

    fun remainingMs(now: Now, experimentalBuildEnabled: Boolean): Long =
        if (isRunning(now, experimentalBuildEnabled)) Countdown.remaining(anchor!!, now, DURATION_MS) else 0L

    /** Garante limpeza completa em builds estáveis ou ao expirar os 120 s. */
    fun tick(now: Now, experimentalBuildEnabled: Boolean): ExperimentalDetectorTest {
        if (!experimentalBuildEnabled) {
            return if (state == ExperimentalState.DISARMED && targetDigest == null && anchor == null) {
                this
            } else {
                ExperimentalDetectorTest(state = ExperimentalState.DISARMED)
            }
        }
        if (state != ExperimentalState.RUNNING) return this
        val a = anchor ?: return copy(state = ExperimentalState.DISARMED, targetDigest = null, targetLabel = null, anchor = null)
        return if (Countdown.remaining(a, now, DURATION_MS) <= 0) {
            copy(state = ExperimentalState.DISARMED, targetDigest = null, targetLabel = null, anchor = null)
        } else {
            copy(anchor = Countdown.reanchor(a, now, DURATION_MS))
        }
    }

    fun arm(
        rawProfile: String,
        registry: ProfileRegistry,
        digest: ProfileDigest,
        hasActiveRealSession: Boolean,
        experimentalBuildEnabled: Boolean,
    ): ArmResult {
        if (!experimentalBuildEnabled) return ArmResult.Rejected("modo experimental indisponível nesta build")
        if (hasActiveRealSession) return ArmResult.Rejected("indisponível durante sessão real ativa")
        if (state == ExperimentalState.RUNNING) return ArmResult.Rejected("teste experimental já em andamento")
        val normalized = ProfileNormalizer.normalize(rawProfile) ?: return ArmResult.Rejected("nome de usuário inválido")
        val existing = registry.match(normalized, digest)
        if (existing != null && !existing.test) {
            return ArmResult.Rejected("perfil pessoal cadastrado não pode ser usado no teste de 2 min")
        }
        return ArmResult.Armed(
            copy(
                state = ExperimentalState.ARMED,
                targetDigest = digest.of(normalized),
                targetLabel = ProfileNormalizer.mask(normalized),
                anchor = null,
            ),
        )
    }

    fun disarm(): ExperimentalDetectorTest =
        if (state == ExperimentalState.RUNNING) this else copy(state = ExperimentalState.DISARMED, targetDigest = null, targetLabel = null, anchor = null)

    /** Dispara uma única vez (ARMED -> RUNNING 120 s), desarmando imediatamente para evitar redisparo. */
    fun tryTrigger(
        candidates: Set<String>,
        digest: ProfileDigest,
        now: Now,
        experimentalBuildEnabled: Boolean,
    ): ExperimentalDetectorTest? {
        if (!experimentalBuildEnabled || state != ExperimentalState.ARMED || targetDigest == null) return null
        if (candidates.none { digest.of(it) == targetDigest }) return null
        return copy(
            state = ExperimentalState.RUNNING,
            anchor = Countdown.start(now, DURATION_MS),
        )
    }

    companion object {
        const val DURATION_MS: Long = 120_000L
    }
}
