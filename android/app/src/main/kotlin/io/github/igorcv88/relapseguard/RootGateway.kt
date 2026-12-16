package io.github.igorcv88.relapseguard

import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.PmOutput
import java.util.concurrent.TimeUnit

/**
 * Helper KernelSU com operações tipadas. Não existe API de shell genérico: cada método monta
 * um comando fixo e os únicos parâmetros variáveis são [PackageTarget] (validado por regex no
 * construtor) e ids numéricos. Nada aqui lê ou registra conteúdo de apps.
 */
class RootGateway(private val ownPackage: String) {
    class RootUnavailable(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    /** Usuário Android -> pacotes instalados. Uma chamada para todos os usuários. */
    fun inventory(): Map<Int, Set<String>> {
        val out = run(
            "for u in \$(pm list users | sed -n 's/.*UserInfo{\\([0-9]*\\):.*/\\1/p'); do " +
                "echo \"@@user \$u\"; cmd package list packages --user \"\$u\"; done",
        )
        val result = LinkedHashMap<Int, MutableSet<String>>()
        var current: MutableSet<String>? = null
        for (line in out.lineSequence()) {
            if (line.startsWith("@@user ")) {
                current = result.getOrPut(line.removePrefix("@@user ").trim().toInt()) { mutableSetOf() }
            } else {
                current?.addAll(PmOutput.packages(line))
            }
        }
        if (result.isEmpty()) throw RootUnavailable("no users listed")
        return result
    }

    /** Estado real de suspensão. Alvos ausentes do dumpsys são observados como não suspensos. */
    fun observe(targets: Set<PackageTarget>): Map<PackageTarget, Boolean> {
        if (targets.isEmpty()) return emptyMap()
        val pkgs = targets.map { it.packageName }.toSortedSet()
        val out = run(pkgs.joinToString("; ") { "echo '@@pkg $it'; dumpsys package $it | grep -E '^ +User [0-9]+:'" })
        val byPkg = HashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in out.lineSequence()) {
            if (line.startsWith("@@pkg ")) {
                current = byPkg.getOrPut(line.removePrefix("@@pkg ").trim()) { StringBuilder() }
            } else {
                current?.appendLine(line)
            }
        }
        // Sem o marcador do pacote a leitura falhou: o alvo fica fora do resultado (não observado).
        return targets.filter { byPkg.containsKey(it.packageName) }.associateWith { t ->
            PmOutput.userStates(byPkg.getValue(t.packageName).toString())[t.userId]?.let { it.installed && it.suspended } ?: false
        }
    }

    fun suspend(targets: Set<PackageTarget>) = setSuspended(targets, true)

    fun unsuspend(targets: Set<PackageTarget>) = setSuspended(targets, false)

    /** Permite alarmes exatos para expiração pontual. Afeta só este app. */
    fun allowExactAlarms() {
        run("appops set $ownPackage SCHEDULE_EXACT_ALARM allow")
    }

    fun isRoot(): Boolean = try {
        run("id -u").trim() == "0"
    } catch (_: RootUnavailable) {
        false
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

    private companion object {
        const val TIMEOUT_S = 30L
    }
}
