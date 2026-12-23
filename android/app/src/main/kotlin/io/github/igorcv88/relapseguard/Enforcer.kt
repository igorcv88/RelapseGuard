package io.github.igorcv88.relapseguard

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.igorcv88.relapseguard.core.AgentMode
import io.github.igorcv88.relapseguard.core.Capability
import io.github.igorcv88.relapseguard.core.CatalogCodec
import io.github.igorcv88.relapseguard.core.Category
import io.github.igorcv88.relapseguard.core.ContextKind
import io.github.igorcv88.relapseguard.core.ContextSignal
import io.github.igorcv88.relapseguard.core.Countdown
import io.github.igorcv88.relapseguard.core.CoverageReport
import io.github.igorcv88.relapseguard.core.CoverageStatus
import io.github.igorcv88.relapseguard.core.Decision
import io.github.igorcv88.relapseguard.core.EventType
import io.github.igorcv88.relapseguard.core.ExperimentalDetectorTest
import io.github.igorcv88.relapseguard.core.ExperimentalMetrics
import io.github.igorcv88.relapseguard.core.ExperimentalState
import io.github.igorcv88.relapseguard.core.FlowStatus
import io.github.igorcv88.relapseguard.core.GrantResult
import io.github.igorcv88.relapseguard.core.Inbound
import io.github.igorcv88.relapseguard.core.InstagramSurface
import io.github.igorcv88.relapseguard.core.KnownProfile
import io.github.igorcv88.relapseguard.core.LateRestore
import io.github.igorcv88.relapseguard.core.NeverSuspend
import io.github.igorcv88.relapseguard.core.Now
import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.Placeholder
import io.github.igorcv88.relapseguard.core.PlaceholderIdentity
import io.github.igorcv88.relapseguard.core.PlaceholderIdentityCheck
import io.github.igorcv88.relapseguard.core.PlaceholderPlanner
import io.github.igorcv88.relapseguard.core.Policy
import io.github.igorcv88.relapseguard.core.PolicyStore
import io.github.igorcv88.relapseguard.core.ProfileChange
import io.github.igorcv88.relapseguard.core.ProfileKeyCheck
import io.github.igorcv88.relapseguard.core.ProfileRecognition
import io.github.igorcv88.relapseguard.core.ProfileRegistry
import io.github.igorcv88.relapseguard.core.ProposalResult
import io.github.igorcv88.relapseguard.core.ReconcilePlanner
import io.github.igorcv88.relapseguard.core.RecoveryVerifier
import io.github.igorcv88.relapseguard.core.RiskCode
import io.github.igorcv88.relapseguard.core.RiskEngine
import io.github.igorcv88.relapseguard.core.RootRetry
import io.github.igorcv88.relapseguard.core.ServiceCatalog
import io.github.igorcv88.relapseguard.core.SessionEngine
import io.github.igorcv88.relapseguard.core.StartResult
import io.github.igorcv88.relapseguard.core.SyncCodec
import io.github.igorcv88.relapseguard.core.SyncConfigRule
import io.github.igorcv88.relapseguard.core.SyncCore
import io.github.igorcv88.relapseguard.core.UninstallGate
import io.github.igorcv88.relapseguard.core.UninstallStage
import io.github.igorcv88.relapseguard.core.VaultCodec
import io.github.igorcv88.relapseguard.core.VaultOpenResult
import io.github.igorcv88.relapseguard.core.VaultPayload
import io.github.igorcv88.relapseguard.core.WebRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.MessageDigest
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
    val pendingGraceRemainingMs: Long? = null,
    val applying: Boolean = false,
    val applyingStage: String? = null,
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
    val webQuicFallbackActive: Boolean = false,
    val crossUserEvents: Boolean = false,
    val userCoverage: Map<Int, String> = emptyMap(),
    /** Perfis conhecidos: só rótulos mascarados e ids técnicos. */
    val profiles: List<KnownProfile> = emptyList(),
    val profileRecognition: ProfileRecognition = ProfileRecognition.NO_PROFILES,
    val testProfileRecognized: Boolean = false,
    val profileRemovals: Map<String, Long> = emptyMap(),
    val profileGraceRemainingMs: Map<String, Long> = emptyMap(),
    val detectorEnabled: Boolean = false,
    /** Acessibilidade ligada só com app monitorado aberto ([DetectorGuard] ativo). */
    val detectorOnDemand: Boolean = false,
    /** Fluxo legítimo de desativação voluntária e integridade de armazenamento. */
    val agentMode: AgentMode = AgentMode.ACTIVE,
    val deactivationGraceRemainingMs: Long? = null,
    /** Etapa após a carência: restante e se já foi confirmada. */
    val deactivationConfirmRemainingMs: Long? = null,
    val deactivationConfirmed: Boolean = false,
    val storageRecovered: Boolean = false,
    val storageFault: Boolean = false,
    val backupIntact: Boolean = false,
    val bootIdSource: String = "unknown",
    /** B14/A10: proteção contra desinstalação e cofre persistente AEAD. */
    val uninstallProtectionActive: Boolean = false,
    val pmUninstallBlockSupported: Boolean? = null,
    val pmUninstallBlocked: Boolean = false,
    val uninstallStage: UninstallStage = UninstallStage.PROTECTED,
    val adminDisabledUnexpectedly: Boolean = false,
    val vaultOk: Boolean = false,
    val vaultGeneration: Long = 0L,
    val installEpoch: Int = 1,
    val postReinstallOrphanState: Boolean = false,
    /** Modo experimental de 2 min (vazio/desarmado em builds estáveis). */
    val experimentalTest: ExperimentalDetectorTest = ExperimentalDetectorTest(),
    val experimentalRemainingMs: Long = 0L,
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
    private val root = RootGateway(app.packageName, app.applicationInfo.sourceDir)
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
    @Volatile private var experimentalCache: ExperimentalDetectorTest = ExperimentalDetectorTest()
    @Volatile private var experimentalEventElapsed: Long = -1L
    @Volatile private var experimentalDueElapsed: Long = -1L
    @Volatile private var experimentalApplyRecorded: Boolean = false
    @Volatile private var adminDisabledUnexpectedly: Boolean = false
    @Volatile private var pmUninstallBlockSupported: Boolean? = null
    @Volatile private var pmUninstallBlocked: Boolean = false
    @Volatile private var pmBlockReversibilityVerified: Boolean = false
    @Volatile private var vaultOk: Boolean = false
    @Volatile private var vaultGeneration: Long = 0L
    @Volatile private var installEpoch: Int = 1
    @Volatile private var postReinstallOrphanState: Boolean = false
    @Volatile private var ownedPlaceholderCerts: Set<String> = emptySet()
    @Volatile private var vaultInitialized: Boolean = false

    /** Lido antes de qualquer carga: [StateRepository.load] cria estado novo quando não há nenhum. */
    private val hadLocalAtStart = repo.hasLocalState()
    private val hadProfileKeyAtStart = ProfileKey.hasKey() == true

    /** B13: sondagem do retorno do root. Relógio de uptime: não acorda o aparelho em repouso. */
    private val rootProbeHandler = Handler(Looper.getMainLooper())
    private val rootProbe = Runnable { worker.execute(::probeRoot) }
    private var rootMisses = 0

    /** (exigido pela política, há o que detectar); null até a primeira carga. Lido pelo [DetectorGuard]. */
    @Volatile var detectorNeed: Pair<Boolean, Boolean>? = null
        private set

    private fun updateDetectorNeed(s: PersistedState) {
        detectorNeed = (s.policy.detectorDesiredEnabled && s.lifecycle.mode != AgentMode.DEACTIVATED_BY_GRACE) to
            // Estado ilegível parece vazio: não é motivo para desligar o detector.
            (repo.storageFault || s.profiles.profiles.isNotEmpty() || s.experimentalTest.state in setOf(ExperimentalState.ARMED, ExperimentalState.RUNNING))
    }

    private fun detectorNeeded() = detectorNeed?.let { it.first && it.second } ?: false

    fun refreshDetectorAsync() = worker.execute {
        _snapshot.value = _snapshot.value.copy(detectorEnabled = detectorEnabled(), detectorOnDemand = DetectorGuard.active(app))
    }

    /** Concede as permissões do guarda; sem elas, a acessibilidade fica sempre ligada (falha fechada). */
    private fun ensureDetector() {
        if (!detectorNeeded()) return
        if (!DetectorGuard.canWrite(app) || !DetectorGuard.canSense(app)) runCatching { root.grantDetectorGuard() }
        if (!DetectorGuard.active(app) && !detectorEnabled()) {
            runCatching { root.enableAccessibilityService(ContextMonitor.component(app.packageName)) }
        }
    }
    private val appSignerCertSha256: String by lazy { computeAppSignerCertSha256() }
    private var currentTiming: ReconcileTiming? = null
    private val risk = RiskEngine(
        monitored = catalog.enforceablePackages(setOf(Category.INSTAGRAM)) + ContextMonitor.LAB_SOCIAL,
        labPackages = setOf(ContextMonitor.LAB_SOCIAL),
    )

    init {
        worker.execute {
            // Sem estado local a restauração precede a primeira carga; com ele, o cofre espera a
            // reconciliação confirmar o root, para não atrasar a subida do serviço no boot.
            if (!hadLocalAtStart) ensureVaultInitialized(late = false)
            val loaded = repo.load()
            profiles = loaded.profiles
            updateDetectorNeed(loaded)
            experimentalCache = loaded.experimentalTest.tick(clock.now(), BuildConfig.EXPERIMENTAL_E2E_BUILD)
        }
    }

    private fun computeAppSignerCertSha256(): String = runCatching {
        val pi = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return@runCatching "unknown"
        MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02x".format(it) }
    }.getOrDefault("unknown")

    private fun isAdminActive(): Boolean = runCatching {
        app.getSystemService(DevicePolicyManager::class.java).isAdminActive(GuardAdminReceiver.componentName(app))
    }.getOrDefault(false)

    /**
     * B14: garante a flag nativa `blockUninstall` no `PackageManagerService` com portão de
     * reversibilidade comprovada (testa `set(true) -> set(false) -> set(true)` antes de manter
     * o bloqueio ativo, eliminando risco de auto-lockout).
     */
    private fun ensureSelfPmUninstallBlock() {
        val cur = root.getPmUninstallBlocked(app.packageName, 0)
        if (!cur.supported) {
            pmUninstallBlockSupported = false
            pmUninstallBlocked = false
            return
        }
        if (cur.blocked) {
            pmUninstallBlockSupported = true
            pmUninstallBlocked = true
            pmBlockReversibilityVerified = true
            return
        }
        if (!pmBlockReversibilityVerified) {
            val s1 = root.setPmUninstallBlocked(app.packageName, true, 0)
            if (!s1.supported || !s1.blocked) {
                pmUninstallBlockSupported = false
                pmUninstallBlocked = false
                return
            }
            val s0 = root.setPmUninstallBlocked(app.packageName, false, 0)
            if (!s0.supported || s0.blocked) {
                pmUninstallBlockSupported = false
                pmUninstallBlocked = s0.blocked
                return
            }
            pmBlockReversibilityVerified = true
        }
        val finalRes = root.setPmUninstallBlocked(app.packageName, true, 0)
        pmUninstallBlockSupported = finalRes.supported
        pmUninstallBlocked = finalRes.supported && finalRes.blocked
    }

    private fun trustedPlaceholderCerts(ourCurrentCert: String?): Set<String> =
        ownedPlaceholderCerts + setOfNotNull(ourCurrentCert?.lowercase())

    /**
     * A10: inicializa ou restaura o cofre AEAD externo na partida a frio sem estado local
     * (pós-reinstalação ou perda total de armazenamento DE), preservando prazos e certificados.
     * Só conta como inicializado depois de ler o cofre: sem root na partida, tenta de novo quando ele
     * voltar. [late]: já existe estado criado nesse intervalo. Também roda sempre que o estado local estiver
     * ilegível. Devolve true se o estado foi substituído.
     */
    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    private fun ensureVaultInitialized(late: Boolean): Boolean {
        if (repo.storageFault) {
            repo.load()
            if (!repo.storageFault) return true // voltou a ser legível: quem chamou recomeça a partir dele
        }
        val fault = repo.storageFault
        if (vaultInitialized && !fault) return false
        val master = runCatching { root.ensureVaultMasterKey() }.getOrNull() ?: return false
        val raw = runCatching { root.readVault() }.getOrNull() ?: return false
        vaultInitialized = true
        val candidateRaw = raw.primary ?: raw.backup
        // Cofre de outro deviceId: o estado local nasceu numa partida anterior sem root e não o substitui.
        val vaultDevice = candidateRaw?.let { VaultCodec.open(master, it, appSignerCertSha256, 0L) as? VaultOpenResult.Ok }?.payload?.state?.deviceId
        val hadLocal = !fault && hadLocalAtStart && (vaultDevice == null || vaultDevice == repo.load().deviceId)
        if (!hadLocal && candidateRaw != null) {
            val opened = VaultCodec.open(master, candidateRaw, appSignerCertSha256, raw.minGeneration)
                .let { first ->
                    if (first is VaultOpenResult.Ok || raw.backup == null || raw.backup == candidateRaw) first
                    else VaultCodec.open(master, raw.backup, appSignerCertSha256, raw.minGeneration)
                }
            when (opened) {
                is VaultOpenResult.Ok -> {
                    val p = opened.payload
                    val restored = if (p.cleanUninstallPrepared) {
                        p.state.copy(lifecycle = p.state.lifecycle.cancelOrReactivate())
                    } else {
                        p.state
                    }
                    val local = if (late || fault) repo.load() else null
                    val merged = when {
                        local == null -> restored
                        fault -> LateRestore.mergeProvisional(restored, local)
                        else -> LateRestore.merge(restored, local)
                    }
                    repo.restore(merged)
                    if (local != null && local.profiles.profiles.isNotEmpty()) {
                        // Resumos feitos com a chave provisória não casam com a chave do cofre.
                        publish(message = "Estado anterior restaurado; recadastre os perfis adicionados sem root")
                    }
                    alignProfileKey(merged, master, preferExisting = hadProfileKeyAtStart && (fault || !hadLocalAtStart))
                    if (!fault) {
                        // Na falha só do estado local, a sincronização tem arquivo próprio e mais recente.
                        p.syncHmacKeyHex?.let { SyncKey.import(it) }
                        p.syncStateJson?.let { runCatching { syncStore.save(SyncCodec.decode(it)) } }
                    }
                    ownedPlaceholderCerts = p.ownedPlaceholderCertSha256s
                    installEpoch = p.installEpoch + 1
                    vaultGeneration = maxOf(p.vaultGeneration, raw.minGeneration)
                    vaultOk = true
                    postReinstallOrphanState = false
                    Log.i(TAG, "A10 vault restored: epoch=$installEpoch gen=$vaultGeneration late=$late")
                    return true
                }
                is VaultOpenResult.RollbackDetected, is VaultOpenResult.AuthFailed, is VaultOpenResult.Invalid -> {
                    postReinstallOrphanState = true
                    vaultOk = false
                    Log.w(TAG, "A10 vault restore rejected: $opened")
                    val kept = runCatching { root.setAsideVault() }.getOrDefault(false)
                    if (!kept) {
                        vaultInitialized = false
                        return false
                    }
                    vaultGeneration = raw.minGeneration
                    if (fault) {
                        startOver(master)
                        return true
                    }
                    alignProfileKey(repo.load(), master, preferExisting = true)
                }
            }
        } else if (fault) {
            vaultGeneration = raw.minGeneration
            startOver(master)
            return true
        } else {
            // Instalação existente: sincroniza geração e garante chave HKDF para novas instalações limpas.
            vaultGeneration = raw.minGeneration
            alignProfileKey(repo.load(), master, preferExisting = true)
            if (hadLocal && candidateRaw != null) {
                val opened = VaultCodec.open(master, candidateRaw, appSignerCertSha256, 0L)
                if (opened is VaultOpenResult.Ok) {
                    ownedPlaceholderCerts = opened.payload.ownedPlaceholderCertSha256s
                    installEpoch = opened.payload.installEpoch
                    vaultGeneration = maxOf(opened.payload.vaultGeneration, raw.minGeneration)
                    vaultOk = true
                }
            }
        }
        return false
    }

    /** Nem o estado local nem o cofre são legíveis: recomeça restritivo, com a saída normal de 48 h. */
    private fun startOver(master: ByteArray) {
        repo.adoptProvisional()
        alignProfileKey(repo.load(), master, preferExisting = true)
        publish(message = "Estado anterior irrecuperável e guardado à parte; revise a política e recadastre os perfis")
    }

    /** A10/C02: mantém em uso a chave que de fato reconhece os perfis de [s]. */
    private fun alignProfileKey(s: PersistedState, master: ByteArray, preferExisting: Boolean) {
        val has = ProfileKey.hasKey() ?: return
        val existing = if (has) ProfileKey.check() ?: return else null
        if (s.profiles.profiles.isEmpty() && s.experimentalTest.state != ExperimentalState.DISARMED && existing != null) return
        val derived = VaultCodec.deriveProfileHmacKey(master, s.deviceId)
        val derivedCheck = ProfileKeyCheck.of(VaultCodec.profileDigest(derived))
        if (s.profiles.shouldImportDerivedKey(existing, derivedCheck, preferExisting)) ProfileKey.importKey(derived)
    }

    private fun persistToVault(s: PersistedState, ourCert: String?, cleanPrepared: Boolean = false) {
        // Cofre ainda não lido: gravar agora reiniciaria a geração e perderia os certificados históricos.
        // Estado provisório nunca substitui o último estado bom.
        if (!vaultInitialized || repo.storageFault) return
        runCatching {
            val master = root.ensureVaultMasterKey() ?: return
            val certs = trustedPlaceholderCerts(ourCert)
            ownedPlaceholderCerts = certs
            val nextGen = vaultGeneration + 1L
            val payload = VaultPayload(
                state = s,
                syncStateJson = SyncCodec.encode(syncStore.state()),
                syncConfigJson = null,
                syncHmacKeyHex = null,
                ownedPlaceholderCertSha256s = certs,
                installEpoch = installEpoch,
                vaultGeneration = nextGen,
                cleanUninstallPrepared = cleanPrepared,
            )
            val env = VaultCodec.seal(master, payload, appSignerCertSha256)
            if (root.writeVault(env, nextGen)) {
                vaultGeneration = nextGen
                vaultOk = true
            }
        }.onFailure { Log.w(TAG, "vault persist skipped: ${it.javaClass.simpleName}") }
    }

    /** C04: avaliação síncrona na thread do detector. Determinística e local (C06). */
    @Synchronized
    fun evaluateRisk(signal: ContextSignal): Decision = risk.evaluate(signal, profiles, ProfileKey)

    /** C06: invalida vereditos anteriores ao mudar de contexto/tela no mesmo pacote. */
    @Synchronized
    fun invalidateRiskContext(pkg: String): Int = risk.invalidatePackage(pkg)

    /**
     * C3: gatilho isolado do modo experimental de 2 minutos. Só opera em builds compiladas com
     * `BuildConfig.EXPERIMENTAL_E2E_BUILD == true`, nunca sobre perfil pessoal real, e desarma
     * imediatamente após um único disparo.
     */
    @Synchronized
    fun tryExperimentalTrigger(
        candidates: Set<String>,
        surface: InstagramSurface,
        kind: ContextKind,
        eventElapsed: Long,
        decisionLatencyMs: Long,
    ): Boolean {
        if (!BuildConfig.EXPERIMENTAL_E2E_BUILD) return false
        val current = experimentalCache
        if (current.state != ExperimentalState.ARMED) return false
        val now = clock.now()
        val next = current.tryTrigger(candidates, ProfileKey, now, experimentalBuildEnabled = true) ?: return false
        val withMetrics = next.copy(
            lastMetrics = ExperimentalMetrics(
                surface = surface.name.lowercase(),
                contextKind = kind.name.lowercase(),
                decisionLatencyMs = decisionLatencyMs,
            ),
        )
        experimentalCache = withMetrics
        experimentalEventElapsed = eventElapsed
        experimentalDueElapsed = SystemClock.elapsedRealtime() + ExperimentalDetectorTest.DURATION_MS
        experimentalApplyRecorded = false
        worker.execute {
            mutate { s, _ ->
                if (s.engine.sessions.isNotEmpty()) {
                    s to "Sessão real ativa tem precedência sobre o teste experimental"
                } else {
                    s.copy(experimentalTest = withMetrics) to "Teste experimental (2 min) acionado (${surface.name.lowercase()})"
                }
            }
            reconcile("experimental-trigger")
        }
        return true
    }

    fun markExperimentalProtectionStarted(eventElapsed: Long) {
        if (!BuildConfig.EXPERIMENTAL_E2E_BUILD) return
        val startLatency = SystemClock.elapsedRealtime() - eventElapsed
        worker.execute {
            val s = repo.load()
            val m = s.experimentalTest.lastMetrics ?: return@execute
            val updated = s.experimentalTest.copy(lastMetrics = m.copy(protectionStartLatencyMs = startLatency))
            repo.save(s.copy(experimentalTest = updated))
            experimentalCache = updated
            _snapshot.value = _snapshot.value.copy(experimentalTest = updated)
        }
    }

    fun armExperimentalTestAsync(rawProfile: String) = worker.execute {
        mutate { s, now ->
            val hasReal = engine(s).status(s.engine, now, s.policy) is FlowStatus.Locked
            when (val r = s.experimentalTest.arm(rawProfile, s.profiles, ProfileKey, hasReal, BuildConfig.EXPERIMENTAL_E2E_BUILD)) {
                is ExperimentalDetectorTest.ArmResult.Armed ->
                    s.copy(experimentalTest = r.next) to "Teste experimental armado (${r.next.targetLabel}) — 1 execução de 2 min"
                is ExperimentalDetectorTest.ArmResult.Rejected -> s to "Recusado: ${r.reason}"
            }
        }
        reconcile("experimental-arm")
    }

    fun disarmExperimentalTestAsync() = worker.execute {
        mutate { s, _ ->
            s.copy(experimentalTest = s.experimentalTest.disarm()) to "Teste experimental desarmado"
        }
        reconcile("experimental-disarm")
    }

    /**
     * C04: gatilho do detector. Perfil real inicia a sessão completa (RISK_TRIGGER/KNOWN_PROFILE);
     * perfil de teste inicia somente o teste curto sobre a fixture social de laboratório.
     */
    fun onRiskTriggerAsync(d: Decision.Trigger, eventElapsed: Long) = worker.execute {
        if (d.test) {
            startTest(ContextMonitor.LAB_SOCIAL, DETECTOR_TEST_MS, null)
        } else {
            startProtection(
                EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE,
                started = "Perfil reconhecido: proteção iniciada", already = "Perfil reconhecido durante sessão ativa",
                recognizedProfile = d.profileId,
            )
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

    fun cancelProfileRemovalAsync(id: String) = worker.execute {
        mutate { s, _ ->
            val (reg, ok) = s.profiles.cancelRemoval(id)
            s.copy(profiles = reg) to if (ok) "Remoção pendente cancelada" else "Nenhuma remoção pendente para este perfil"
        }
        reconcile("profiles")
    }

    fun cancelPendingPolicyAsync() = worker.execute {
        mutate { s, _ ->
            val store = PolicyStore(s.policy, s.pendingPolicy)
            val ok = store.cancelPending()
            s.copy(pendingPolicy = store.pending) to if (ok) "Redução pendente cancelada" else "Nenhuma redução pendente"
        }
        reconcile("policy-cancel")
    }

    fun requestAgentDeactivationAsync() = worker.execute {
        mutate { s, now ->
            s.copy(lifecycle = s.lifecycle.requestDeactivation(now)) to "Desativação voluntária agendada (carência de 48 h)"
        }
        reconcile("lifecycle")
    }

    /** Confirma o pedido dentro da janela aberta pela carência. Sessão em curso termina antes do efeito. */
    fun confirmAgentDeactivationAsync() = worker.execute {
        mutate { s, now ->
            val next = s.lifecycle.confirmDeactivation(now, engine(s).protectiveRemainingMs(s.engine, now))
            s.copy(lifecycle = next) to when {
                next.mode == AgentMode.DEACTIVATED_BY_GRACE -> "Desativação confirmada"
                next.confirmation?.confirmed == true -> "Desativação confirmada; vale ao fim da sessão atual"
                else -> "Nenhuma desativação aguardando confirmação"
            }
        }
        reconcile("lifecycle")
    }

    fun cancelOrReactivateAgentAsync() = worker.execute {
        adminDisabledUnexpectedly = false
        mutate { s, _ ->
            s.copy(lifecycle = s.lifecycle.cancelOrReactivate()) to "Proteção local ativa"
        }
        reconcile("lifecycle")
    }

    /** B14: ativa a proteção mínima de DeviceAdmin (políticas vazias, compatível com Knox/Pasta Segura). */
    fun enableUninstallProtectionAsync() = worker.execute {
        val msg = try {
            if (root.enableDeviceAdmin(GuardAdminReceiver.componentFlat(app.packageName))) {
                adminDisabledUnexpectedly = false
                "Proteção contra desinstalação ativada"
            } else {
                "Não foi possível ativar via root; ative nas configurações de administrador"
            }
        } catch (e: RootGateway.RootUnavailable) {
            "Root indisponível: ${e.message}"
        }
        publish(message = msg)
        reconcile("admin-enable")
    }

    fun onAdminDisabledAsync() = worker.execute {
        val s = repo.load()
        if (!s.lifecycle.isUninstallAuthorized()) {
            adminDisabledUnexpectedly = true
            publish(message = "Proteção contra desinstalação desativada fora do fluxo autorizado")
        }
        reconcile("admin-disabled")
    }

    /**
     * B14: limpeza ordenada e verificada antes de liberar o DeviceAdmin para desinstalação.
     * Só remove o administrador após comprovar zero suspensões próprias, zero placeholders próprios
     * e zero regras `rg_web` em observação real.
     */
    fun prepareUninstallAsync() = worker.execute {
        val now = clock.now()
        var s = repo.load()
        val promotedLc = s.lifecycle.promote(now, engine(s).protectiveRemainingMs(s.engine, now) > 0)
        if (!promotedLc.isUninstallAuthorized()) {
            publish(message = "Desinstalação não autorizada: aguarde a carência de 48 h e confirme, ou peça a concessão da pessoa de confiança")
            return@execute
        }
        s = s.copy(
            engine = s.engine.copy(sessions = emptyList(), outbox = emptyList()),
            policy = s.policy.copy(version = s.policy.version + 1, datingAlwaysBlocked = false),
            pendingPolicy = null,
            testTargets = emptyMap(),
            testDomains = emptyMap(),
            lifecycle = promotedLc.copy(mode = AgentMode.DEACTIVATED_BY_GRACE, pendingDeactivation = null, confirmation = null),
        )
        repo.save(s)
        _snapshot.value = _snapshot.value.copy(applying = true, applyingStage = "limpeza ordenada para desinstalação")
        reconcile("prepare-uninstall")
        runCatching { root.disableAccessibilityService(ContextMonitor.component(app.packageName)) }

        val afterState = repo.load()
        val snap = _snapshot.value
        val webRulesCount = runCatching { root.webState().ruleCounts.values.sum() }.getOrDefault(1)
        val canUnlock = UninstallGate.canUnlock(
            authorized = afterState.lifecycle.isUninstallAuthorized(),
            ownedSuspensions = afterState.ledger.owned.size,
            ownedPlaceholders = snap.placeholders.size,
            webRules = webRulesCount,
        )
        if (canUnlock) {
            val pmRelease = runCatching { root.setPmUninstallBlocked(app.packageName, false, 0) }.getOrNull()
            if (pmRelease != null && pmRelease.supported && pmRelease.blocked) {
                publish(message = "Falha ao liberar bloqueio nativo do PackageManager; proteção mantida")
                return@execute
            }
            pmUninstallBlocked = false
            val unlocked = afterState.copy(lifecycle = afterState.lifecycle.markUninstallUnlocked(clock.now().wallMs))
            repo.save(unlocked)
            persistToVault(unlocked, runCatching { placeholders.ourCertSha256() }.getOrNull(), cleanPrepared = true)
            runCatching {
                app.getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(GuardAdminReceiver.componentName(app))
            }
            adminDisabledUnexpectedly = false
            publish(message = "Limpeza concluída e proteção de desinstalação liberada por 15 min — pronto para desinstalar")
            reconcile("uninstall-unlocked")
        } else {
            publish(
                message = "Limpeza incompleta (suspensões=${afterState.ledger.owned.size}, placeholders=${snap.placeholders.size}, web=$webRulesCount); proteção mantida",
            )
        }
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
     * Configura o transporte. Durante restrição permanente só a primeira configuração é aceita ([SyncConfigRule]);
     * durante sessão, nenhuma: desligar a propagação
     * não é forma de encerrar proteção (modelo de ameaça). A chave é importada no AndroidKeyStore.
     */
    fun configureSyncAsync(cfg: SyncConfig?, keyHex: String?) = worker.execute {
        val s = repo.load()
        val flow = engine(s).status(engine(s).tick(s.engine, clock.now()), clock.now(), s.policy)
        val msg = when {
            !SyncConfigRule.allowed(flow, hasConfig = syncStore.config() != null, removing = cfg == null) -> "Alteração da sincronização só fora de sessão ou restrição"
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
        if (repo.storageFault) return // identidade provisória não é publicada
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
                val snapNow = _snapshot.value
                val health = mapOf(
                    "agent_mode" to snapNow.agentMode.name.lowercase(),
                    "root" to if (snapNow.root == true) "ok" else "unavailable",
                    "admin" to when {
                        snapNow.uninstallProtectionActive -> "ok"
                        snapNow.adminDisabledUnexpectedly -> "disabled_unexpected"
                        else -> "inactive"
                    },
                    "a11y" to when {
                        !snapNow.policy.detectorDesiredEnabled -> "disabled_by_policy"
                        snapNow.detectorEnabled && DetectorStats.connectedAtElapsed > 0 -> "ok"
                        snapNow.detectorOnDemand && DetectorStats.monitoredForeground == false -> "ok"
                        else -> "disconnected_unexpected"
                    },
                    "storage" to when {
                        snapNow.storageFault -> "fault"
                        snapNow.storageRecovered -> "recovered_from_backup"
                        snapNow.vaultOk -> "ok"
                        else -> "local_only"
                    },
                    "install_epoch" to snapNow.installEpoch,
                    "uninstall_stage" to snapNow.uninstallStage.name.lowercase(),
                    "pm_block" to when {
                        snapNow.pmUninstallBlocked -> "ok"
                        snapNow.pmUninstallBlockSupported == false -> "unsupported"
                        else -> "inactive"
                    },
                )
                val (sync2, ack) = core.ack(syncStore.state(), inb.seq, cov, System.currentTimeMillis(), health)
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
            "disable_detector" -> s.copy(
                policy = s.policy.copy(version = s.policy.version + 1, detectorDesiredEnabled = false), // senão o guarda o religaria
            ).also { runCatching { root.disableAccessibilityService(ContextMonitor.component(app.packageName)) } } to "Detector desativado"
            "uninstall_agent" -> s.copy(lifecycle = s.lifecycle.authorizeA07Uninstall()) to "Desinstalação autorizada pela pessoa de confiança — confirme a limpeza ordenada na interface"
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
        startProtection(
            EventType.VOLUNTARY, RiskCode.VOLUNTARY,
            started = "Proteção iniciada", already = "Já existe uma sessão ativa; o prazo não muda",
        )
        reconcile("manual")
        flushSync()
    }

    /** Gatilho real, manual ou do detector: inicia a sessão completa e descarta alvos de testes substituídos. */
    private fun startProtection(type: EventType, risk: RiskCode, started: String, already: String, recognizedProfile: String? = null) = mutate { s, now ->
        val (es, r) = engine(s).startLocal(s.engine, now, s.policy, catalog.version, type, risk)
        val live = es.sessions.map { it.event.sessionId }.toSet()
        val check = recognizedProfile?.let { ProfileKey.check() }
        s.copy(
            engine = es,
            testTargets = s.testTargets.filterKeys { it in live },
            testDomains = s.testDomains.filterKeys { it in live },
            profiles = if (recognizedProfile != null && check != null) s.profiles.confirm(recognizedProfile, check) else s.profiles,
        ) to if (r is StartResult.Started) started else already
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

    private fun mutate(block: (PersistedState, Now) -> Pair<PersistedState, String>) {
        val now = clock.now()
        val (s, msg) = block(repo.load(), now)
        repo.save(s)
        profiles = s.profiles
        updateDetectorNeed(s)
        experimentalCache = s.experimentalTest
        val flow = effectiveFlow(s, now)
        val testPkg = if (s.lifecycle.mode == AgentMode.DEACTIVATED_BY_GRACE) null else s.testTargets.values.firstOrNull()
        _snapshot.value = baseSnapshot(s, flow, testPkg, now).copy(
            applying = true,
            applyingStage = "iniciando aplicação",
            message = msg,
        )
    }

    private fun publish(message: String? = _snapshot.value.message) {
        _snapshot.value = _snapshot.value.copy(message = message)
    }

    /** Só a thread do Enforcer chama. Com root, encerra a sondagem; sem root, agenda a próxima. */
    private fun watchRoot(available: Boolean) {
        rootProbeHandler.removeCallbacks(rootProbe)
        EventStats.root(available)
        if (available) rootMisses = 0 else rootProbeHandler.postDelayed(rootProbe, RootRetry.delayMs(rootMisses++))
    }

    private fun probeRoot() {
        EventStats.rootProbes.incrementAndGet()
        if (root.available()) reconcile("root-return") else watchRoot(false)
    }

    private fun effectiveFlow(s: PersistedState, now: Now): FlowStatus {
        if (s.lifecycle.mode == AgentMode.DEACTIVATED_BY_GRACE) return FlowStatus.Ready(emptySet())
        return engine(s).status(s.engine, now, s.policy)
    }

    private fun experimentalRemaining(s: PersistedState, now: Now): Long? =
        s.experimentalTest.remainingMs(now, BuildConfig.EXPERIMENTAL_E2E_BUILD).takeIf { it > 0 }

    private fun nextGraceMs(s: PersistedState, now: Now): Long? = listOfNotNull(
        PolicyStore(s.policy, s.pendingPolicy).graceRemainingMs(now)?.takeIf { it > 0 },
        s.profiles.nextGraceRemainingMs(now)?.takeIf { it > 0 },
        s.lifecycle.graceRemainingMs(now)?.takeIf { it > 0 },
        s.lifecycle.confirmationRemainingMs(now)?.takeIf { it > 0 },
    ).minOrNull()

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun reconcile(reason: String, queuedAt: Long = SystemClock.elapsedRealtime()) {
        val t0 = SystemClock.elapsedRealtime()
        val timing = ReconcileTiming(reason, queuedAt)
        currentTiming = timing
        val now = clock.now()
        var s = repo.load()
        val wasExpRunning = s.experimentalTest.state == ExperimentalState.RUNNING
        val eng = engine(s)
        val store = PolicyStore(s.policy, s.pendingPolicy)
        store.promote(now)
        val engineState = eng.tick(s.engine, now)
        val live = engineState.sessions.map { it.event.sessionId }.toSet()
        val nextLifecycle = s.lifecycle.promote(now, eng.protectiveRemainingMs(engineState, now) > 0)
        if (s.lifecycle.confirmation?.confirmed == false && nextLifecycle.confirmation == null) {
            publish(message = "Pedido de desativação caducou sem confirmação; a proteção continua")
        }
        var nextExp = s.experimentalTest.tick(now, BuildConfig.EXPERIMENTAL_E2E_BUILD)
        val expJustExpired = wasExpRunning && nextExp.state != ExperimentalState.RUNNING
        s = s.copy(
            engine = engineState,
            policy = store.current,
            pendingPolicy = store.pending,
            profiles = s.profiles.promote(now),
            testTargets = s.testTargets.filterKeys { it in live },
            testDomains = s.testDomains.filterKeys { it in live },
            lifecycle = nextLifecycle,
            experimentalTest = nextExp,
        )
        repo.save(s)
        profiles = s.profiles
        updateDetectorNeed(s)
        experimentalCache = s.experimentalTest
        timing.mark("state")
        val deactivated = s.lifecycle.mode == AgentMode.DEACTIVATED_BY_GRACE
        val flow = effectiveFlow(s, now)
        val expRunning = !deactivated && s.experimentalTest.isRunning(now, BuildConfig.EXPERIMENTAL_E2E_BUILD)
        val testPkg = if (deactivated) null else s.testTargets.values.firstOrNull()

        // Alarme e serviço garantidos antes do root: lentidão, travamento ou morte adiante não os perde.
        Scheduler.schedule(app, flow, true, nextGraceMs(s, now), experimentalRemaining(s, now), detectorNeeded())
        WatchdogService.ensureStarted(app, flow, testPkg, s.placeholders.isNotEmpty(), syncStore.config() != null, detectorNeeded(), _snapshot.value.root == false)

        val inventory = try {
            root.inventory()
        } catch (e: RootGateway.RootUnavailable) {
            Log.w(TAG, "reconcile($reason): root unavailable")
            finish(
                s, flow, testPkg, now, t0, reason,
                baseSnapshot(s, flow, testPkg, now).copy(
                    root = false,
                    applying = false,
                    applyingStage = null,
                    coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
                    message = "Root indisponível: conceda acesso no KernelSU Manager (${e.message})",
                ),
                pendingWork = true,
            )
            return
        }
        watchRoot(true)
        if (ensureVaultInitialized(late = true)) {
            // Estado substituído pelo do cofre: recomeça a partir dele (só ocorre uma vez por processo).
            reconcile(reason, queuedAt)
            return
        }

        ensureDetector()
        if (!deactivated && !s.policy.detectorDesiredEnabled && detectorEnabled()) {
            runCatching { root.disableAccessibilityService(ContextMonitor.component(app.packageName)) }
        }
        if (!deactivated && s.lifecycle.stage(now.wallMs) != UninstallStage.UNINSTALL_UNLOCKED) {
            runCatching { ensureSelfPmUninstallBlock() }
        } else {
            runCatching {
                val st = root.getPmUninstallBlocked(app.packageName, 0)
                pmUninstallBlockSupported = st.supported
                pmUninstallBlocked = st.supported && st.blocked
            }
        }

        timing.mark("inventory")
        val effectiveBlockedForExecution = if (expRunning) flow.blocked + Category.INSTAGRAM else flow.blocked
        // Placeholders desejados: só IDs verificados do catálogo (nunca candidatos) e o pacote de teste.
        // No teste experimental de 2 min o Instagram já está instalado; não instala placeholder de Instagram.
        val wantedPh = if (deactivated) {
            emptySet()
        } else {
            catalog.enforceablePackages(flow.blocked).filter { NeverSuspend.allows(it, app.packageName) }.toSet() +
                listOfNotNull(testPkg)
        }
        val installedAnywhere = inventory.values.flatten().toSet()
        val candidates = if (deactivated) emptySet() else desiredTargets(inventory, effectiveBlockedForExecution, testPkg)
        downloadBlocked = wantedPh
        sweepInstallSessions(wantedPh)
        val obs = observeOrNull(candidates + s.ledger.tracked, wantedPh + s.placeholders + (installedAnywhere intersect wantedPh))
            ?: return failObserve(s, flow, testPkg, now, t0, reason)
        timing.mark("observe")
        val ourCert = runCatching { placeholders.ourCertSha256() }.getOrNull()
        val trustedCerts = trustedPlaceholderCerts(ourCert)
        val identity = obs.versionNames.filterValues { it == Placeholder.VERSION_NAME }.keys.associateWith { pkg ->
            PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), trustedCerts)
        }
        val phInstalled = identity.filterValues { it == PlaceholderIdentity.OURS }.keys
        val phUnclear = identity.filterValues { it == PlaceholderIdentity.INCONCLUSIVE }.keys
        val unclear = obs.inconclusive + phUnclear
        val desired = candidates.filter { it.packageName !in phInstalled && it.packageName !in unclear }.toSet()
        timing.mark("identity")
        val seen = obs.suspended.keys
        var ledger = s.ledger.resolve(obs.suspended.filterValues { it }.keys, seen)
        val plan = ReconcilePlanner.plan(desired, obs.suspended.filterValues { it }.keys, ledger, app.packageName)
            .let { p -> p.copy(toRestore = p.toRestore intersect seen, stale = p.stale intersect seen) }

        var finalState = obs.suspended
        if (plan.toSuspend.isNotEmpty() || plan.toRestore.isNotEmpty() || plan.stale.isNotEmpty()) {
            _snapshot.value = baseSnapshot(s, flow, testPkg, now).copy(
                root = true, applying = true, applyingStage = "aplicando suspensão",
            )
            ledger = ledger.beginSuspend(plan.toSuspend).beginRestore(plan.toRestore + plan.stale)
            repo.save(s.copy(ledger = ledger))
            runCatching { root.suspend(plan.toSuspend) }.onFailure { Log.w(TAG, "suspend failed") }
            runCatching { root.unsuspend(plan.toRestore) }.onFailure { Log.w(TAG, "unsuspend failed") }
            val after = observeOrNull(plan.toSuspend + plan.toRestore + plan.stale)?.suspended ?: emptyMap()
            ledger = ledger.resolve(after.filterValues { it }.keys, after.keys)
            finalState = finalState + after
        }
        // Medição sanitizada de aplicação/restauração efetiva do modo experimental (2 min).
        val igPkgs = catalog.enforceablePackages(setOf(Category.INSTAGRAM))
        if (expRunning && !experimentalApplyRecorded && experimentalEventElapsed > 0) {
            val igSuspended = desired.filter { it.packageName in igPkgs }.let { list ->
                list.isNotEmpty() && list.all { finalState[it] == true }
            }
            if (igSuspended) {
                experimentalApplyRecorded = true
                val applyMs = SystemClock.elapsedRealtime() - experimentalEventElapsed
                val m = nextExp.lastMetrics ?: ExperimentalMetrics()
                nextExp = nextExp.copy(lastMetrics = m.copy(effectiveApplyLatencyMs = applyMs))
                s = s.copy(experimentalTest = nextExp)
                experimentalCache = nextExp
            }
        } else if (expJustExpired && experimentalDueElapsed > 0) {
            val igRestored = igPkgs.none { pkg -> finalState.any { (t, susp) -> t.packageName == pkg && susp } }
            if (igRestored) {
                val restoreMs = (SystemClock.elapsedRealtime() - experimentalDueElapsed).coerceAtLeast(0)
                val m = nextExp.lastMetrics ?: ExperimentalMetrics()
                nextExp = nextExp.copy(lastMetrics = m.copy(restoreLatencyMs = restoreMs))
                s = s.copy(experimentalTest = nextExp)
                experimentalCache = nextExp
                experimentalDueElapsed = -1L
            }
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
        val secondaryUsers = inventory.keys.filter { it != 0 }.sorted()
        val userCov = LinkedHashMap<Int, String>().apply {
            inventory.keys.sorted().forEach { uid -> this[uid] = if (uid == 0) "covered" else "observed" }
        }
        if (phPlan.toInstall.isNotEmpty() || toRemove.isNotEmpty()) {
            s = s.copy(placeholders = phPlan.ledgerWithIntent)
            repo.save(s)
            timing.flag("ph_install_count", phPlan.toInstall.size)
            phPlan.toInstall.forEachIndexed { idx, pkg ->
                _snapshot.value = baseSnapshot(s, flow, testPkg, now).copy(
                    root = true,
                    applying = true,
                    applyingStage = "barreiras de instalação (${idx + 1}/${phPlan.toInstall.size})",
                    coverage = _snapshot.value.coverage
                        .with(Capability.EXECUTION, if (desired.all { finalState[it] == true }) CoverageStatus.APPLIED else CoverageStatus.PENDING)
                        .with(Capability.INSTALL, CoverageStatus.PENDING),
                )
                timing.flag("ph_apk_reused", placeholders.isBuilt(pkg))
                val apk = runCatching { placeholders.build(pkg) }.getOrNull()
                timing.mark("ph_build_sign")
                val installRes = if (apk != null) {
                    runCatching { root.installPlaceholderForUsers(apk, pkg, secondaryUsers) }.getOrNull()
                } else {
                    null
                }
                timing.mark("ph_install")
                if (installRes == null || !installRes.installedUser0) {
                    Log.w(TAG, "placeholder install failed")
                } else {
                    installRes.secondaryStatus.forEach { (uid, st) -> userCov[uid] = st }
                }
            }
            // B08/A10: reconfirma identidade (marcador + certificado atual ou histórico autenticado do cofre).
            toRemove.forEach { pkg ->
                val okToRemove = PlaceholderIdentityCheck.classify(
                    true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), trustedCerts,
                ) == PlaceholderIdentity.OURS
                if (okToRemove) runCatching { root.removePlaceholder(pkg, Placeholder.VERSION_NAME) }
            }
            timing.mark("ph_remove")
            val again = observeOrNull(emptySet(), phPlan.toInstall + toRemove)
            if (again != null) {
                val nowPh = again.versionNames.filterValues { it == Placeholder.VERSION_NAME }.keys.filter { pkg ->
                    PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, placeholders.installedCertSha256(pkg), trustedCerts) ==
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
        persistToVault(s, ourCert)
        _snapshot.value = _snapshot.value.copy(applying = true, applyingStage = "regras web")
        val web = reconcileWeb(flow, s, deactivated)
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
        val active = !deactivated && (flow is FlowStatus.Locked || flow.blocked.isNotEmpty() || expRunning)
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
            s, flow, testPkg, now, t0, reason,
            baseSnapshot(s, flow, testPkg, now).copy(
                root = true,
                applying = false,
                applyingStage = null,
                coverage = CoverageReport(
                    mapOf(
                        Capability.EXECUTION to execution,
                        Capability.INSTALL to install,
                        Capability.DOWNLOAD to when {
                            !active -> CoverageStatus.IDLE
                            wantedPh.isEmpty() && unverified == 0 -> CoverageStatus.NO_TARGETS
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
                webQuicFallbackActive = web.quicFallbackActive,
                userCoverage = userCov,
                message = _snapshot.value.message,
            ),
            pendingWork = ledger.tracked.isNotEmpty() || s.placeholders.isNotEmpty() || phFailed.isNotEmpty(),
        )
        Log.i(TAG, "reconcile($reason): desired=${desired.size} suspend=${plan.toSuspend.size} restore=${plan.toRestore.size} ph+=${phPlan.toInstall.size} ph-=${toRemove.size}")
    }

    private data class WebResult(
        val status: CoverageStatus,
        val domains: Set<String>,
        val ok: Boolean?,
        val hits: Long,
        val quicFallbackActive: Boolean = false,
    )

    /**
     * B3/B11: regras por nome de host para domínios verificados das categorias bloqueadas e o domínio
     * de teste + fallback seletivo de UDP 443 restrito aos UIDs de navegadores instalados (com fallback
     * gracioso se `-m owner` não for aceito pelo kernel). Nunca APPLIED (ECH e canais não listados).
     */
    private fun reconcileWeb(flow: FlowStatus, s: PersistedState, deactivated: Boolean): WebResult {
        val active = !deactivated && (flow is FlowStatus.Locked || flow.blocked.isNotEmpty())
        val wanted = if (deactivated) {
            emptySet()
        } else {
            (catalog.enforceableDomains(flow.blocked) + s.testDomains.values).filter(WebRules::valid).toSet()
        }
        val unverified = catalog.services.filter { it.category in flow.blocked }.sumOf { sv -> sv.domains.count { !it.evidence.enforceable } }
        return try {
            if (wanted.isEmpty()) {
                if (lastWeb != null || !webCleaned) root.clearWebRules()
                lastWeb = null
                webCleaned = true
                return WebResult(
                    when {
                        !active -> CoverageStatus.IDLE
                        unverified > 0 -> CoverageStatus.DEGRADED
                        else -> CoverageStatus.NO_TARGETS
                    },
                    emptySet(), null, 0, false,
                )
            }
            val baseRules = WebRules.rules(wanted)
            val browserUids = installedBrowserUids()
            val quicRules = WebRules.browserQuicFallbackRules(browserUids)
            val fullRules = baseRules + quicRules
            var st = root.webState()
            var expectedCount = if (quicRules.isNotEmpty()) fullRules.size else baseRules.size
            val intact = st.ok && RootGateway.FAMILIES.all { st.ruleCounts[it] == expectedCount || st.ruleCounts[it] == baseRules.size }
            var quicActive = quicRules.isNotEmpty() && st.ok && RootGateway.FAMILIES.all { st.ruleCounts[it] == fullRules.size }
            if (lastWeb != wanted || !intact) {
                var applied = root.applyWebRules(fullRules)
                if (applied) {
                    quicActive = quicRules.isNotEmpty()
                } else if (quicRules.isNotEmpty()) {
                    // Fallback gracioso caso o kernel recuse `-m owner`.
                    applied = root.applyWebRules(baseRules)
                    quicActive = false
                    expectedCount = baseRules.size
                }
                if (!applied) Log.w(TAG, "web rules failed")
                lastWeb = if (applied) wanted else null
                st = root.webState()
            }
            val ok = st.ok && RootGateway.FAMILIES.all { st.ruleCounts[it] == (if (quicActive) fullRules.size else baseRules.size) }
            WebResult(if (ok) CoverageStatus.DEGRADED else CoverageStatus.FAILED, wanted, ok, st.hits, quicActive)
        } catch (e: RootGateway.RootUnavailable) {
            Log.w(TAG, "web: ${e.message}")
            WebResult(CoverageStatus.FAILED, wanted, false, 0, false)
        }
    }

    private fun installedBrowserUids(): Set<Int> {
        val pm = app.packageManager
        return WebRules.KNOWN_BROWSER_PACKAGES.mapNotNull { pkg ->
            runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()
        }.toSet()
    }

    @Suppress("LongParameterList")
    private fun finish(s: PersistedState, flow: FlowStatus, testPkg: String?, now: Now, t0: Long, reason: String, snap: Snapshot, pendingWork: Boolean) {
        val latency = SystemClock.elapsedRealtime() - t0
        val sync = syncStore.state()
        val configured = syncStore.config() != null
        _snapshot.value = snap.copy(
            lastReconcileLatencyMs = latency, crossUserEvents = WatchdogService.allUsersActive,
            deviceId = s.deviceId, syncConfigured = configured, custodianPinned = sync.custodian != null,
            custodianChangeRemainingMs = sync.candidateAnchor?.let { Countdown.remaining(it, now) },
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
        if (snap.root == false) watchRoot(false)
        runCatching { StatusFile.write(app, _snapshot.value, reason, s.ledger.owned.size) }.onFailure { Log.w(TAG, "status write failed") }
        Scheduler.schedule(app, flow, pendingWork, nextGraceMs(s, now), experimentalRemaining(s, now), detectorNeeded())
        WatchdogService.sync(app, flow, testPkg, s.placeholders.isNotEmpty(), configured, detectorNeeded(), rootMissing = snap.root == false)
        if (configured && !repo.storageFault) SyncClient.get(app).start(s.deviceId) else SyncClient.get(app).stop()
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
    private fun failObserve(s: PersistedState, flow: FlowStatus, testPkg: String?, now: Now, t0: Long, reason: String) = finish(
        s, flow, testPkg, now, t0, reason,
        baseSnapshot(s, flow, testPkg, now).copy(
            root = true,
            applying = false,
            applyingStage = null,
            coverage = CoverageReport.unknown().with(Capability.EXECUTION, CoverageStatus.FAILED),
            message = "Falha ao ler o estado dos pacotes; nova tentativa agendada",
        ),
        pendingWork = true,
    )

    private fun baseSnapshot(s: PersistedState, flow: FlowStatus, testPkg: String?, now: Now) = _snapshot.value.copy(
        flow = flow,
        testPackage = testPkg,
        policy = s.policy,
        pendingPolicy = s.pendingPolicy?.policy,
        pendingEffectiveAtMs = s.pendingPolicy?.effectiveAtWallMs,
        pendingGraceRemainingMs = PolicyStore(s.policy, s.pendingPolicy).graceRemainingMs(now),
        lastReconcileWallMs = now.wallMs,
        profiles = s.profiles.profiles,
        profileRecognition = s.profiles.recognition(if (s.profiles.profiles.isEmpty()) null else ProfileKey.check()),
        testProfileRecognized = s.profiles.profiles.any { it.test } &&
            runCatching { s.profiles.match(ContextMonitor.LAB_PROFILE, ProfileKey)?.test == true }.getOrDefault(false),
        profileRemovals = s.profiles.pendingRemovals.associate { it.profileId to it.effectiveAtWallMs },
        profileGraceRemainingMs = s.profiles.pendingRemovals.associate { it.profileId to Countdown.remaining(it.anchor, now) },
        detectorEnabled = detectorEnabled(),
        detectorOnDemand = DetectorGuard.active(app),
        agentMode = s.lifecycle.mode,
        deactivationGraceRemainingMs = s.lifecycle.graceRemainingMs(now),
        deactivationConfirmRemainingMs = s.lifecycle.confirmationRemainingMs(now),
        deactivationConfirmed = s.lifecycle.confirmation?.confirmed == true,
        storageRecovered = repo.storageRecovered,
        storageFault = repo.storageFault,
        backupIntact = repo.backupIntact(),
        bootIdSource = clock.bootIdSource,
        uninstallProtectionActive = isAdminActive(),
        pmUninstallBlockSupported = pmUninstallBlockSupported,
        pmUninstallBlocked = pmUninstallBlocked,
        uninstallStage = s.lifecycle.stage(now.wallMs),
        adminDisabledUnexpectedly = adminDisabledUnexpectedly,
        vaultOk = vaultOk,
        vaultGeneration = vaultGeneration,
        installEpoch = installEpoch,
        postReinstallOrphanState = postReinstallOrphanState,
        experimentalTest = s.experimentalTest,
        experimentalRemainingMs = s.experimentalTest.remainingMs(now, BuildConfig.EXPERIMENTAL_E2E_BUILD),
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
