package io.github.igorcv88.relapseguard

import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.PmOutput
import io.github.igorcv88.relapseguard.core.WebRules
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Helper KernelSU com operações tipadas. Não existe API de shell genérico: cada método monta
 * um comando fixo e os únicos parâmetros variáveis são package IDs validados por regex, ids
 * numéricos e arquivos do próprio app. Nada aqui lê ou registra conteúdo de apps.
 */
class RootGateway(private val ownPackage: String) {
    class RootUnavailable(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    /**
     * Resultado de observação. [suspended] e [versionNames] só contêm pacotes lidos até o fim
     * (marcador final presente); [inconclusive] lista os que não puderam ser confirmados.
     */
    data class Observation(
        val suspended: Map<PackageTarget, Boolean>,
        val versionNames: Map<String, String?>,
        val inconclusive: Set<String>,
    )

    /** Usuário Android -> pacotes instalados. Uma chamada para todos os usuários. */
    fun inventory(): Map<Int, Set<String>> {
        val out = run(
            "for u in \$(pm list users | sed -n 's/.*UserInfo{\\([0-9]*\\):.*/\\1/p'); do " +
                "echo \"@@user \$u\"; cmd package list packages --user \"\$u\" && echo \"@@ok \$u\"; done",
        )
        val result = LinkedHashMap<Int, MutableSet<String>>()
        val complete = HashSet<Int>()
        var current: MutableSet<String>? = null
        for (line in out.lineSequence()) {
            when {
                line.startsWith("@@user ") -> current = result.getOrPut(line.removePrefix("@@user ").trim().toInt()) { mutableSetOf() }
                line.startsWith("@@ok ") -> complete += line.removePrefix("@@ok ").trim().toInt()
                else -> current?.addAll(PmOutput.packages(line))
            }
        }
        if (result.isEmpty()) throw RootUnavailable("no users listed")
        // Perfil cuja listagem falhou (ex.: indisponível) fica fora; não é tratado como vazio.
        return result.filterKeys { it in complete }
    }

    fun observe(targets: Set<PackageTarget>, extraPackages: Set<String> = emptySet()): Observation {
        val pkgs = (targets.map { it.packageName } + extraPackages).toSortedSet()
        if (pkgs.isEmpty()) return Observation(emptyMap(), emptyMap(), emptySet())
        pkgs.forEach { require(PackageTarget.PACKAGE.matches(it)) }
        val out = run(
            pkgs.joinToString("; ") {
                "echo '@@pkg $it'; { dumpsys package $it || echo '@@fail'; } | grep -E '^( +(User [0-9]+:|versionName=)|@@fail)'; echo '@@end $it'"
            },
        )
        val byPkg = HashMap<String, StringBuilder>()
        val ended = HashSet<String>()
        val failed = HashSet<String>()
        var currentPkg: String? = null
        for (line in out.lineSequence()) {
            val pkg = currentPkg
            when {
                line.startsWith("@@pkg ") -> currentPkg = line.removePrefix("@@pkg ").trim().also { byPkg[it] = StringBuilder() }
                line.startsWith("@@end ") -> {
                    ended += line.removePrefix("@@end ").trim()
                    currentPkg = null
                }
                pkg == null -> Unit
                line.startsWith("@@fail") -> failed += pkg
                else -> byPkg.getValue(pkg).appendLine(line)
            }
        }
        val ok = pkgs.filter { it in ended && it !in failed }.toSet()
        // Pacote sem linha do usuário foi lido e não está instalado nele: observado como livre.
        val suspended = targets.filter { it.packageName in ok }.associateWith { t ->
            PmOutput.userStates(byPkg.getValue(t.packageName).toString())[t.userId]?.let { it.installed && it.suspended } ?: false
        }
        val names = ok.associateWith { PmOutput.versionName(byPkg.getValue(it).toString()) }
        return Observation(suspended, names, pkgs - ok)
    }

    fun suspend(targets: Set<PackageTarget>) = setSuspended(targets, true)

    fun unsuspend(targets: Set<PackageTarget>) = setSuspended(targets, false)

    data class PlaceholderInstallResult(
        val installedUser0: Boolean,
        val secondaryStatus: Map<Int, String> = emptyMap(),
    )

    /** Instala um placeholder assinado pelo app para todos os usuários. */
    fun installPlaceholder(apk: File, packageName: String): Boolean =
        installPlaceholderForUsers(apk, packageName, emptyList()).installedUser0

    /**
     * B04/B07: instala o placeholder no usuário 0 e projeta para perfis secundários ativos
     * (ex.: Pasta Segura / usuário 150) via `install-existing --user <uid>`, registrando se o
     * container aceitou ou recusou a projeção (sem mascarar limitação Knox).
     */
    fun installPlaceholderForUsers(apk: File, packageName: String, secondaryUsers: List<Int>): PlaceholderInstallResult {
        require(PackageTarget.PACKAGE.matches(packageName) && packageName != ownPackage)
        require(apk.canonicalPath.contains("/$ownPackage/") && apk.name.matches(Regex("^ph-[A-Za-z0-9_.]+\\.apk$")))
        val tmp = "/data/local/tmp/rg-${apk.name}"
        val out = run("cat '${apk.canonicalPath}' > '$tmp' && chmod 644 '$tmp' && cmd package install --user all '$tmp'; rm -f '$tmp'")
        val ok0 = out.lineSequence().any { it.trim() == "Success" }
        if (!ok0 || secondaryUsers.isEmpty()) return PlaceholderInstallResult(ok0)
        val sec = LinkedHashMap<Int, String>()
        secondaryUsers.filter { it > 0 }.forEach { uid ->
            val proj = runCatching { run("cmd package install-existing --user $uid $packageName") }.getOrDefault("")
            sec[uid] = when {
                "installed for user" in proj.lowercase() || proj.lineSequence().any { it.trim() == "Success" } -> "projected"
                else -> "platform_restricted"
            }
        }
        return PlaceholderInstallResult(true, sec)
    }

    /** Remove um pacote somente se o versionName observado for o marcador do placeholder. */
    fun removePlaceholder(packageName: String, marker: String): Boolean {
        require(PackageTarget.PACKAGE.matches(packageName) && packageName != ownPackage)
        val out = run(
            "if dumpsys package $packageName | grep -qE '^ +versionName=$marker\$'; then cmd package uninstall $packageName; fi",
        )
        return out.lineSequence().any { it.trim() == "Success" }
    }

    /** Resultado da aplicação das regras web por família (iptables = IPv4, ip6tables = IPv6). */
    data class WebState(val ok: Boolean, val ruleCounts: Map<String, Int>, val hits: Long)

    /**
     * Recria a cadeia própria `rg_web` com as regras de [io.github.igorcv88.relapseguard.core.WebRules]
     * e garante o salto no topo do OUTPUT. Só toca a cadeia própria e o salto para ela.
     */
    fun applyWebRules(rules: List<String>): Boolean {
        val chain = WebRules.CHAIN
        val out = run(
            FAMILIES.joinToString("; ") { t ->
                "{ $t -w -N $chain 2>/dev/null; $t -w -F $chain && " +
                    rules.joinToString("") { r -> "$t -w -A $chain $r && " } +
                    "{ $t -w -C OUTPUT -j $chain || $t -w -I OUTPUT 1 -j $chain; } && echo '@@ok $t'; }"
            },
        )
        return FAMILIES.all { t -> out.lineSequence().any { it.trim() == "@@ok $t" } }
    }

    /** Remove o salto e a cadeia própria. Idempotente. */
    fun clearWebRules() {
        val chain = WebRules.CHAIN
        run(FAMILIES.joinToString("; ") { t -> "while $t -w -D OUTPUT -j $chain; do :; done; $t -w -F $chain; $t -w -X $chain; true" })
    }

    /** Estado observado: regras na cadeia, salto presente e pacotes casados (contadores do kernel). */
    fun webState(): WebState {
        val chain = WebRules.CHAIN
        val out = run(
            FAMILIES.joinToString("; ") { t ->
                "echo '@@fam $t'; $t -w -C OUTPUT -j $chain && echo '@@jump'; $t -w -S $chain | grep -c '^-A '; " +
                    "echo @@hits; $t -w -L $chain -v -n -x | awk 'NR>2{s+=\$1} END{print s+0}'"
            },
        )
        val counts = HashMap<String, Int>()
        val jumps = HashSet<String>()
        var hits = 0L
        var fam: String? = null
        var expectHits = false
        for (line in out.lineSequence().map { it.trim() }) {
            when {
                line.startsWith("@@fam ") -> fam = line.removePrefix("@@fam ")
                line == "@@jump" -> fam?.let { jumps += it }
                line == "@@hits" -> expectHits = true
                expectHits -> {
                    hits += line.toLongOrNull() ?: 0
                    expectHits = false
                }
                line.toIntOrNull() != null -> fam?.let { counts[it] = line.toInt() }
            }
        }
        return WebState(jumps.containsAll(FAMILIES), counts, hits)
    }

    /** Abandona uma sessão do PackageInstaller (id numérico). Root é aceito como dono. */
    fun abandonSession(sessionId: Int): Boolean {
        require(sessionId > 0)
        return run("cmd package install-abandon $sessionId").lineSequence().any { it.trim() == "Success" }
    }

    /** Permite alarmes exatos para expiração pontual. Afeta só este app. */
    fun allowExactAlarms() {
        run("appops set $ownPackage SCHEDULE_EXACT_ALARM allow")
    }

    /**
     * Acrescenta o serviço do detector a `enabled_accessibility_services` sem remover os demais.
     * Recusa listas com caracteres fora do formato de componente (evita interpretação pelo shell).
     */
    fun enableAccessibilityService(component: String): Boolean {
        val cur = run("settings get secure enabled_accessibility_services").trim()
        val list = if (cur.isEmpty() || cur == "null") emptyList() else cur.split(':').filter { it.isNotEmpty() }
        if (list.any { !COMPONENT.matches(it) } || !COMPONENT.matches(component)) return false
        if (list.none { it.equals(component, true) }) {
            run("settings put secure enabled_accessibility_services '${(list + component).joinToString(":")}'")
        }
        run("settings put secure accessibility_enabled 1")
        return true
    }

    /** A07: remove só o serviço do detector, preservando os demais serviços de acessibilidade. */
    fun disableAccessibilityService(component: String): Boolean {
        val cur = run("settings get secure enabled_accessibility_services").trim()
        val list = if (cur.isEmpty() || cur == "null") emptyList() else cur.split(':').filter { it.isNotEmpty() }
        if (list.any { !COMPONENT.matches(it) }) return false
        val rest = list.filterNot { it.equals(component, true) }
        if (rest.size != list.size) {
            run(if (rest.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services '${rest.joinToString(":")}'")
        }
        return true
    }

    /** Permissão de desenvolvimento que deixa o watchdog receber eventos de pacotes de todos os perfis. */
    fun grantCrossUserEvents() {
        run("pm grant $ownPackage android.permission.INTERACT_ACROSS_USERS")
    }

    private fun setSuspended(targets: Set<PackageTarget>, suspended: Boolean) {
        val verb = if (suspended) "suspend" else "unsuspend"
        targets.groupBy { it.userId }.forEach { (user, list) ->
            require(list.none { it.packageName == ownPackage }) { "refusing own package" }
            run("cmd package $verb --user $user ${list.joinToString(" ") { it.packageName }}")
        }
    }

    private fun run(command: String): String {
        val p = try {
            // stderr descartado no próprio shell root: evita bloqueio de pipe e mantém a saída parseável.
            ProcessBuilder("su", "-c", "( $command ) 2>/dev/null").start()
        } catch (e: java.io.IOException) {
            throw RootUnavailable("su not available: ${e.javaClass.simpleName}", e)
        }
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            throw RootUnavailable("root command timed out")
        }
        if (p.exitValue() != 0 && out.isBlank()) throw RootUnavailable("root denied or command failed (${p.exitValue()})")
        return out
    }

    companion object {
        private const val TIMEOUT_S = 60L
        val FAMILIES = listOf("iptables", "ip6tables")
        private val COMPONENT = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.\\$]+$")
    }
}
