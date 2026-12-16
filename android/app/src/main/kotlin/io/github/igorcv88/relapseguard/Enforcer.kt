package io.github.igorcv88.relapseguard

import android.content.Context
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
import io.github.igorcv88.relapseguard.core.Policy
import io.github.igorcv88.relapseguard.core.PolicyStore
import io.github.igorcv88.relapseguard.core.ProposalResult
import io.github.igorcv88.relapseguard.core.ReconcilePlanner
import io.github.igorcv88.relapseguard.core.RiskCode
import io.github.igorcv88.relapseguard.core.ServiceCatalog
import io.github.igorcv88.relapseguard.core.SessionEngine
import io.github.igorcv88.relapseguard.core.StartResult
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
    private val catalog: ServiceCatalog = app.assets.open("services.json").use { CatalogCodec.decode(it.reader().readText()) }
    private val _snapshot = MutableStateFlow(Snapshot(catalogPending = catalog.pendingVerification()))
    val snapshot: StateFlow<Snapshot> = _snapshot

    private fun engine(s: PersistedState) = SessionEngine(s.deviceId, { UUID.randomUUID().toString() })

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
    fun startTestAsync(pkg: String, durationMs: Long) = worker.execute {
        val invalid = when {
            !PackageTarget.PACKAGE.matches(pkg) -> "Package ID inválido"
            !NeverSuspend.allows(pkg, app.packageName) -> "Pacote protegido: não pode ser usado no teste"
            catalog.services.any { s -> s.packages.any { it.id == pkg } } -> "Pacotes do catálogo não são usados no modo de teste"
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
                s.copy(engine = es, testTargets = s.testTargets + (r.event.sessionId to pkg)) to "Teste iniciado"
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

    private fun mutate(block: (PersistedState, io.github.igorcv88.relapseguard.core.Now) -> Pair<PersistedState, String>) {
        val (s, msg) = block(repo.load(), clock.now())
        repo.save(s)
        publish(message = msg)
    }

    private fun publish(message: String? = _snapshot.value.message) {
        _snapshot.value = _snapshot.value.copy(message = message)
    }

    @Suppress("LongMethod")
    private fun reconcile(reason: String) {
        val now = clock.now()
        var s = repo.load()
        val eng = engine(s)
        val store = PolicyStore(s.policy, s.pendingPolicy)
        store.promote(now)
        val engineState = eng.tick(s.engine, now)
        val live = engineState.sessions.map { it.event.sessionId }.toSet()
        s = s.copy(engine = engineState, policy = store.current, pendingPolicy = store.pending, testTargets = s.testTargets.filterKeys { it in live })
        repo.save(s)
        val flow = eng.status(s.engine, now, s.policy)
        val testPkg = s.testTargets.values.firstOrNull()

        val inventory = try {
            root.inventory()
        } catch (e: RootGateway.RootUnavailable) {
            Log.w(TAG, "reconcile($reason): root unavailable")
            _snapshot.value = baseSnapshot(s, flow, testPkg, now.wallMs).copy(
                root = false,
                coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
                message = "Root indisponível: conceda acesso no KernelSU Manager (${e.message})",
            )
            Scheduler.schedule(app, flow, s.ledger.tracked.isNotEmpty())
            WatchdogService.sync(app, flow, testPkg)
            return
        }

        val desired = desiredTargets(inventory, flow.blocked, testPkg)
        val initial = observeOrNull(desired + s.ledger.tracked) ?: return failObserve(s, flow, testPkg, now.wallMs)
        var ledger = s.ledger.resolve(initial.filterValues { it }.keys, initial.keys)
        val plan = ReconcilePlanner.plan(desired, initial.filterValues { it }.keys, ledger, app.packageName)

        var finalState = initial
        if (plan.toSuspend.isNotEmpty() || plan.toRestore.isNotEmpty() || plan.stale.isNotEmpty()) {
            ledger = ledger.beginSuspend(plan.toSuspend).beginRestore(plan.toRestore + plan.stale)
            repo.save(s.copy(ledger = ledger)) // intenção persistida antes da ação
            runCatching { root.suspend(plan.toSuspend) }.onFailure { Log.w(TAG, "suspend failed") }
            runCatching { root.unsuspend(plan.toRestore) }.onFailure { Log.w(TAG, "unsuspend failed") }
            val after = observeOrNull(plan.toSuspend + plan.toRestore + plan.stale) ?: emptyMap()
            ledger = ledger.resolve(after.filterValues { it }.keys, after.keys)
            finalState = initial + after
        }
        s = s.copy(ledger = ledger)
        repo.save(s)

        val targets = (desired + plan.refused).associateWith { t ->
            when {
                t in plan.refused -> TargetState.REFUSED
                finalState[t] == true && t in ledger.owned -> TargetState.SUSPENDED_BY_US
                finalState[t] == true -> TargetState.SUSPENDED_BY_OTHERS
                else -> TargetState.NOT_SUSPENDED
            }
        }
        val wanted = desired - plan.refused
        val execution = when {
            wanted.isEmpty() -> if (flow is FlowStatus.Locked || flow.blocked.isNotEmpty()) CoverageStatus.APPLIED else CoverageStatus.NOT_SUPPORTED
            wanted.all { finalState[it] == true } -> CoverageStatus.APPLIED
            else -> CoverageStatus.FAILED
        }
        _snapshot.value = baseSnapshot(s, flow, testPkg, now.wallMs).copy(
            root = true,
            coverage = CoverageReport(
                mapOf(
                    Capability.EXECUTION to execution,
                    // Fora do escopo desta rodada: declarado, nunca presumido.
                    Capability.DOWNLOAD to CoverageStatus.NOT_SUPPORTED,
                    Capability.INSTALL to CoverageStatus.NOT_SUPPORTED,
                    Capability.WEB to CoverageStatus.NOT_SUPPORTED,
                    Capability.LAN to CoverageStatus.NOT_SUPPORTED,
                ),
            ),
            targets = targets,
            message = _snapshot.value.message,
        )
        Log.i(TAG, "reconcile($reason): desired=${desired.size} suspend=${plan.toSuspend.size} restore=${plan.toRestore.size}")
        Scheduler.schedule(app, flow, ledger.tracked.isNotEmpty())
        WatchdogService.sync(app, flow, testPkg)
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

    private fun observeOrNull(t: Set<PackageTarget>) = try {
        root.observe(t)
    } catch (_: RootGateway.RootUnavailable) {
        null
    }

    private fun failObserve(s: PersistedState, flow: FlowStatus, testPkg: String?, wall: Long) {
        _snapshot.value = baseSnapshot(s, flow, testPkg, wall).copy(
            root = true,
            coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
            message = "Falha ao ler o estado dos pacotes; nova tentativa agendada",
        )
        Scheduler.schedule(app, flow, true)
        WatchdogService.sync(app, flow, testPkg)
    }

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
