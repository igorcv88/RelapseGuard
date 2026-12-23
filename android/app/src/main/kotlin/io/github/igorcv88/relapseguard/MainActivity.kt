package io.github.igorcv88.relapseguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.igorcv88.relapseguard.core.AgentMode
import io.github.igorcv88.relapseguard.core.Capability
import io.github.igorcv88.relapseguard.core.Category
import io.github.igorcv88.relapseguard.core.CoverageStatus
import io.github.igorcv88.relapseguard.core.ExperimentalState
import io.github.igorcv88.relapseguard.core.FlowStatus
import io.github.igorcv88.relapseguard.core.PolicyLimits
import io.github.igorcv88.relapseguard.core.ProfileRecognition
import io.github.igorcv88.relapseguard.core.UninstallStage
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val enforcer = Enforcer.get(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen(enforcer) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Enforcer.get(this).reconcileAsync("ui")
    }

    @Composable
    private fun Screen(enforcer: Enforcer) {
        val snap by enforcer.snapshot.collectAsState()
        var confirmStart by remember { mutableStateOf(false) }
        var confirmPermanent by remember { mutableStateOf(false) }
        var confirmDeactivate by remember { mutableStateOf(false) }
        var elapsedTick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(snap.lastReconcileWallMs) {
            elapsedTick = 0
            while (true) {
                delay(TICK_MS)
                elapsedTick += TICK_MS
            }
        }

        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (BuildConfig.EXPERIMENTAL_E2E_BUILD) "RelapseGuard (${BuildConfig.VERSION_NAME})" else "RelapseGuard",
                style = MaterialTheme.typography.headlineSmall,
            )
            StatusCard(snap, elapsedTick)
            snap.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            if (snap.agentMode == AgentMode.ACTIVE && (snap.flow !is FlowStatus.Locked || snap.testPackage != null)) {
                Button(onClick = { confirmStart = true }) {
                    Text("Iniciar proteção agora (${hours(snap.policy.sessionDurationMs)})")
                }
            }
            CoverageCard(snap)
            PolicyCard(snap, enforcer, onRequestPermanent = { confirmPermanent = true })
            DetectorCard(snap, enforcer)
            if (BuildConfig.EXPERIMENTAL_E2E_BUILD) {
                ExperimentalTestCard(snap, enforcer, elapsedTick)
            }
            CoordinatorCard(snap, enforcer)
            if (snap.agentMode == AgentMode.ACTIVE && snap.flow !is FlowStatus.Locked) TestCard(enforcer)
            SystemCard(snap, enforcer, onRequestDeactivate = { confirmDeactivate = true })
        }

        if (confirmStart) {
            AlertDialog(
                onDismissRequest = { confirmStart = false },
                title = { Text("Iniciar proteção?") },
                text = { Text("As categorias da sessão ficam bloqueadas por ${hours(snap.policy.sessionDurationMs)}. Não há cancelamento antecipado.") },
                confirmButton = { TextButton(onClick = { confirmStart = false; enforcer.startManualAsync() }) { Text("Iniciar") } },
                dismissButton = { TextButton(onClick = { confirmStart = false }) { Text("Voltar") } },
            )
        }
        if (confirmPermanent) {
            AlertDialog(
                onDismissRequest = { confirmPermanent = false },
                title = { Text("Bloqueio permanente de relacionamento") },
                text = { Text("Serviços de relacionamento ficam bloqueados também fora das sessões. Instagram permanece livre fora de sessão. Desativar depois exige carência de 48 h.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmPermanent = false
                        enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, datingAlwaysBlocked = true), true)
                    }) { Text("Confirmar") }
                },
                dismissButton = { TextButton(onClick = { confirmPermanent = false }) { Text("Voltar") } },
            )
        }
        if (confirmDeactivate) {
            AlertDialog(
                onDismissRequest = { confirmDeactivate = false },
                title = { Text("Solicitar desativação voluntária?") },
                text = { Text("Depois da carência de 48 h será preciso confirmar o pedido aqui, em até 24 h; sem confirmação ele caduca. Confirmado, o agente remove suas próprias suspensões, placeholders e regras web, depois do fim da sessão que estiver em curso. Você pode cancelar a qualquer momento.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDeactivate = false
                        enforcer.requestAgentDeactivationAsync()
                    }) { Text("Agendar (48 h)") }
                },
                dismissButton = { TextButton(onClick = { confirmDeactivate = false }) { Text("Voltar") } },
            )
        }
    }

    @Composable
    private fun StatusCard(snap: Snapshot, elapsedTick: Long) = Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when {
                snap.agentMode == AgentMode.DEACTIVATED_BY_GRACE -> {
                    Text("DESATIVADO POR CARÊNCIA", style = MaterialTheme.typography.titleLarge)
                    Text("Restrições próprias removidas para manutenção ou desinstalação limpa.")
                }
                BuildConfig.EXPERIMENTAL_E2E_BUILD && snap.experimentalRemainingMs > 0 -> {
                    Text("TESTE EXPERIMENTAL ATIVO (2 MIN)", style = MaterialTheme.typography.titleLarge)
                    Text("Restante: ${duration((snap.experimentalRemainingMs - elapsedTick).coerceAtLeast(0))}")
                    Text("Instagram suspenso temporariamente; política permanente preservada.", style = MaterialTheme.typography.bodySmall)
                }
                snap.flow == null -> Text("Verificando…")
                snap.flow is FlowStatus.Locked -> {
                    Text(if (snap.testPackage != null) "TESTE ATIVO" else "PROTEÇÃO ATIVA", style = MaterialTheme.typography.titleLarge)
                    Text("Restante: ${duration((snap.flow.remainingMs - elapsedTick).coerceAtLeast(0))}")
                    snap.testPackage?.let { Text("Alvo de teste: $it") }
                }
                snap.flow is FlowStatus.Ready -> {
                    Text("PRONTO", style = MaterialTheme.typography.titleLarge)
                    Text(if (snap.flow.blocked.isEmpty()) "Nenhum bloqueio ativo" else "Política ativa: relacionamento bloqueado permanentemente")
                }
            }
            if (snap.applying) {
                Text("Aplicação em andamento: ${snap.applyingStage ?: "reconciliando"}", style = MaterialTheme.typography.bodySmall)
            }
            if (snap.storageFault) {
                Text("Alerta de armazenamento: estado anterior ilegível e preservado. Até a recuperação (exige root), as mudanças são provisórias.", style = MaterialTheme.typography.bodySmall)
            } else if (snap.storageRecovered) {
                Text("Armazenamento recuperado automaticamente a partir da cópia de segurança.", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                when (snap.root) {
                    true -> "Root: disponível"
                    false -> "Root: indisponível"
                    null -> "Root: verificando"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    @Composable
    private fun CoverageCard(snap: Snapshot) = Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Cobertura neste aparelho", style = MaterialTheme.typography.titleMedium)
            Capability.entries.forEach { c ->
                Row { Text("${capability(c)}: ${coverage(snap.coverage.byCapability[c])}") }
            }
            if (snap.targets.isNotEmpty()) HorizontalDivider()
            snap.targets.entries.sortedWith(compareBy({ it.key.userId }, { it.key.packageName })).forEach { (t, st) ->
                Text("usuário ${t.userId} · ${t.packageName} · ${target(st)}", style = MaterialTheme.typography.bodySmall)
            }
            if (snap.placeholders.isNotEmpty()) {
                Text("Instalação bloqueada por placeholder: ${snap.placeholders.sorted().joinToString()}", style = MaterialTheme.typography.bodySmall)
            }
            if (snap.inconclusive.isNotEmpty()) {
                Text("Leitura inconclusiva (nova tentativa agendada): ${snap.inconclusive.sorted().joinToString()}", style = MaterialTheme.typography.bodySmall)
            }
            if (snap.catalogPending > 0) {
                Text("Catálogo: ${snap.catalogPending} identificadores não verificados; apps só entram quando instalados com o ID exato.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun PolicyCard(snap: Snapshot, enforcer: Enforcer, onRequestPermanent: () -> Unit) = Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Política", style = MaterialTheme.typography.titleMedium)
            Text("Duração da sessão (reduções aguardam 48 h)")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PolicyLimits.ALLOWED_SESSION_MS.sorted().forEach { ms ->
                    FilterChip(
                        selected = snap.policy.sessionDurationMs == ms,
                        onClick = {
                            if (ms != snap.policy.sessionDurationMs) {
                                enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, sessionDurationMs = ms), false)
                            }
                        },
                        label = { Text(hours(ms)) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Incluir relacionamento na sessão temporária", Modifier.weight(1f))
                val hasDatingInSession = Category.DATING in snap.policy.sessionScope
                Switch(checked = hasDatingInSession, onCheckedChange = { on ->
                    val nextScope = if (on) setOf(Category.INSTAGRAM, Category.DATING) else setOf(Category.INSTAGRAM)
                    enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, sessionScope = nextScope), false)
                })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Relacionamento sempre bloqueado", Modifier.weight(1f))
                Switch(checked = snap.policy.datingAlwaysBlocked, onCheckedChange = { on ->
                    if (on) onRequestPermanent() else enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, datingAlwaysBlocked = false), false)
                })
            }
            val appStateText = when {
                !snap.policy.datingAlwaysBlocked -> "Política permanente: inativa"
                snap.applying -> "Política permanente: ativa · Aplicação: em andamento (${snap.applyingStage ?: "…"})"
                snap.placeholderFailures.isNotEmpty() -> "Política permanente: ativa · Aplicação: falha parcial (${snap.placeholderFailures.size})"
                else -> "Política permanente: ativa · Aplicação: concluída"
            }
            Text(appStateText, style = MaterialTheme.typography.bodySmall)
            snap.pendingPolicy?.let { p ->
                val remText = snap.pendingGraceRemainingMs?.let { duration(it) } ?: "48 h"
                val estText = snap.pendingGraceRemainingMs?.let {
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(System.currentTimeMillis() + it))
                }
                Text(
                    "Redução agendada: ${hours(p.sessionDurationMs)}" +
                        (if (!p.datingAlwaysBlocked && snap.policy.datingAlwaysBlocked) ", relacionamento fora de sessão liberado" else "") +
                        (if (Category.DATING !in p.sessionScope && Category.DATING in snap.policy.sessionScope) ", escopo reduzido" else "") +
                        (if (!p.detectorDesiredEnabled && snap.policy.detectorDesiredEnabled) ", detector desativado" else "") +
                        " · restante da carência: $remText" + (estText?.let { " (previsão $it)" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { enforcer.cancelPendingPolicyAsync() }) { Text("Cancelar redução pendente") }
            }
        }
    }

    /** C02/C03/C07: perfis conhecidos (só rótulos mascarados) e estado do detector. */
    @Composable
    private fun DetectorCard(snap: Snapshot, enforcer: Enforcer) = Card {
        var raw by remember { mutableStateOf("") }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Detector de perfis (Instagram)", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Detector governado pela política (desativar exige 48 h)", Modifier.weight(1f))
                Switch(checked = snap.policy.detectorDesiredEnabled, onCheckedChange = { on ->
                    enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, detectorDesiredEnabled = on), false)
                })
            }
            val detState = when {
                !snap.policy.detectorDesiredEnabled -> "Detector desativado voluntariamente pela política"
                snap.detectorOnDemand && !snap.detectorEnabled ->
                    "Detector de prontidão: a acessibilidade liga sozinha ao abrir o Instagram e desliga ao sair · religado após desligamento externo ${DetectorStats.guardHeals.get()}x"
                !snap.detectorEnabled -> "Proteção degradada: serviço de acessibilidade desativado externamente"
                DetectorStats.connectedAtElapsed > 0 ->
                    "Detector ativo e conectado · superfície ${DetectorStats.lastSurface} · gatilhos ${DetectorStats.triggers.get()} · " +
                        "menus suprimidos ${DetectorStats.managementMenuSuppressed.get()} · desconexões ${DetectorStats.disconnects.get()} · última decisão ${DetectorStats.lastDecision}"
                else -> "Detector habilitado, aguardando conexão do serviço de acessibilidade"
            }
            Text(detState, style = MaterialTheme.typography.bodySmall)
            if (snap.policy.detectorDesiredEnabled && !snap.detectorEnabled && !snap.detectorOnDemand) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { enforcer.enableDetectorAsync() }) { Text("Ativar (root)") }
                    OutlinedButton(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Acessibilidade") }
                }
            }
            when (snap.profileRecognition) {
                ProfileRecognition.REENROLL -> "Os perfis cadastrados não são mais reconhecidos neste aparelho. Cadastre-os de novo."
                ProfileRecognition.UNVERIFIED -> "Reconhecimento dos perfis ainda não comprovado. Digite cada um de novo em Cadastrar perfil para confirmar."
                ProfileRecognition.VERIFIED, ProfileRecognition.NO_PROFILES -> null
            }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text("Ao abrir perfil ou conversa de um usuário cadastrado, buscá-lo ou focar o compositor de DM, o app volta à tela inicial e inicia a proteção. " +
                "Menus de gerenciamento (excluir/bloquear) são ignorados. O nome é guardado só como resumo criptográfico. Remover exige 48 h.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = raw, onValueChange = { raw = it }, label = { Text("Usuário do Instagram") }, singleLine = true)
            OutlinedButton(enabled = raw.isNotBlank(), onClick = { enforcer.addProfileAsync(raw); raw = "" }) { Text("Cadastrar perfil") }
            snap.profiles.filterNot { it.test }.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, Modifier.weight(1f))
                    val rem = snap.profileGraceRemainingMs[p.id]
                    if (rem != null) {
                        Text("restante ${duration(rem)}", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { enforcer.cancelProfileRemovalAsync(p.id) }) { Text("Cancelar") }
                    } else {
                        TextButton(onClick = { enforcer.requestProfileRemovalAsync(p.id) }) { Text("Remover (48 h)") }
                    }
                }
            }
        }
    }

    /** C3: modo experimental de 2 minutos (presente apenas quando BuildConfig.EXPERIMENTAL_E2E_BUILD == true). */
    @Composable
    private fun ExperimentalTestCard(snap: Snapshot, enforcer: Enforcer, elapsedTick: Long) = Card {
        var profile by remember { mutableStateOf("") }
        val exp = snap.experimentalTest
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Teste real do detector — 2 minutos (experimental)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Usa o mesmo detector de produção no Instagram real com um perfil institucional público (nunca perfil pessoal cadastrado, sem enviar mensagens). " +
                    "Bloqueia o Instagram por 2 min em 1 única execução, desarma automaticamente e preserva o bloqueio permanente de relacionamento.",
                style = MaterialTheme.typography.bodySmall,
            )
            val stateDesc = when (exp.state) {
                ExperimentalState.DISARMED -> "Estado: desarmado"
                ExperimentalState.ARMED -> "Estado: armado para ${exp.targetLabel ?: "-"} (aguardando 1 disparo)"
                ExperimentalState.RUNNING -> "Estado: em execução (${duration((snap.experimentalRemainingMs - elapsedTick).coerceAtLeast(0))})"
            }
            Text(stateDesc, style = MaterialTheme.typography.bodySmall)
            if (exp.state == ExperimentalState.DISARMED) {
                OutlinedTextField(value = profile, onValueChange = { profile = it.trim() }, label = { Text("Perfil institucional público") }, singleLine = true)
                OutlinedButton(enabled = profile.isNotBlank() && snap.flow !is FlowStatus.Locked, onClick = {
                    enforcer.armExperimentalTestAsync(profile)
                    profile = ""
                }) { Text("Armar teste (2 min)") }
            } else if (exp.state == ExperimentalState.ARMED) {
                OutlinedButton(onClick = { enforcer.disarmExperimentalTestAsync() }) { Text("Desarmar") }
            }
            exp.lastMetrics?.let { m ->
                Text(
                    "Última medição · superfície=${m.surface ?: "-"} · contexto=${m.contextKind ?: "-"} · " +
                        "decisão=${m.decisionLatencyMs} ms · início=${m.protectionStartLatencyMs} ms · " +
                        "aplicação=${m.effectiveApplyLatencyMs} ms · restauração=${m.restoreLatencyMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    /** D05/A07: coordenador (MQTT) e pedidos de recuperação à pessoa de confiança. Sem dados pessoais. */
    @Composable
    private fun CoordinatorCard(snap: Snapshot, enforcer: Enforcer) = Card {
        var host by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("8883") }
        var tls by remember { mutableStateOf(true) }
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        var key by remember { mutableStateOf("") }
        val client = SyncClient.get(this@MainActivity)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Coordenador e pessoa de confiança", style = MaterialTheme.typography.titleMedium)
            Text("ID deste aparelho (cadastrar no add-on): ${snap.deviceId}", style = MaterialTheme.typography.bodySmall)
            if (snap.syncConfigured) {
                Text(
                    "Conexão: ${if (client.connected) "conectado" else "desconectado ${client.lastError}"} · " +
                        "pessoa de confiança ${if (snap.custodianPinned) "fixada" else "não definida"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                snap.custodianChangeRemainingMs?.let {
                    Text(
                        if (snap.custodianPinned) {
                            "Troca de pessoa de confiança proposta pelo coordenador: efetiva em ${duration(it)} sem autorização da atual."
                        } else {
                            "Pessoa de confiança em cadastro: passa a valer em ${duration(it)}."
                        },
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!snap.syncConfigured) {
                OutlinedTextField(value = host, onValueChange = { host = it.trim() }, label = { Text("Broker MQTT (host)") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, label = { Text("Porta") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    Text("TLS", Modifier.padding(horizontal = 8.dp))
                    Switch(checked = tls, onCheckedChange = { tls = it })
                }
                OutlinedTextField(value = user, onValueChange = { user = it.trim() }, label = { Text("Usuário do broker") }, singleLine = true)
                OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Senha do broker") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                OutlinedTextField(value = key, onValueChange = { key = it.trim() }, label = { Text("Chave do dispositivo (hex)") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                OutlinedButton(enabled = host.isNotBlank() && port.isNotBlank() && key.length == 64, onClick = {
                    enforcer.configureSyncAsync(SyncConfig(host, port.toInt(), tls, user, pass), key)
                    pass = ""; key = ""
                }) { Text("Salvar") }
            } else {
                Text("Liberações antecipadas exigem a pessoa de confiança (passkey). Sem ela, valem os prazos e a carência de 48 h.",
                    style = MaterialTheme.typography.bodySmall)
                listOf(
                    "end_sessions" to "Encerrar sessão", "cancel_permanent" to "Cancelar bloqueio permanente",
                    "reduce_policy_now" to "Reduzir política agora", "disable_detector" to "Desativar detector",
                    "uninstall_agent" to "Liberar desinstalação", "change_custodian" to "Trocar pessoa de confiança",
                ).forEach { (action, label) ->
                    TextButton(enabled = snap.custodianPinned && snap.pendingRecovery.none { it.second == action },
                        onClick = { enforcer.requestRecoveryAsync(action) }) { Text("Pedir: $label") }
                }
                snap.pendingRecovery.forEach { (_, action) -> Text("Aguardando a pessoa de confiança: $action", style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = { enforcer.configureSyncAsync(null, null) }) { Text("Remover configuração (só fora de sessão)") }
            }
        }
    }

    @Composable
    private fun TestCard(enforcer: Enforcer) = Card {
        var pkg by remember { mutableStateOf("") }
        var minutes by remember { mutableLongStateOf(2L) }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Modo de teste", style = MaterialTheme.typography.titleMedium)
            Text("Suspende somente um app não essencial, fora do catálogo, por poucos minutos. Sem cancelamento.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = pkg, onValueChange = { pkg = it.trim() }, label = { Text("Package ID do app de teste") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PolicyLimits.TEST_SESSION_MS.sorted().forEach { ms ->
                    FilterChip(selected = minutes * 60_000L == ms, onClick = { minutes = ms / 60_000L }, label = { Text("${ms / 60_000L} min") })
                }
            }
            OutlinedButton(enabled = pkg.isNotEmpty(), onClick = { enforcer.startTestAsync(pkg, minutes * 60_000L) }) { Text("Iniciar teste") }
        }
    }

    @Composable
    private fun SystemCard(snap: Snapshot, enforcer: Enforcer, onRequestDeactivate: () -> Unit) = Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sistema e recuperação", style = MaterialTheme.typography.titleMedium)
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                OutlinedButton(onClick = {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                }) { Text("Permitir execução do watchdog em segundo plano") }
            }
            OutlinedButton(onClick = { enforcer.allowExactAlarmsAsync() }) { Text("Permitir expiração pontual (alarme exato via root)") }
            if (!WatchdogService.crossUser(this@MainActivity)) {
                OutlinedButton(onClick = { enforcer.grantCrossUserEventsAsync() }) { Text("Receber eventos de todos os perfis (via root)") }
            }
            val alarms = getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()
            Text(
                "Watchdog: eventos ${EventStats.mode} · todos os perfis ${if (snap.crossUserEvents) "sim" else "não"} · " +
                    "alarme exato ${if (alarms) "sim" else "não"} · bateria ${if (pm.isIgnoringBatteryOptimizations(packageName)) "isenta" else "otimizada"} · " +
                    "backup ${if (snap.backupIntact) "íntegro" else "pendente"} · cofre A10 ${if (snap.vaultOk) "ok (g${snap.vaultGeneration}/e${snap.installEpoch})" else "pendente"} · " +
                    "bloqueio nativo PM ${when { snap.pmUninstallBlocked -> "ativo"; snap.pmUninstallBlockSupported == false -> "não suportado"; else -> "inativo" }} · " +
                    "admin ${if (snap.uninstallProtectionActive) "ativo" else "inativo"} · " +
                    "web QUIC fallback ${if (snap.webQuicFallbackActive) "ativo" else "inativo"} · " +
                    "última verificação ${snap.lastReconcileLatencyMs ?: "-"} ms",
                style = MaterialTheme.typography.bodySmall,
            )
            if (snap.adminDisabledUnexpectedly) {
                Text("Alerta: proteção contra desinstalação foi desativada fora do fluxo autorizado.", style = MaterialTheme.typography.bodySmall)
            }
            if (snap.postReinstallOrphanState) {
                Text("Alerta: estado do cofre inconsistente após reinstalação; verifique limpeza e recuperação legítima.", style = MaterialTheme.typography.bodySmall)
            }
            if (!snap.uninstallProtectionActive && snap.uninstallStage == UninstallStage.PROTECTED) {
                OutlinedButton(onClick = { enforcer.enableUninstallProtectionAsync() }) { Text("Ativar proteção contra desinstalação (Device Admin)") }
            }
            if (snap.userCoverage.isNotEmpty()) {
                Text(
                    "Perfis do aparelho: " + snap.userCoverage.entries.joinToString(" · ") { (u, st) -> "usuário $u ($st)" },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (!snap.crossUserEvents) {
                Text("Outros perfis/usuários: suspensão aplicada por usuário; sem eventos desses perfis, a correção depende da varredura periódica.",
                    style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            when {
                snap.uninstallStage == UninstallStage.UNINSTALL_UNLOCKED -> {
                    Text("Limpeza concluída e verificada — pronto para desinstalar (janela temporária de 15 min).", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { enforcer.cancelOrReactivateAgentAsync() }) { Text("Reativar proteção local") }
                }
                snap.uninstallStage == UninstallStage.READY_TO_CLEAN || snap.agentMode == AgentMode.DEACTIVATED_BY_GRACE -> {
                    Text("Desativação autorizada. Confirme a limpeza ordenada e verificada antes de desinstalar.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { enforcer.prepareUninstallAsync() }) { Text("Preparar para desinstalar") }
                        OutlinedButton(onClick = { enforcer.cancelOrReactivateAgentAsync() }) { Text("Reativar proteção") }
                    }
                }
                snap.deactivationConfirmRemainingMs != null -> {
                    val left = duration(snap.deactivationConfirmRemainingMs)
                    Text(
                        if (snap.deactivationConfirmed) {
                            "Desativação confirmada · vale ao fim da sessão atual, em até $left"
                        } else {
                            "Carência concluída · confirme em até $left ou o pedido caduca"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { enforcer.cancelOrReactivateAgentAsync() }) { Text("Manter proteção") }
                        if (!snap.deactivationConfirmed) {
                            TextButton(onClick = { enforcer.confirmAgentDeactivationAsync() }) { Text("Confirmar desativação") }
                        }
                    }
                }
                snap.deactivationGraceRemainingMs != null -> {
                    Text("Desativação voluntária agendada · restante da carência: ${duration(snap.deactivationGraceRemainingMs)}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { enforcer.cancelOrReactivateAgentAsync() }) { Text("Cancelar desativação") }
                }
                else -> {
                    OutlinedButton(onClick = onRequestDeactivate) { Text("Solicitar desativação do agente (48 h)") }
                }
            }
            OutlinedButton(onClick = { enforcer.reconcileAsync("ui-manual") }) { Text("Verificar agora") }
        }
    }

    private fun capability(c: Capability) = when (c) {
        Capability.EXECUTION -> "Execução de apps"
        Capability.DOWNLOAD -> "Download"
        Capability.INSTALL -> "Instalação"
        Capability.WEB -> "Web"
        Capability.LAN -> "Rede local"
    }

    private fun coverage(s: CoverageStatus?) = when (s) {
        CoverageStatus.IDLE -> "inativo (sem sessão)"
        CoverageStatus.APPLIED -> "aplicado"
        CoverageStatus.PENDING, null -> "pendente"
        CoverageStatus.FAILED -> "falhou"
        CoverageStatus.OFFLINE -> "offline"
        CoverageStatus.DEGRADED -> "parcial"
        CoverageStatus.NOT_SUPPORTED -> "não implementado"
        CoverageStatus.NO_TARGETS -> "sem alvos instalados"
    }

    private fun target(s: TargetState) = when (s) {
        TargetState.SUSPENDED_BY_US -> "suspenso"
        TargetState.SUSPENDED_BY_OTHERS -> "suspenso por terceiros (preservado)"
        TargetState.NOT_SUSPENDED -> "ativo"
        TargetState.REFUSED -> "recusado (protegido)"
    }

    private fun hours(ms: Long) = "${ms / PolicyLimits.HOUR_MS} h"

    private fun duration(ms: Long): String {
        val totalMin = (ms + 59_999) / 60_000
        return if (totalMin >= 60) "${totalMin / 60} h ${totalMin % 60} min" else "$totalMin min"
    }

    private companion object {
        const val TICK_MS = 30_000L
    }
}
