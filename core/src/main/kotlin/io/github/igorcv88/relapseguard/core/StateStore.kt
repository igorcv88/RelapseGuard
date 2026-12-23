package io.github.igorcv88.relapseguard.core

/** Um arquivo de estado. [read] e [write] lançam em falha. */
interface StateSlot {
    fun exists(): Boolean
    fun read(): String
    fun write(raw: String)

    /** Guarda o conteúdo atual à parte, sem apagá-lo. */
    fun setAside()
}

/**
 * Carga e gravação do estado com espelho. Invariante: um estado ilegível nunca é substituído por um
 * estado vazio. Enquanto nada for legível, tudo fica num estado provisório em memória, com política
 * restritiva, até o conteúdo voltar a ser lido, o cofre ser restaurado ([restore]) ou a perda ser
 * comprovada ([adoptProvisional]).
 */
class StateStore(
    private val primary: StateSlot,
    private val backup: StateSlot,
    private val newDeviceId: () -> String,
    private val warn: (String) -> Unit = {},
) {
    @Volatile var recovered: Boolean = false
        private set
    @Volatile var fault: Boolean = false
        private set
    private var lastGood: PersistedState? = null
    private var provisional: PersistedState? = null

    fun hasState(): Boolean = primary.exists() || backup.exists()

    fun backupIntact(): Boolean = backup.exists() && decode(backup) != null

    @Synchronized
    fun load(): PersistedState {
        decode(primary)?.let { return loaded(it) }
        val fallback = decode(backup) ?: lastGood
        if (fallback != null) {
            recovered = true
            runCatching { primary.write(StateCodec.encode(fallback)) }.onFailure { warn("primary rewrite failed") }
            return loaded(fallback)
        }
        if (!hasState() && provisional == null) return PersistedState(deviceId = newDeviceId()).also(::persist)
        fault = true
        return provisional ?: PersistedState(
            deviceId = newDeviceId(),
            policy = Policy(version = 1, datingAlwaysBlocked = true),
        ).also { provisional = it }
    }

    /** Durante a falha, altera só o estado provisório. */
    @Synchronized
    fun save(state: PersistedState) {
        if (fault) provisional = state else persist(state)
    }

    /** Substitui o conteúdo por um estado autenticado do cofre e encerra a falha. */
    @Synchronized
    fun restore(state: PersistedState) {
        if (fault) setAsideBoth()
        persist(state)
        provisional = null
        fault = false
    }

    /** Sem nenhuma fonte recuperável: o provisório passa a valer; o conteúdo ilegível fica guardado à parte. */
    @Synchronized
    fun adoptProvisional() {
        if (fault) restore(load())
    }

    private fun loaded(s: PersistedState): PersistedState {
        val p = provisional
        fault = false
        provisional = null
        val next = if (p != null) LateRestore.mergeProvisional(s, p).also(::persist) else s
        lastGood = next
        return next
    }

    private fun persist(state: PersistedState) {
        val raw = StateCodec.encode(state)
        primary.write(raw)
        lastGood = state
        runCatching { backup.write(raw) }.onFailure { warn("backup write failed") }
    }

    private fun setAsideBoth() = listOf(primary, backup).filter { it.exists() }.forEach { slot ->
        runCatching { slot.setAside() }.onFailure { warn("set aside failed") }
    }

    private fun decode(slot: StateSlot): PersistedState? {
        if (!slot.exists()) return null
        return runCatching { StateCodec.decode(slot.read()) }
            .onFailure { warn("state unreadable: ${it.javaClass.simpleName}") }
            .getOrNull()
    }
}
