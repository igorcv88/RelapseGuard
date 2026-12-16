package io.github.igorcv88.relapseguard.core

/** Alvo de suspensão: usuário/perfil Android + pacote. Cobertura do usuário 0 não prova a de outros. */
data class PackageTarget(val userId: Int, val packageName: String)

/**
 * Registro das alterações feitas pelo RelapseGuard. Na restauração, só o que está aqui é revertido:
 * suspensões preexistentes (de outro administrador ou do próprio usuário) permanecem.
 */
data class OwnershipLedger(val owned: Set<PackageTarget> = emptySet()) {
    data class Plan(val toSuspend: Set<PackageTarget>, val alreadySuspendedByOthers: Set<PackageTarget>)

    fun planApply(targets: Set<PackageTarget>, currentlySuspended: Set<PackageTarget>): Plan {
        val foreign = (targets intersect currentlySuspended) - owned
        // Alvos próprios que voltaram a ficar ativos (ex.: após atualização) são suspensos de novo.
        return Plan(toSuspend = targets - currentlySuspended, alreadySuspendedByOthers = foreign)
    }

    /** Registrar somente após o enforcer confirmar a suspensão. */
    fun recordSuspended(confirmed: Set<PackageTarget>) = copy(owned = owned + confirmed)

    fun planRestore(): Set<PackageTarget> = owned

    fun recordRestored(confirmed: Set<PackageTarget>) = copy(owned = owned - confirmed)
}

enum class Capability { EXECUTION, DOWNLOAD, INSTALL, WEB, LAN }

enum class CoverageStatus { APPLIED, PENDING, FAILED, OFFLINE, DEGRADED, NOT_SUPPORTED }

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
