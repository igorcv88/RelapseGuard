package io.github.igorcv88.relapseguard.core

/** Alvo de suspensão: usuário/perfil Android + pacote. Cobertura do usuário 0 não prova a de outros. */
data class PackageTarget(val userId: Int, val packageName: String) {
    init {
        require(userId >= 0) { "invalid user" }
        require(PACKAGE.matches(packageName)) { "invalid package" }
    }

    companion object {
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    }
}

/**
 * Registro das alterações feitas pelo RelapseGuard, com intenção gravada antes da ação.
 * Sequência: [beginSuspend]/[beginRestore] -> persistir -> executar -> observar -> [resolve] -> persistir.
 * Se o processo morrer no meio, [resolve] com o estado observado no próximo início fecha a janela:
 * - intenção de suspender + alvo suspenso: é nosso (o alvo foi verificado livre antes da intenção);
 * - intenção de suspender + alvo livre: a ação não ocorreu; descarta;
 * - intenção de restaurar + alvo livre: concluída; deixa de ser nosso;
 * - intenção de restaurar + alvo suspenso: falhou; continua nosso.
 * Suspensões preexistentes nunca entram no ledger, portanto nunca são revertidas.
 */
data class OwnershipLedger(
    val owned: Set<PackageTarget> = emptySet(),
    val pendingSuspend: Set<PackageTarget> = emptySet(),
    val pendingRestore: Set<PackageTarget> = emptySet(),
) {
    val hasPending: Boolean get() = pendingSuspend.isNotEmpty() || pendingRestore.isNotEmpty()

    /** Tudo cujo estado real precisa ser observado para reconciliar. */
    val tracked: Set<PackageTarget> get() = owned + pendingSuspend + pendingRestore

    fun beginSuspend(t: Set<PackageTarget>) = copy(pendingSuspend = pendingSuspend + t)

    fun beginRestore(t: Set<PackageTarget>) = copy(pendingRestore = pendingRestore + (t intersect owned))

    /** [suspended]: alvos observados suspensos; [observed]: alvos cujo estado foi lido com sucesso. */
    fun resolve(suspended: Set<PackageTarget>, observed: Set<PackageTarget>): OwnershipLedger {
        val sDone = pendingSuspend intersect observed
        val rDone = pendingRestore intersect observed
        return OwnershipLedger(
            owned = owned + (sDone intersect suspended) - (rDone - suspended),
            pendingSuspend = pendingSuspend - sDone,
            pendingRestore = pendingRestore - rDone,
        )
    }
}

/** Pacotes nunca suspensos, mesmo se pedidos: serviços preservados e ferramentas de recuperação. */
object NeverSuspend {
    val PACKAGES: Set<String> = CatalogValidator.PROTECTED_PACKAGES + setOf(
        "com.android.systemui", "com.android.shell", "com.google.android.dialer", "com.samsung.android.dialer",
        "com.android.server.telecom", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "me.weishu.kernelsu", "com.rifsxd.ksunext", "org.lsposed.manager",
        "com.termux", "io.github.muntashirakon.AppManager", "io.github.muntashirakon.AppManager.debug",
        "com.android.vending", "com.sec.android.app.launcher", "com.google.android.apps.nexuslauncher",
    )

    fun allows(pkg: String, ownPackage: String) = pkg != ownPackage && pkg !in PACKAGES
}

/** Plano de reconciliação entre o estado desejado e o observado. Puro e determinístico. */
data class ReconcilePlan(
    val toSuspend: Set<PackageTarget>,
    val toRestore: Set<PackageTarget>,
    /** Desejados mas já suspensos por terceiros: não são tocados nem passam a ser nossos. */
    val foreign: Set<PackageTarget>,
    /** Desejados recusados pela proteção de serviços essenciais. */
    val refused: Set<PackageTarget>,
    /** Nossos, não desejados e já livres (liberados por terceiros): só saem do ledger. */
    val stale: Set<PackageTarget>,
)

object ReconcilePlanner {
    fun plan(desired: Set<PackageTarget>, suspended: Set<PackageTarget>, ledger: OwnershipLedger, ownPackage: String): ReconcilePlan {
        val refused = desired.filterNot { NeverSuspend.allows(it.packageName, ownPackage) }.toSet()
        val wanted = desired - refused
        return ReconcilePlan(
            // Alvos próprios reativados por terceiros (watchdog) ou atualização são suspensos de novo.
            toSuspend = wanted - suspended,
            toRestore = (ledger.owned - wanted) intersect suspended,
            foreign = (wanted intersect suspended) - ledger.owned,
            refused = refused,
            stale = (ledger.owned - wanted) - suspended,
        )
    }
}

enum class Capability { EXECUTION, DOWNLOAD, INSTALL, WEB, LAN }

enum class CoverageStatus { IDLE, APPLIED, PENDING, FAILED, OFFLINE, DEGRADED, NOT_SUPPORTED, NO_TARGETS }

/** Resultado de prevenção de instalação. Só o veto antes do commit conta como APPLIED. */
enum class InstallOutcome { DOWNLOAD_PREVENTED, INSTALL_DENIED, POST_INSTALL_SUSPENDED, NOT_OBSERVED }

data class CoverageReport(val byCapability: Map<Capability, CoverageStatus>) {
    /** Cobertura completa só se todas as capacidades foram confirmadas. Nunca presumida. */
    val complete: Boolean
        get() = Capability.entries.all { byCapability[it] == CoverageStatus.APPLIED }

    fun with(cap: Capability, status: CoverageStatus) = copy(byCapability = byCapability + (cap to status))

    companion object {
        fun unknown() = CoverageReport(Capability.entries.associateWith { CoverageStatus.PENDING })

        fun installStatus(outcome: InstallOutcome): CoverageStatus = when (outcome) {
            InstallOutcome.DOWNLOAD_PREVENTED, InstallOutcome.INSTALL_DENIED -> CoverageStatus.APPLIED
            InstallOutcome.POST_INSTALL_SUSPENDED -> CoverageStatus.DEGRADED
            InstallOutcome.NOT_OBSERVED -> CoverageStatus.NOT_SUPPORTED
        }
    }
}

/** Parsers da saída do Package Manager (`cmd package`, `dumpsys package`) usados pelo enforcer. */
object PmOutput {
    private val USER = Regex("UserInfo\\{(\\d+):")
    private val VERSION_NAME = Regex("^\\s+versionName=(\\S*)")
    private val USER_STATE = Regex("^\\s+User (\\d+):.*\\binstalled=(true|false)\\b.*\\bsuspended=(true|false)\\b")

    /** `cmd package list users` / `pm list users`. Só ids; nomes são descartados. */
    fun userIds(text: String): Set<Int> = USER.findAll(text).map { it.groupValues[1].toInt() }.toSet()

    /** `cmd package list packages --user N`: correspondência exata de package ID. */
    fun packages(text: String): Set<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("package:") }
        .map { it.removePrefix("package:").substringBefore(' ').substringBefore('=') }
        .filter { PackageTarget.PACKAGE.matches(it) }
        .toSet()

    data class UserState(val installed: Boolean, val suspended: Boolean)

    /** Primeiro `versionName=` do dumpsys (bloco do pacote instalado). */
    fun versionName(text: String): String? = text.lineSequence().firstNotNullOfOrNull { VERSION_NAME.find(it)?.groupValues?.get(1) }

    /**
     * Linhas `User N:` de `dumpsys package <pkg>`. O dumpsys pode repetir o bloco por usuário
     * (ex.: pacote de sistema atualizado); vale a primeira ocorrência de cada usuário.
     */
    fun userStates(text: String): Map<Int, UserState> {
        val out = LinkedHashMap<Int, UserState>()
        for (line in text.lineSequence()) {
            val m = USER_STATE.find(line) ?: continue
            out.putIfAbsent(m.groupValues[1].toInt(), UserState(m.groupValues[2] == "true", m.groupValues[3] == "true"))
        }
        return out
    }
}
