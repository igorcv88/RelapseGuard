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
import io.github.igorcv88.relapseguard.core.Capability
import io.github.igorcv88.relapseguard.core.CoverageStatus
import io.github.igorcv88.relapseguard.core.FlowStatus
import io.github.igorcv88.relapseguard.core.PolicyLimits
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
        var elapsedTick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(snap.lastReconcileWallMs) {
            elapsedTick = 0
            while (true) {
                delay(TICK_MS)
                elapsedTick += TICK_MS
            }
        }

        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("RelapseGuard", style = MaterialTheme.typography.headlineSmall)
            StatusCard(snap, elapsedTick)
            snap.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            if (snap.flow !is FlowStatus.Locked) {
                Button(onClick = { confirmStart = true }) {
                    Text("Iniciar proteção agora (${hours(snap.policy.sessionDurationMs)})")
                }
            }
            CoverageCard(snap)
            PolicyCard(snap, enforcer, onRequestPermanent = { confirmPermanent = true })
            DetectorCard(snap, enforcer)
            CoordinatorCard(snap, enforcer)
            if (snap.flow !is FlowStatus.Locked) TestCard(enforcer)
            SystemCard(snap, enforcer)
        }

        if (confirmStart) {
            AlertDialog(
                onDismissRequest = { confirmStart = false },
                title = { Text("Iniciar proteção?") },
                text = { Text("Instagram e serviços de relacionamento ficam bloqueados por ${hours(snap.policy.sessionDurationMs)}. Não há cancelamento antecipado.") },
                confirmButton = { TextButton(onClick = { confirmStart = false; enforcer.startManualAsync() }) { Text("Iniciar") } },
                dismissButton = { TextButton(onClick = { confirmStart = false }) { Text("Voltar") } },
            )
        }
        if (confirmPermanent) {
            AlertDialog(
                onDismissRequest = { confirmPermanent = false },
                title = { Text("Bloqueio permanente de relacionamento") },
                text = { Text("Serviços de relacionamento ficam bloqueados também fora das sessões. Desativar depois exige carência de 48 h.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmPermanent = false
                        enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, datingAlwaysBlocked = true), true)
                    }) { Text("Confirmar") }
                },
                dismissButton = { TextButton(onClick = { confirmPermanent = false }) { Text("Voltar") } },
            )
        }
    }

    @Composable
    private fun StatusCard(snap: Snapshot, elapsedTick: Long) = Card {
        Column(Modifier.padding(16.dp)) {
            when (val f = snap.flow) {
                null -> Text("Verificando…")
                is FlowStatus.Locked -> {
                    Text(if (snap.testPackage != null) "TESTE ATIVO" else "PROTEÇÃO ATIVA", style = MaterialTheme.typography.titleLarge)
                    Text("Restante: ${duration((f.remainingMs - elapsedTick).coerceAtLeast(0))}")
                    snap.testPackage?.let { Text("Alvo de teste: $it") }
                }
                is FlowStatus.Ready -> {
                    Text("PRONTO", style = MaterialTheme.typography.titleLarge)
                    Text(if (f.blocked.isEmpty()) "Nenhum bloqueio ativo" else "Relacionamento bloqueado permanentemente")
                }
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
                Text("Relacionamento sempre bloqueado", Modifier.weight(1f))
                Switch(checked = snap.policy.datingAlwaysBlocked, onCheckedChange = { on ->
                    if (on) onRequestPermanent() else enforcer.proposePolicyAsync(snap.policy.copy(version = snap.policy.version + 1, datingAlwaysBlocked = false), false)
                })
            }
            snap.pendingPolicy?.let { p ->
                Text(
                    "Redução agendada: ${hours(p.sessionDurationMs)}${if (!p.datingAlwaysBlocked && snap.policy.datingAlwaysBlocked) ", relacionamento fora de sessão liberado" else ""}" +
                        " · previsão ${snap.pendingEffectiveAtMs?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    /** C02/C03/C07: perfis conhecidos (só rótulos mascarados) e estado do detector. */
    @Composable
    private fun DetectorCard(snap: Snapshot, enforcer: Enforcer) = Card {
        var raw by remember { mutableStateOf("") }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Detector de perfis (Instagram)", style = MaterialTheme.typography.titleMedium)
            val detState = when {
                !snap.detectorEnabled -> "Detector desativado: perfis cadastrados não disparam a proteção"
                DetectorStats.connectedAtElapsed > 0 ->
                    "Detector ativo e conectado · gatilhos ${DetectorStats.triggers.get()} · " +
                        "desconexões ${DetectorStats.disconnects.get()} · última decisão ${DetectorStats.lastDecision}"
                else -> "Detector habilitado, aguardando conexão do serviço de acessibilidade"
            }
            Text(detState, style = MaterialTheme.typography.bodySmall)
            if (!snap.detectorEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { enforcer.enableDetectorAsync() }) { Text("Ativar (root)") }
                    OutlinedButton(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Acessibilidade") }
                }
            }
            Text("Ao abrir o perfil ou a conversa de um usuário cadastrado, ou buscá-lo, o app volta à tela inicial e a proteção começa. " +
                "O nome é guardado só como resumo criptográfico; a lista mostra apenas a inicial e o tamanho. Remover exige 48 h.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = raw, onValueChange = { raw = it }, label = { Text("Usuário do Instagram") }, singleLine = true)
            OutlinedButton(enabled = raw.isNotBlank(), onClick = { enforcer.addProfileAsync(raw); raw = "" }) { Text("Cadastrar perfil") }
            snap.profiles.filterNot { it.test }.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, Modifier.weight(1f))
                    val due = snap.profileRemovals[p.id]
                    if (due != null) {
                        Text("remoção ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(due))}", style = MaterialTheme.typography.bodySmall)
                    } else {
                        TextButton(onClick = { enforcer.requestProfileRemovalAsync(p.id) }) { Text("Remover (48 h)") }
                    }
                }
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
                    Text("Troca de pessoa de confiança proposta pelo coordenador: efetiva em ${duration(it)} sem autorização da atual.",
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
    private fun SystemCard(snap: Snapshot, enforcer: Enforcer) = Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sistema", style = MaterialTheme.typography.titleMedium)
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
            // A08: saúde do enforcement.
            val alarms = getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()
            Text(
                "Watchdog: eventos ${EventStats.mode} · todos os perfis ${if (snap.crossUserEvents) "sim" else "não"} · " +
                    "alarme exato ${if (alarms) "sim" else "não"} · bateria ${if (pm.isIgnoringBatteryOptimizations(packageName)) "isenta" else "otimizada"} · " +
                    "última verificação ${snap.lastReconcileLatencyMs ?: "-"} ms",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!snap.crossUserEvents) {
                Text("Outros perfis/usuários: suspensão aplicada por usuário; sem eventos desses perfis, a correção depende da varredura periódica.",
                    style = MaterialTheme.typography.bodySmall)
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
