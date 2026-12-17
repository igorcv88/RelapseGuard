package io.github.igorcv88.relapseguard

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.igorcv88.relapseguard.core.CandidateExtractor
import io.github.igorcv88.relapseguard.core.ContextKind
import io.github.igorcv88.relapseguard.core.ContextSignal
import io.github.igorcv88.relapseguard.core.Decision

/**
 * C03: monitor de contexto. Só recebe eventos dos pacotes declarados em
 * `res/xml/context_monitor.xml` (Instagram e a fixture social de laboratório). Lê apenas
 * rótulos curtos do topo da janela (cabeçalho de perfil ou conversa) e o campo de busca focado,
 * converte em candidatos normalizados e entrega ao motor de risco local (C06: sem IA, sem rede).
 * Nada do texto é persistido, enviado ou registrado. No gatilho, volta à tela inicial e o
 * Enforcer inicia a sessão.
 */
class ContextMonitor : AccessibilityService() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var pending = false

    override fun onServiceConnected() {
        thread = HandlerThread("rg-context").apply { start() }
        handler = Handler(thread.looper)
        DetectorStats.connectedAtElapsed = SystemClock.elapsedRealtime()
        Enforcer.get(this).reconcileAsync("detector-connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        DetectorStats.events.incrementAndGet()
        val pkg = event.packageName?.toString() ?: return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> ContextKind.SEARCH.also { DetectorStats.textEvents.incrementAndGet() }
            else -> ContextKind.HEADER
        }
        val t0 = SystemClock.elapsedRealtime()
        // Agrupa rajadas de eventos de conteúdo: uma leitura por intervalo curto.
        if (kind == ContextKind.HEADER) {
            if (pending) return
            pending = true
            handler.postDelayed({ pending = false; inspect(pkg, kind, t0) }, DEBOUNCE_MS)
        } else {
            handler.post { inspect(pkg, kind, t0) }
        }
    }

    private fun inspect(pkg: String, kind: ContextKind, t0: Long) {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        val windowKey = "$pkg:${root.windowId}:${kind.name}"
        val labels = if (kind == ContextKind.SEARCH) focusedSearch(root) else headerLabels(root)
        val candidates = CandidateExtractor.fromLabels(labels)
        if (candidates.isEmpty()) return
        DetectorStats.signals.incrementAndGet()
        if (kind == ContextKind.SEARCH) DetectorStats.searchSignals.incrementAndGet()
        val decision = Enforcer.get(this).evaluateRisk(ContextSignal(pkg, kind, candidates, windowKey, SystemClock.elapsedRealtime()))
        DetectorStats.lastDecisionLatencyMs.set(SystemClock.elapsedRealtime() - t0)
        when (decision) {
            is Decision.Trigger -> {
                DetectorStats.lastDecision = "trigger:${decision.kind.name.lowercase()}"
                if (decision.test) DetectorStats.testTriggers.incrementAndGet() else DetectorStats.triggers.incrementAndGet()
                performGlobalAction(GLOBAL_ACTION_HOME)
                Enforcer.get(this).onRiskTriggerAsync(decision, t0)
            }
            is Decision.Duplicate -> {
                DetectorStats.lastDecision = "duplicate"
                DetectorStats.duplicates.incrementAndGet()
                if (decision.act) performGlobalAction(GLOBAL_ACTION_HOME)
            }
            is Decision.Observed -> {
                // Validação na versão real do app com perfil de teste: nenhuma ação.
                DetectorStats.lastDecision = "observed:${decision.kind.name.lowercase()}"
                DetectorStats.observed.incrementAndGet()
            }
            Decision.None -> DetectorStats.lastDecision = "none"
        }
    }

    private fun focusedSearch(root: AccessibilityNodeInfo): List<String> {
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return emptyList()
        return if (f.isEditable && !f.isPassword) listOfNotNull(f.text?.toString()) else emptyList()
    }

    /** Rótulos não editáveis no quarto superior da janela, com limite de nós visitados. */
    private fun headerLabels(root: AccessibilityNodeInfo): List<String> {
        val window = Rect().also(root::getBoundsInScreen)
        val limit = window.top + window.height() / 4
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        val r = Rect()
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val n = queue.removeFirst()
            visited++
            n.getBoundsInScreen(r)
            if (r.top > limit) continue
            if (!n.isEditable && n.isVisibleToUser) {
                n.text?.toString()?.let(out::add)
                n.contentDescription?.toString()?.let(out::add)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return out
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (::thread.isInitialized) thread.quitSafely()
        DetectorStats.connectedAtElapsed = 0
        super.onDestroy()
    }

    companion object {
        private const val DEBOUNCE_MS = 150L
        private const val MAX_NODES = 400
        const val LAB_SOCIAL = "io.github.igorcv88.relapseguard.lab.social"

        fun component(pkg: String) = "$pkg/${ContextMonitor::class.java.name}"
    }
}
