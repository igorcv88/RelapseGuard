package io.github.igorcv88.relapseguard.core

/**
 * B13: espera pelo retorno do root. Em aparelhos cujo root não sobrevive ao boot (KernelSU carregado
 * depois do sistema), nenhum broadcast avisa que ele voltou. A sondagem é curta nos primeiros minutos
 * e depois espaçada; só existe enquanto o root estiver ausente.
 */
object RootRetry {
    const val FAST_MS = 15_000L
    const val SLOW_MS = 60_000L
    const val FAST_ATTEMPTS = 20

    /** Atraso antes da próxima sondagem, dado o número de falhas consecutivas já observadas. */
    fun delayMs(misses: Int): Long = if (misses < FAST_ATTEMPTS) FAST_MS else SLOW_MS
}

/**
 * A10: restauração do cofre adiada porque o root faltava na partida. O estado do cofre prevalece, mas
 * nenhuma restrição criada localmente nesse intervalo é perdida: sessões e bloqueio permanente se somam.
 */
object LateRestore {
    /**
     * Estado provisório de uma falha de leitura: só as sessões iniciadas nesse intervalo se somam. A
     * política provisória é um padrão restritivo, não uma escolha do dono, e não substitui a recuperada.
     */
    fun mergeProvisional(recovered: PersistedState, provisional: PersistedState): PersistedState =
        merge(recovered, provisional.copy(policy = recovered.policy))

    fun merge(vault: PersistedState, local: PersistedState): PersistedState {
        val known = vault.engine.sessions.map { it.event.sessionId }.toSet()
        return vault.copy(
            engine = vault.engine.copy(
                sessions = vault.engine.sessions + local.engine.sessions.filter { it.event.sessionId !in known },
                seenEvents = vault.engine.seenEvents + local.engine.seenEvents,
            ),
            policy = vault.policy.copy(datingAlwaysBlocked = vault.policy.datingAlwaysBlocked || local.policy.datingAlwaysBlocked),
            testTargets = vault.testTargets + local.testTargets,
            testDomains = vault.testDomains + local.testDomains,
        )
    }
}
