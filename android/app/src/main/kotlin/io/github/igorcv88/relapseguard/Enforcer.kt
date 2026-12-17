package io.github.igorcv88.relapseguard

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.igorcv88.relapseguard.core.Capability
import io.github.igorcv88.relapseguard.core.CatalogCodec
import io.github.igorcv88.relapseguard.core.Category
import io.github.igorcv88.relapseguard.core.CoverageReport
import io.github.igorcv88.relapseguard.core.ContextSignal
import io.github.igorcv88.relapseguard.core.CoverageStatus
import io.github.igorcv88.relapseguard.core.Decision
import io.github.igorcv88.relapseguard.core.EventType
import io.github.igorcv88.relapseguard.core.FlowStatus
import io.github.igorcv88.relapseguard.core.KnownProfile
import io.github.igorcv88.relapseguard.core.NeverSuspend
import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.Placeholder
import io.github.igorcv88.relapseguard.core.PlaceholderIdentity
import io.github.igorcv88.relapseguard.core.PlaceholderIdentityCheck
import io.github.igorcv88.relapseguard.core.PlaceholderPlanner
import io.github.igorcv88.relapseguard.core.Policy
import io.github.igorcv88.relapseguard.core.PolicyStore
import io.github.igorcv88.relapseguard.core.ProfileChange
import io.github.igorcv88.relapseguard.core.ProfileRegistry
import io.github.igorcv88.relapseguard.core.ProposalResult
import io.github.igorcv88.relapseguard.core.ReconcilePlanner
import io.github.igorcv88.relapseguard.core.RiskCode
import io.github.igorcv88.relapseguard.core.RiskEngine
import io.github.igorcv88.relapseguard.core.ServiceCatalog
import io.github.igorcv88.relapseguard.core.SessionEngine
import io.github.igorcv88.relapseguard.core.StartResult
import io.github.igorcv88.relapseguard.core.GrantResult
import io.github.igorcv88.relapseguard.core.Inbound
import io.github.igorcv88.relapseguard.core.RecoveryVerifier
import io.github.igorcv88.relapseguard.core.SyncCore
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
    /** Perfis conhecidos: só rótulos mascarados e ids técnicos. */
    val profiles: List<KnownProfile> = emptyList(),
    val profileRemovals: Map<String, Long> = emptyMap(),
    val detectorEnabled: Boolean = false,
    /** D05/A07: sincronização e custódia (sem dados pessoais). */
    val deviceId: String = "",
    val syncConfigured: Boolean = false,
    val custodianPinned: Boolean = false,
    val custodianChangeRemainingMs: Long? = null,
    val pendingRecovery: List<Pair<String, String>> = emptyList(),
)

/**
 * Orquestra motor de sessão, política, ledger e o helper root. Todas as operações rodam numa
 * única thread, portanto estado e comandos nunca se intercalam. Independe da UI e de IA.
 */
class Enforcer private constructor(private val app: Context) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "rg-enforcer") }
    private val repo = StateRepository(app)
    private val syncStore = SyncStore(app)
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

    /** Cópia do registro para leitura na thread do detector; atualizada a cada gravação. */
    @Volatile private var profiles: ProfileRegistry = ProfileRegistry()
    private var currentTiming: ReconcileTiming? = null
    private val risk = RiskEngine(
        monitored = catalog.enforceablePackages(setOf(Category.INSTAGRAM)) + ContextMonitor.LAB_SOCIAL,
        labPackages = setOf(ContextMonitor.LAB_SOCIAL),
    )

    init {
        worker.execute { profiles = repo.load().profiles }
    }

    /** C04: avaliação síncrona na thread do detector. Determinística e local (C06). */
    @Synchronized
    fun evaluateRisk(signal: ContextSignal): Decision = risk.evaluate(signal, profiles, ProfileKey)

    /** C06: invalida vereditos anteriores ao mudar de contexto/tela no mesmo pacote. */
    @Synchronized
    fun invalidateRiskContext(pkg: String): Int = risk.invalidatePackage(pkg)

    /**
     * C04: gatilho do detector. Perfil real inicia a sessão completa (RISK_TRIGGER/KNOWN_PROFILE);
     * perfil de teste inicia somente o teste curto sobre a fixture social de laboratório.
     */
    fun onRiskTriggerAsync(d: Decision.Trigger, eventElapsed: Long) = worker.execute {
        if (d.test) {
            startTest(ContextMonitor.LAB_SOCIAL, DETECTOR_TEST_MS, null)
        } else {
            mutate { s, now ->
                val (es, r) = engine(s).startLocal(s.engine, now, s.policy, catalog.version, EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE)
                s.copy(engine = es) to if (r is StartResult.Started) "Perfil reconhecido: proteção iniciada" else "Perfil reconhecido durante sessão ativa"
            }
        }
        reconcile("detector")
        DetectorStats.lastTriggerToEnforceMs.set(SystemClock.elapsedRealtime() - eventElapsed)
        flushSync()
        runCatching { StatusFile.write(app, _snapshot.value, "detector", repo.load().ledger.owned.size) }
    }

    /** C02: cadastro. O texto digitado só existe em memória até virar resumo e rótulo mascarado. */
    fun addProfileAsync(raw: String, test: Boolean = false) = worker.execute {
        mutate { s, now ->
            val (reg, change) = s.profiles.add(raw, UUID.randomUUID().toString(), now, ProfileKey, test)
            s.copy(profiles = reg) to when (change) {
                is ProfileChange.Added -> "Perfil cadastrado (${change.profile.label})"
                is ProfileChange.Rejected -> "Recusado: ${change.reason}"
                else -> ""
            }
        }
        reconcile("profiles")
    }

    /** Remoção de perfil real só depois da carência de 48 h; de teste, imediata. */
    fun requestProfileRemovalAsync(id: String) = worker.execute {
        mutate { s, now ->
            val (reg, change) = s.profiles.requestRemoval(id, now)
            s.copy(profiles = reg) to when (change) {
                ProfileChange.Removed -> "Perfil removido"
                is ProfileChange.RemovalScheduled -> "Remoção agendada para depois da carência de 48 h"
                is ProfileChange.Rejected -> "Recusado: ${change.reason}"
                else -> ""
            }
        }
        reconcile("profiles")
    }

    fun clearTestProfilesAsync() = worker.execute {
        mutate { s, _ -> s.copy(profiles = s.profiles.removeTestProfiles()) to "Perfis de teste removidos" }
        reconcile("profiles")
    }

    /** Ativa o serviço de acessibilidade do detector via root, preservando os serviços já ativos. */
    fun enableDetectorAsync() = worker.execute {
        val msg = try {
            if (root.enableAccessibilityService(ContextMonitor.component(app.packageName))) "Detector ativado" else "Lista de acessibilidade com formato inesperado; ative manualmente"
        } catch (e: RootGateway.RootUnavailable) {
            "Root indisponível: ${e.message}"
        }
        publish(message = msg)
        reconcile("detector-enable")
    }

    private fun engine(s: PersistedState) = SessionEngine(s.deviceId, { UUID.randomUUID().toString() })

    // ---------------- D05: sincronização com o coordenador ----------------

    private fun syncCore(s: PersistedState) = SyncCore(s.deviceId, SyncKey.mac())

    /**
     * Configura o transporte. Recusado durante sessão ou restrição ativa: desligar a propagação
     * não é forma de encerrar proteção (modelo de ameaça). A chave é importada no AndroidKeyStore.
     */
    fun configureSyncAsync(cfg: SyncConfig?, keyHex: String?) = worker.execute {
        val s = repo.load()
        val flow = engine(s).status(engine(s).tick(s.engine, clock.now()), clock.now(), s.policy)
        val msg = when {
            flow is FlowStatus.Locked || flow.blocked.isNotEmpty() -> "Alteração da sincronização só fora de sessão ou restrição"
            cfg == null -> {
                SyncClient.get(app).stop(); syncStore.saveConfig(null); SyncKey.delete(); "Sincronização removida"
            }
            !SyncConfig.valid(cfg.host, cfg.port) -> "Endereço ou porta inválidos"
            keyHex != null && keyHex.isNotBlank() && !SyncKey.import(keyHex) -> "Chave inválida (64 dígitos hexadecimais)"
            !SyncKey.present() -> "Informe a chave do dispositivo"
            else -> {
                SyncClient.get(app).stop(); syncStore.saveConfig(cfg); "Sincronização configurada"
            }
        }
        publish(message = msg)
        reconcile("sync-config")
    }

    fun flushSyncAsync() = worker.execute { flushSync() }

    private fun flushSync() {
        if (syncStore.config() == null) return
        val s = repo.load()
        val client = SyncClient.get(app)
        val (sync, out) = syncCore(s).outgoing(s.engine, syncStore.state(), System.currentTimeMillis())
        if (out.isEmpty()) return
        syncStore.save(sync)
        out.forEach { client.publishUp(s.deviceId, it) }
    }

    /** Mensagem do coordenador: estado (só acrescenta sessões), recibo ou concessão do custodiante. */
    fun onSyncMessageAsync(raw: String) = worker.execute {
        if (syncStore.config() == null) return@execute
        val s = repo.load()
        val core = syncCore(s)
        val now = clock.now()
        val (opened, inb) = core.open(syncStore.state(), raw, System.currentTimeMillis())
        when (inb) {
            is Inbound.Invalid -> syncStore.save(opened)
            is Inbound.State -> {
                val (es, sync) = core.applyState(s.engine, opened, inb, engine(s), now, s.policy)
                repo.save(s.copy(engine = es))
                syncStore.save(sync)
                reconcile("remote")
                val cov = _snapshot.value.coverage.byCapability.entries.associate { it.key.name.lowercase() to it.value.name.lowercase() }
                val (sync2, ack) = core.ack(syncStore.state(), inb.seq, cov, System.currentTimeMillis())
                syncStore.save(sync2)
                SyncClient.get(app).publishUp(s.deviceId, ack)
            }
            is Inbound.Receipt -> {
                val (es, sync) = core.applyReceipt(s.engine, opened, inb, engine(s))
                repo.save(s.copy(engine = es))
                syncStore.save(sync)
            }
            is Inbound.Grant -> {
                val (sync, res) = core.applyGrant(opened, inb.grant, System.currentTimeMillis())
                syncStore.save(sync)
                when (res) {
                    is GrantResult.Refused -> publish(message = "Liberação recusada: ${res.reason}")
                    is GrantResult.Apply -> applyRecovery(res.action)
                }
                reconcile("recovery")
            }
        }
    }

    /** A07: pede ao custodiante uma ação de recuperação; nada muda até a concessão verificada aqui. */
    fun requestRecoveryAsync(action: String) = worker.execute {
        val s = repo.load()
        val msg = when {
            action !in RecoveryVerifier.ACTIONS -> "Ação desconhecida"
            syncStore.config() == null -> "Sem coordenador configurado; use a carência de 48 h"
            syncStore.state().custodian == null -> "Nenhuma pessoa de confiança fixada; use a carência de 48 h"
            else -> {
                val r = syncCore(s).requestRecovery(syncStore.state(), action, "req-" + UUID.randomUUID(), System.currentTimeMillis())
                if (r == null) {
                    "Pedido inválido"
                } else {
                    syncStore.save(r.first)
                    if (SyncClient.get(app).publishUp(s.deviceId, r.second)) "Pedido enviado à pessoa de confiança" else "Sem conexão: pedido não enviado"
                }
            }
        }
        publish(message = msg)
        reconcile("recovery-request")
    }

    private fun applyRecovery(action: String) {
        val s = repo.load()
        val endAll = s.copy(
            engine = s.engine.copy(sessions = emptyList(), outbox = emptyList()), // seenEvents mantidos: estado remoto não reativa
            testTargets = emptyMap(), testDomains = emptyMap(),
        )
        val noPermanent = { p: PersistedState -> p.copy(policy = p.policy.copy(version = p.policy.version + 1, datingAlwaysBlocked = false), pendingPolicy = null) }
        val (next, msg) = when (action) {
            "end_sessions" -> endAll to "Sessões encerradas pela pessoa de confiança"
            "cancel_permanent" -> noPermanent(s) to "Bloqueio permanente cancelado pela pessoa de confiança"
            "reduce_policy_now" -> (s.pendingPolicy?.let { s.copy(policy = it.policy, pendingPolicy = null) } ?: s) to "Política reduzida sem carência"
            "disable_detector" -> s.also { runCatching { root.disableAccessibilityService(ContextMonitor.component(app.packageName)) } } to "Detector desativado"
            "uninstall_agent" -> noPermanent(endAll) to "Desinstalação liberada: restrições removidas; o app pode ser desinstalado"
            "change_custodian" -> s to "Troca de pessoa de confiança autorizada"
            else -> s to ""
        }
        repo.save(next)
        profiles = next.profiles
        publish(message = msg)
    }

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

    fun reconcileAsync(reason: String, done: (() -> Unit)? = null) {
        val queuedAt = SystemClock.elapsedRealtime()
        worker.execute { reconcileNow(reason, queuedAt, done) }
    }

    private fun reconcileNow(reason: String, queuedAt: Long, done: (() -> Unit)?) {
        try {
            reconcile(reason, queuedAt)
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
        flushSync()
    }

    /** Execução de teste: um app não essencial, fora do catálogo, por poucos minutos. */
    fun startTestAsync(pkg: String, durationMs: Long, domain: String? = null) = worker.execute {
        if (startTest(pkg, durationMs, domain)) reconcile("test")
    }

    private fun startTest(pkg: String, durationMs: Long, domain: String?): Boolean {
        val invalid = when {
            !PackageTarget.PACKAGE.matches(pkg) -> "Package ID inválido"
            !NeverSuspend.allows(pkg, app.packageName) -> "Pacote protegido: não pode ser usado no teste"
            catalog.services.any { s -> s.packages.any { it.id == pkg } } -> "Pacotes do catálogo não são usados no modo de teste"
            domain != null && domain !in WebRules.TEST_DOMAINS -> "Domínio de teste não permitido"
            else -> null
        }
        if (invalid != null) {
            publish(message = invalid)
            return false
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
        return true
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
        profiles = s.profiles
        publish(message = msg)
    }

    private fun publish(message: String? = _snapshot.value.message) {
        _snapshot.value = _snapshot.value.copy(message = message)
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun reconcile(reason: String, queuedAt: Long = SystemClock.elapsedRealtime()) {
        val t0 = SystemClock.elapsedRealtime()
        val timing = ReconcileTiming(reason, queuedAt)
        currentTiming = timing
        val now = clock.now()
        var s = repo.load()
        val eng = engine(s)
        val store = PolicyStore(s.policy, s.pendingPolicy)
        store.promote(now)
        val engineState = eng.tick(s.engine, now)
        val live = engineState.sessions.map { it.event.sessionId }.toSet()
        s = s.copy(engine = engineState, policy = store.current, pendingPolicy = store.pending, profiles = s.profiles.promote(now), testTargets = s.testTargets.filterKeys { it in live }, testDomains = s.testDomains.filterKeys { it in live })
        repo.save(s)
        profiles = s.profiles
        timing.mark("state")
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

        timing.mark("inventory")
        // Placeholders desejados: só IDs verificados do catálogo (nunca candidatos) e o pacote de teste.
        val wantedPh = catalog.enforceablePackages(flow.blocked).filter { NeverSuspend.allows(it, app.packageName) }.toSet() +
            listOfNotNull(testPkg)
        val installedAnywhere = inventory.values.flatten().toSet()
        val candidates = desiredTargets(inventory, flow.blocked, testPkg)
        downloadBlocked = wantedPh
        sweepInstallSessions(wantedPh)
        val obs = observeOrNull(candidates + s.ledger.tracked, wantedPh + s.placeholders + (installedAnywhere intersect wantedPh))
            ?: return failObserve(s, flow, testPkg, now.wallMs, t0, reason)
        timing.mark("observe")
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
        timing.mark("identity")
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
        timing.mark("suspend")

        // B2: placeholder para alvos verificados que não estão instalados de verdade em nenhum perfil.
        val realInstalled = installedAnywhere - phInstalled
        val phPlan = PlaceholderPlanner.plan(wantedPh - unclear, realInstalled - phUnclear, phInstalled, s.placeholders)
        val toRemove = phPlan.toRemove - unclear
        var phFinal = phInstalled
        var phFailed = emptySet<String>()
        if (phPlan.toInstall.isNotEmpty() || toRemove.isNotEmpty()) {
            s = s.copy(placeholders = phPlan.ledgerWithIntent)
            repo.save(s) // intenção persistida antes da ação
            timing.flag("ph_install_count", phPlan.toInstall.size)
            phPlan.toInstall.forEach { pkg ->
                timing.flag("ph_apk_reused", placeholders.isBuilt(pkg))
                val apk = runCatching { placeholders.build(pkg) }.getOrNull()
                timing.mark("ph_build_sign")
                val ok = apk != null && runCatching { root.installPlaceholder(apk, pkg) }.getOrDefault(false)
                timing.mark("ph_install")
                if (!ok) Log.w(TAG, "placeholder install failed")
            }
            // B08: reconfirma identidade (marcador + certificado) no ponto exato da remoção.
            toRemove.forEach { pkg ->
                val okToRemove = PlaceholderIdentityCheck.classify(
                    true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), ourCert,
                ) == PlaceholderIdentity.OURS
                if (okToRemove) runCatching { root.removePlaceholder(pkg, Placeholder.VERSION_NAME) }
            }
            timing.mark("ph_remove")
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
            timing.mark("ph_verify_ledger")
        } else if (s.placeholders != PlaceholderPlanner.resolve(s.placeholders, phFinal, wantedPh)) {
            s = s.copy(placeholders = PlaceholderPlanner.resolve(s.placeholders, phFinal, wantedPh))
            repo.save(s)
        }

        timing.mark("placeholder")
        val web = reconcileWeb(flow, s)
        timing.mark("web")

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
            !active -> CoverageStatus.IDLE
            unclear.isNotEmpty() -> CoverageStatus.DEGRADED
            wanted.isEmpty() -> CoverageStatus.NO_TARGETS
            wanted.all { finalState[it] == true } -> CoverageStatus.APPLIED
            else -> CoverageStatus.FAILED
        }
        val unverified = catalog.services.filter { it.category in flow.blocked }.sumOf { sv -> sv.packages.count { !it.evidence.enforceable } }
        val install = when {
            !active -> CoverageStatus.IDLE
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
                            !active -> CoverageStatus.IDLE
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
                        !active -> CoverageStatus.IDLE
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
        val sync = syncStore.state()
        val configured = syncStore.config() != null
        _snapshot.value = snap.copy(
            lastReconcileLatencyMs = latency, crossUserEvents = WatchdogService.allUsersActive,
            deviceId = s.deviceId, syncConfigured = configured, custodianPinned = sync.custodian != null,
            custodianChangeRemainingMs = sync.candidateAnchor?.let { io.github.igorcv88.relapseguard.core.Countdown.remaining(it, clock.now()) },
            pendingRecovery = sync.pendingRequests.values.map { it.requestId to it.action },
        )
        currentTiming?.let { t ->
            t.mark("finish")
            val j = t.finish()
            ReconcileTiming.last = j
            if (j.getJSONObject("flags").has("ph_install_count")) ReconcileTiming.lastPlaceholder = j
        }
        currentTiming = null
        if (reason == "watchdog") EventStats.reconciled()
        runCatching { StatusFile.write(app, _snapshot.value, reason, s.ledger.owned.size) }.onFailure { Log.w(TAG, "status write failed") }
        Scheduler.schedule(app, flow, pendingWork)
        WatchdogService.sync(app, flow, testPkg, s.placeholders.isNotEmpty(), configured)
        if (configured) SyncClient.get(app).start(s.deviceId) else SyncClient.get(app).stop()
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
        profiles = s.profiles.profiles,
        profileRemovals = s.profiles.pendingRemovals.associate { it.profileId to it.effectiveAtWallMs },
        detectorEnabled = detectorEnabled(),
    )

    private fun detectorEnabled(): Boolean {
        val list = android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val me = ContextMonitor.component(app.packageName)
        val short = me.replace("/${app.packageName}.", "/.")
        return list.split(':').any { it.equals(me, true) || it.equals(short, true) }
    }

    companion object {
        private const val TAG = "RelapseGuard"
        private const val DETECTOR_TEST_MS = 2 * 60_000L

        @Volatile private var instance: Enforcer? = null

        fun get(context: Context): Enforcer = instance ?: synchronized(this) {
            instance ?: Enforcer(context.applicationContext).also { instance = it }
        }
    }
}
