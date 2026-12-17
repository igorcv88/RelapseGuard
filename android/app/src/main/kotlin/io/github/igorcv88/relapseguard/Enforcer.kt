package io.github.igorcv88.relapseguard

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.igorcv88.relapseguard.core.Capability
import io.github.igorcv88.relapseguard.core.CatalogCodec
import io.github.igorcv88.relapseguard.core.Category
import io.github.igorcv88.relapseguard.core.CoverageReport
import io.github.igorcv88.relapseguard.core.CoverageStatus
import io.github.igorcv88.relapseguard.core.EventType
import io.github.igorcv88.relapseguard.core.FlowStatus
import io.github.igorcv88.relapseguard.core.NeverSuspend
import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.Placeholder
import io.github.igorcv88.relapseguard.core.PlaceholderIdentity
import io.github.igorcv88.relapseguard.core.PlaceholderIdentityCheck
import io.github.igorcv88.relapseguard.core.PlaceholderPlanner
import io.github.igorcv88.relapseguard.core.Policy
import io.github.igorcv88.relapseguard.core.PolicyStore
import io.github.igorcv88.relapseguard.core.ProposalResult
import io.github.igorcv88.relapseguard.core.ReconcilePlanner
import io.github.igorcv88.relapseguard.core.RiskCode
import io.github.igorcv88.relapseguard.core.ServiceCatalog
import io.github.igorcv88.relapseguard.core.SessionEngine
import io.github.igorcv88.relapseguard.core.StartResult
import io.github.igorcv88.relapseguard.core.WebRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.Executors

enum class TargetState { SUSPENDED_BY_US, SUSPENDED_BY_OTHERS, NOT_SUSPENDED, REFUSED }

data class Snapshot(
    val flow: FlowStatus? = null,
    val testPackage: String? = null,
    val root: Boolean? = null,
    val coverage: CoverageReport = CoverageReport.unknown(),
    val targets: Map<PackageTarget, TargetState> = emptyMap(),
    val policy: Policy = Policy(version = 1),
    val pendingPolicy: Policy? = null,
    val pendingEffectiveAtMs: Long? = null,
    val lastReconcileWallMs: Long? = null,
    val message: String? = null,
    val catalogPending: Int = 0,
    val placeholders: Set<String> = emptySet(),
    val placeholderFailures: Set<String> = emptySet(),
    val inconclusive: Set<String> = emptySet(),
    val lastReconcileLatencyMs: Long? = null,
    val webDomains: Set<String> = emptySet(),
    val webRulesOk: Boolean? = null,
    val webHits: Long = 0,
    val crossUserEvents: Boolean = false,
)

/**
 * Orquestra motor de sessão, política, ledger e o helper root. Todas as operações rodam numa
 * única thread, portanto estado e comandos nunca se intercalam. Independe da UI e de IA.
 */
class Enforcer private constructor(private val app: Context) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "rg-enforcer") }
    private val repo = StateRepository(app)
    private val clock = DeviceClock(app)
    private val root = RootGateway(app.packageName)
    private val placeholders = PlaceholderFactory(app)
    private var lastWeb: Set<String>? = null
    @Volatile private var downloadBlocked: Set<String> = emptySet()
    private val abandonedSessions = HashSet<Int>()
    private var webCleaned = false
    private val catalog: ServiceCatalog = app.assets.open("services.json").use { CatalogCodec.decode(it.reader().readText()) }
    private val _snapshot = MutableStateFlow(Snapshot(catalogPending = catalog.pendingVerification()))
    val snapshot: StateFlow<Snapshot> = _snapshot

    private fun engine(s: PersistedState) = SessionEngine(s.deviceId, { UUID.randomUUID().toString() })

    /**
     * B2 download: sessão do PackageInstaller criada (por loja ou instalador) para um pacote
     * bloqueado é abandonada via root assim que o nome do pacote é conhecido. Bytes baixados antes
     * da criação da sessão e instaladores que não declaram o pacote não são cobertos.
     */
    fun inspectInstallSessionAsync(sessionId: Int) = worker.execute {
        val blocked = downloadBlocked
        if (blocked.isEmpty() || sessionId in abandonedSessions) return@execute
        val pkg = runCatching { app.packageManager.packageInstaller.getSessionInfo(sessionId)?.appPackageName }.getOrNull() ?: return@execute
        if (pkg !in blocked) return@execute
        abandon(sessionId)
        reconcile("download")
    }

    private fun abandon(sessionId: Int) {
        val ok = runCatching { root.abandonSession(sessionId) }.getOrDefault(false)
        if (ok) {
            abandonedSessions += sessionId
            EventStats.sessionsAbandoned.incrementAndGet()
        } else {
            EventStats.sessionAbandonFailures.incrementAndGet()
        }
    }

    /** Varredura de sessões já existentes (por exemplo, criadas antes do início da restrição). */
    private fun sweepInstallSessions(blocked: Set<String>) {
        if (blocked.isEmpty()) return
        val sessions = runCatching { app.packageManager.packageInstaller.allSessions }.getOrDefault(emptyList())
        sessions.filter { it.appPackageName in blocked && it.sessionId !in abandonedSessions }.forEach { abandon(it.sessionId) }
    }

    fun reconcileAsync(reason: String, done: (() -> Unit)? = null) = worker.execute {
        try {
            reconcile(reason)
        } finally {
            done?.invoke()
        }
    }

    /** Acionamento voluntário. Não há operação inversa na interface. */
    fun startManualAsync() = worker.execute {
        mutate { s, now ->
            val (es, r) = engine(s).startLocal(s.engine, now, s.policy, catalog.version, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
            s.copy(engine = es) to if (r is StartResult.Started) "Proteção iniciada" else "Já existe uma sessão ativa; o prazo não muda"
        }
        reconcile("manual")
    }

    /** Execução de teste: um app não essencial, fora do catálogo, por poucos minutos. */
    fun startTestAsync(pkg: String, durationMs: Long, domain: String? = null) = worker.execute {
        val invalid = when {
            !PackageTarget.PACKAGE.matches(pkg) -> "Package ID inválido"
            !NeverSuspend.allows(pkg, app.packageName) -> "Pacote protegido: não pode ser usado no teste"
            catalog.services.any { s -> s.packages.any { it.id == pkg } } -> "Pacotes do catálogo não são usados no modo de teste"
            domain != null && domain !in WebRules.TEST_DOMAINS -> "Domínio de teste não permitido"
            else -> null
        }
        if (invalid != null) {
            publish(message = invalid)
            return@execute
        }
        mutate { s, now ->
            val test = Policy(version = s.policy.version, sessionDurationMs = durationMs, testPackage = pkg)
            val (es, r) = engine(s).startLocal(s.engine, now, test, catalog.version, EventType.VOLUNTARY, RiskCode.SYNTHETIC_TEST)
            if (r is StartResult.Started) {
                val domains = if (domain != null) s.testDomains + (r.event.sessionId to domain) else s.testDomains
                s.copy(engine = es, testTargets = s.testTargets + (r.event.sessionId to pkg), testDomains = domains) to "Teste iniciado"
            } else {
                s to "Teste indisponível durante uma sessão ativa"
            }
        }
        reconcile("test")
    }

    fun proposePolicyAsync(new: Policy, confirmedDatingPermanent: Boolean) = worker.execute {
        mutate { s, now ->
            val store = PolicyStore(s.policy, s.pendingPolicy)
            val msg = when (val r = store.propose(new, now, confirmedDatingPermanent)) {
                is ProposalResult.Applied -> "Política aplicada"
                is ProposalResult.Scheduled -> "Redução agendada para depois da carência de 48 h"
                is ProposalResult.Rejected -> "Recusado: ${r.reason}"
            }
            s.copy(policy = store.current, pendingPolicy = store.pending) to msg
        }
        reconcile("policy")
    }

    fun allowExactAlarmsAsync() = worker.execute {
        val msg = try {
            root.allowExactAlarms()
            "Alarmes exatos permitidos"
        } catch (e: RootGateway.RootUnavailable) {
            "Root indisponível: ${e.message}"
        }
        publish(message = msg)
        reconcile("exact-alarm")
    }

    fun grantCrossUserEventsAsync() = worker.execute {
        val msg = try {
            root.grantCrossUserEvents()
            "Eventos de todos os perfis habilitados"
        } catch (e: RootGateway.RootUnavailable) {
            "Root indisponível: ${e.message}"
        }
        publish(message = msg)
        WatchdogService.restart(app)
        reconcile("cross-user")
    }

    private fun mutate(block: (PersistedState, io.github.igorcv88.relapseguard.core.Now) -> Pair<PersistedState, String>) {
        val (s, msg) = block(repo.load(), clock.now())
        repo.save(s)
        publish(message = msg)
    }

    private fun publish(message: String? = _snapshot.value.message) {
        _snapshot.value = _snapshot.value.copy(message = message)
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun reconcile(reason: String) {
        val t0 = SystemClock.elapsedRealtime()
        val now = clock.now()
        var s = repo.load()
        val eng = engine(s)
        val store = PolicyStore(s.policy, s.pendingPolicy)
        store.promote(now)
        val engineState = eng.tick(s.engine, now)
        val live = engineState.sessions.map { it.event.sessionId }.toSet()
        s = s.copy(engine = engineState, policy = store.current, pendingPolicy = store.pending, testTargets = s.testTargets.filterKeys { it in live }, testDomains = s.testDomains.filterKeys { it in live })
        repo.save(s)
        val flow = eng.status(s.engine, now, s.policy)
        val testPkg = s.testTargets.values.firstOrNull()

        val inventory = try {
            root.inventory()
        } catch (e: RootGateway.RootUnavailable) {
            Log.w(TAG, "reconcile($reason): root unavailable")
            finish(
                s, flow, testPkg, now.wallMs, t0, reason,
                baseSnapshot(s, flow, testPkg, now.wallMs).copy(
                    root = false,
                    coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
                    message = "Root indisponível: conceda acesso no KernelSU Manager (${e.message})",
                ),
                pendingWork = true,
            )
            return
        }

        // Placeholders desejados: só IDs verificados do catálogo (nunca candidatos) e o pacote de teste.
        val wantedPh = catalog.enforceablePackages(flow.blocked).filter { NeverSuspend.allows(it, app.packageName) }.toSet() +
            listOfNotNull(testPkg)
        val installedAnywhere = inventory.values.flatten().toSet()
        val candidates = desiredTargets(inventory, flow.blocked, testPkg)
        downloadBlocked = wantedPh
        sweepInstallSessions(wantedPh)
        val obs = observeOrNull(candidates + s.ledger.tracked, wantedPh + s.placeholders + (installedAnywhere intersect wantedPh))
            ?: return failObserve(s, flow, testPkg, now.wallMs, t0, reason)
        val ourCert = runCatching { placeholders.ourCertSha256() }.getOrNull()
        val identity = obs.versionNames.filterValues { it == Placeholder.VERSION_NAME }.keys.associateWith { pkg ->
            PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), ourCert)
        }
        // Só é placeholder nosso com marcador + certificado; marcador alheio é tratado como app real.
        val phInstalled = identity.filterValues { it == PlaceholderIdentity.OURS }.keys
        val phUnclear = identity.filterValues { it == PlaceholderIdentity.INCONCLUSIVE }.keys
        // Placeholder nunca é alvo de suspensão; inconclusivos não geram ação nem resolvem o ledger.
        val unclear = obs.inconclusive + phUnclear
        val desired = candidates.filter { it.packageName !in phInstalled && it.packageName !in unclear }.toSet()
        val seen = obs.suspended.keys
        var ledger = s.ledger.resolve(obs.suspended.filterValues { it }.keys, seen)
        val plan = ReconcilePlanner.plan(desired, obs.suspended.filterValues { it }.keys, ledger, app.packageName)
            .let { p -> p.copy(toRestore = p.toRestore intersect seen, stale = p.stale intersect seen) }

        var finalState = obs.suspended
        if (plan.toSuspend.isNotEmpty() || plan.toRestore.isNotEmpty() || plan.stale.isNotEmpty()) {
            ledger = ledger.beginSuspend(plan.toSuspend).beginRestore(plan.toRestore + plan.stale)
            repo.save(s.copy(ledger = ledger)) // intenção persistida antes da ação
            runCatching { root.suspend(plan.toSuspend) }.onFailure { Log.w(TAG, "suspend failed") }
            runCatching { root.unsuspend(plan.toRestore) }.onFailure { Log.w(TAG, "unsuspend failed") }
            val after = observeOrNull(plan.toSuspend + plan.toRestore + plan.stale)?.suspended ?: emptyMap()
            ledger = ledger.resolve(after.filterValues { it }.keys, after.keys)
            finalState = finalState + after
        }
        s = s.copy(ledger = ledger)
        repo.save(s)

        // B2: placeholder para alvos verificados que não estão instalados de verdade em nenhum perfil.
        val realInstalled = installedAnywhere - phInstalled
        val phPlan = PlaceholderPlanner.plan(wantedPh - unclear, realInstalled - phUnclear, phInstalled, s.placeholders)
        val toRemove = phPlan.toRemove - unclear
        var phFinal = phInstalled
        var phFailed = emptySet<String>()
        if (phPlan.toInstall.isNotEmpty() || toRemove.isNotEmpty()) {
            s = s.copy(placeholders = phPlan.ledgerWithIntent)
            repo.save(s) // intenção persistida antes da ação
            phPlan.toInstall.forEach { pkg ->
                val ok = runCatching { root.installPlaceholder(placeholders.build(pkg), pkg) }.getOrDefault(false)
                if (!ok) Log.w(TAG, "placeholder install failed")
            }
            toRemove.forEach { pkg -> runCatching { root.removePlaceholder(pkg, Placeholder.VERSION_NAME) } }
            val again = observeOrNull(emptySet(), phPlan.toInstall + toRemove)
            if (again != null) {
                val nowPh = again.versionNames.filterValues { it == Placeholder.VERSION_NAME }.keys.filter { pkg ->
                    PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), ourCert) ==
                        PlaceholderIdentity.OURS
                }.toSet()
                phFinal = (phFinal - (phPlan.toInstall + toRemove)) + nowPh
                phFailed = phPlan.toInstall - nowPh
            }
            s = s.copy(placeholders = PlaceholderPlanner.resolve(s.placeholders, phFinal, wantedPh))
            repo.save(s)
        } else if (s.placeholders != PlaceholderPlanner.resolve(s.placeholders, phFinal, wantedPh)) {
            s = s.copy(placeholders = PlaceholderPlanner.resolve(s.placeholders, phFinal, wantedPh))
            repo.save(s)
        }

        val web = reconcileWeb(flow, s)

        val targets = (desired + plan.refused).associateWith { t ->
            when {
                t in plan.refused -> TargetState.REFUSED
                finalState[t] == true && t in ledger.owned -> TargetState.SUSPENDED_BY_US
                finalState[t] == true -> TargetState.SUSPENDED_BY_OTHERS
                else -> TargetState.NOT_SUSPENDED
            }
        }
        val wanted = desired - plan.refused
        val active = flow is FlowStatus.Locked || flow.blocked.isNotEmpty()
        val execution = when {
            !active -> CoverageStatus.NOT_SUPPORTED
            unclear.isNotEmpty() -> CoverageStatus.DEGRADED
            wanted.isEmpty() -> CoverageStatus.NO_TARGETS
            wanted.all { finalState[it] == true } -> CoverageStatus.APPLIED
            else -> CoverageStatus.FAILED
        }
        val unverified = catalog.services.filter { it.category in flow.blocked }.sumOf { sv -> sv.packages.count { !it.evidence.enforceable } }
        val install = when {
            !active -> CoverageStatus.NOT_SUPPORTED
            phFailed.isNotEmpty() -> CoverageStatus.FAILED
            unverified > 0 || unclear.isNotEmpty() -> CoverageStatus.DEGRADED
            wantedPh.isEmpty() -> CoverageStatus.NO_TARGETS
            else -> CoverageStatus.APPLIED
        }
        finish(
            s, flow, testPkg, now.wallMs, t0, reason,
            baseSnapshot(s, flow, testPkg, now.wallMs).copy(
                root = true,
                coverage = CoverageReport(
                    mapOf(
                        Capability.EXECUTION to execution,
                        Capability.INSTALL to install,
                        // Download pela loja não é observável; o placeholder só impede a instalação.
                        Capability.DOWNLOAD to when {
                            !active -> CoverageStatus.NOT_SUPPORTED
                            wantedPh.isEmpty() && unverified == 0 -> CoverageStatus.NO_TARGETS
                            // Só depois da criação da sessão: nunca completo.
                            else -> CoverageStatus.DEGRADED
                        },
                        Capability.WEB to web.status,
                        Capability.LAN to CoverageStatus.NOT_SUPPORTED,
                    ),
                ),
                targets = targets,
                placeholders = phFinal,
                placeholderFailures = phFailed,
                inconclusive = unclear,
                webDomains = web.domains,
                webRulesOk = web.ok,
                webHits = web.hits,
                message = _snapshot.value.message,
            ),
            pendingWork = ledger.tracked.isNotEmpty() || s.placeholders.isNotEmpty() || phFailed.isNotEmpty(),
        )
        Log.i(TAG, "reconcile($reason): desired=${desired.size} suspend=${plan.toSuspend.size} restore=${plan.toRestore.size} ph+=${phPlan.toInstall.size} ph-=${toRemove.size}")
    }

    private data class WebResult(val status: CoverageStatus, val domains: Set<String>, val ok: Boolean?, val hits: Long)

    /**
     * B3: regras por nome de host para domínios verificados das categorias bloqueadas e o domínio de
     * teste. Nunca APPLIED: DNS cifrado é coberto pelo SNI, mas QUIC/ECH não; ver [WebRules].
     */
    private fun reconcileWeb(flow: FlowStatus, s: PersistedState): WebResult {
        val active = flow is FlowStatus.Locked || flow.blocked.isNotEmpty()
        val wanted = (catalog.enforceableDomains(flow.blocked) + s.testDomains.values).filter(WebRules::valid).toSet()
        val unverified = catalog.services.filter { it.category in flow.blocked }.sumOf { sv -> sv.domains.count { !it.evidence.enforceable } }
        return try {
            if (wanted.isEmpty()) {
                // Limpa uma vez por processo (regras de um processo anterior) e sempre que havia regras.
                if (lastWeb != null || !webCleaned) root.clearWebRules()
                lastWeb = null
                webCleaned = true
                return WebResult(
                    when {
                        !active -> CoverageStatus.NOT_SUPPORTED
                        unverified > 0 -> CoverageStatus.DEGRADED
                        else -> CoverageStatus.NO_TARGETS
                    },
                    emptySet(), null, 0,
                )
            }
            val rules = WebRules.rules(wanted)
            var st = root.webState()
            val intact = st.ok && RootGateway.FAMILIES.all { st.ruleCounts[it] == rules.size }
            if (lastWeb != wanted || !intact) {
                val applied = root.applyWebRules(rules)
                if (!applied) Log.w(TAG, "web rules failed")
                lastWeb = if (applied) wanted else null
                st = root.webState()
            }
            val ok = st.ok && RootGateway.FAMILIES.all { st.ruleCounts[it] == rules.size }
            WebResult(if (ok) CoverageStatus.DEGRADED else CoverageStatus.FAILED, wanted, ok, st.hits)
        } catch (e: RootGateway.RootUnavailable) {
            Log.w(TAG, "web: ${e.message}")
            WebResult(CoverageStatus.FAILED, wanted, false, 0)
        }
    }

    @Suppress("LongParameterList")
    private fun finish(s: PersistedState, flow: FlowStatus, testPkg: String?, wall: Long, t0: Long, reason: String, snap: Snapshot, pendingWork: Boolean) {
        val latency = SystemClock.elapsedRealtime() - t0
        if (reason == "watchdog") EventStats.reconciled()
        _snapshot.value = snap.copy(lastReconcileLatencyMs = latency, crossUserEvents = WatchdogService.allUsersActive)
        runCatching { StatusFile.write(app, _snapshot.value, reason, s.ledger.owned.size) }.onFailure { Log.w(TAG, "status write failed") }
        Scheduler.schedule(app, flow, pendingWork)
        WatchdogService.sync(app, flow, testPkg, s.placeholders.isNotEmpty())
    }

    /**
     * Alvos por usuário. Pacotes do catálogo só entram quando instalados com o package ID exato
     * (observação local); candidatos não instalados não geram ação.
     */
    private fun desiredTargets(inventory: Map<Int, Set<String>>, blocked: Set<Category>, testPkg: String?): Set<PackageTarget> {
        val wanted = catalog.services.filter { it.category in blocked }.flatMap { s -> s.packages.map { it.id } }.toSet() +
            listOfNotNull(testPkg)
        return inventory.flatMap { (user, pkgs) -> (pkgs intersect wanted).map { PackageTarget(user, it) } }.toSet()
    }

    private fun observeOrNull(t: Set<PackageTarget>, extra: Set<String> = emptySet()) = try {
        root.observe(t, extra)
    } catch (_: RootGateway.RootUnavailable) {
        null
    }

    @Suppress("LongParameterList")
    private fun failObserve(s: PersistedState, flow: FlowStatus, testPkg: String?, wall: Long, t0: Long, reason: String) = finish(
        s, flow, testPkg, wall, t0, reason,
        baseSnapshot(s, flow, testPkg, wall).copy(
            root = true,
            coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
            message = "Falha ao ler o estado dos pacotes; nova tentativa agendada",
        ),
        pendingWork = true,
    )

    private fun baseSnapshot(s: PersistedState, flow: FlowStatus, testPkg: String?, wall: Long) = _snapshot.value.copy(
        flow = flow,
        testPackage = testPkg,
        policy = s.policy,
        pendingPolicy = s.pendingPolicy?.policy,
        pendingEffectiveAtMs = s.pendingPolicy?.effectiveAtWallMs,
        lastReconcileWallMs = wall,
    )

    companion object {
        private const val TAG = "RelapseGuard"

        @Volatile private var instance: Enforcer? = null

        fun get(context: Context): Enforcer = instance ?: synchronized(this) {
            instance ?: Enforcer(context.applicationContext).also { instance = it }
        }
    }
}
