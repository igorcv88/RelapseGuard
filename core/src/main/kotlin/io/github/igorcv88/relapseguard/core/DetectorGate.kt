package io.github.igorcv88.relapseguard.core

/**
 * C03/B13: decide se o serviço de acessibilidade do detector deve estar ligado agora.
 * Fora dos apps monitorados ele fica desligado (menor privilégio); dentro deles, ligado, mesmo que
 * tenha sido desligado nas configurações do sistema: só a política, com carência, o desativa.
 */
object DetectorGate {
    /**
     * [foreground]: app monitorado em primeiro plano; null = não observável (falha fechada: ligado).
     * [hold]: o harness pede o detector ligado por tempo limitado; nunca contraria a política.
     */
    fun shouldEnable(desired: Boolean, needed: Boolean, foreground: Boolean?, hold: Boolean): Boolean =
        desired && (hold || (needed && foreground != false))
}

/** Edição de `enabled_accessibility_services` que só toca o componente próprio. */
object AccessibilityList {
    private fun items(raw: String?) = raw.orEmpty().split(':').filter { it.isNotEmpty() && it != "null" }

    /** Forma longa (`pkg/pkg.Classe`) e curta (`pkg/.Classe`) são o mesmo componente. */
    private fun canonical(c: String): String {
        val pkg = c.substringBefore('/')
        val cls = c.substringAfter('/', "")
        return (if (cls.startsWith(".")) "$pkg/$pkg$cls" else c).lowercase()
    }

    fun contains(raw: String?, component: String) = items(raw).any { canonical(it) == canonical(component) }

    fun with(raw: String?, component: String): String =
        if (contains(raw, component)) raw.orEmpty() else (items(raw) + component).joinToString(":")

    fun without(raw: String?, component: String): String =
        items(raw).filterNot { canonical(it) == canonical(component) }.joinToString(":")
}

/** Último estado de cada app monitorado, a partir de eventos retomada/pausa em ordem cronológica. */
class ForegroundTracker(private val monitored: Set<String>) {
    private val resumed = HashSet<String>()

    val active: Boolean get() = resumed.isNotEmpty()

    fun onEvent(pkg: String?, isResume: Boolean) {
        if (pkg == null || pkg !in monitored) return
        if (isResume) resumed += pkg else resumed -= pkg
    }

    fun reset() = resumed.clear()
}
