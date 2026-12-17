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
    private var lastWindowClass: String? = null

    override fun onServiceConnected() {
        thread = HandlerThread("rg-context").apply { start() }
        handler = Handler(thread.looper)
        DetectorStats.connectedAtElapsed = SystemClock.elapsedRealtime()
        Enforcer.get(this).reconcileAsync("detector-connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        DetectorStats.events.incrementAndGet()
        val pkg = event.packageName?.toString() ?: return
        if (pkg != LAB_SOCIAL) DetectorStats.igEvents.incrementAndGet()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString()
            if (cls != null && cls != lastWindowClass) {
                lastWindowClass = cls
                invalidate(pkg)
            }
        }
        val t0 = SystemClock.elapsedRealtime()
        val (kind, eventTexts) = classifyEvent(event)
        if (kind == ContextKind.HEADER) {
            if (pending) return
            pending = true
            handler.postDelayed({ pending = false; inspect(pkg, kind, emptyList(), t0) }, DEBOUNCE_MS)
        } else {
            handler.post { inspect(pkg, kind, eventTexts, t0) }
        }
    }

    private fun classifyEvent(event: AccessibilityEvent): Pair<ContextKind, List<String>> {
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && type != AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            return ContextKind.HEADER to emptyList()
        }
        val src = event.source
        if (isComposerNode(src)) return ContextKind.COMPOSE to emptyList()
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            DetectorStats.textEvents.incrementAndGet()
            val texts = extractEventTexts(event, src)
            return ContextKind.SEARCH to texts
        }
        return ContextKind.HEADER to emptyList()
    }

    private fun isComposerNode(src: AccessibilityNodeInfo?): Boolean {
        if (src == null || src.isPassword) return false
        val viewId = src.viewIdResourceName?.lowercase().orEmpty()
        if ("search" in viewId) return false
        if ("composer" in viewId || "message" in viewId) return true
        if (!src.isEditable) return false
        val root = rootInActiveWindow ?: return false
        val win = Rect().also(root::getBoundsInScreen)
        val r = Rect().also(src::getBoundsInScreen)
        return win.height() > 0 && r.top >= win.top + win.height() / 2
    }

    private fun extractEventTexts(event: AccessibilityEvent, src: AccessibilityNodeInfo?): List<String> {
        if (event.isPassword || src?.isPassword == true) return emptyList()
        val out = ArrayList<String>(2)
        val joined = event.text.joinToString(" ").trim()
        if (joined.isNotEmpty() && joined.length <= MAX_EVENT_TEXT) out.add(joined)
        val srcText = src?.takeIf { it.isEditable && !it.isPassword }?.text?.toString()?.trim().orEmpty()
        if (srcText.isNotEmpty() && srcText.length <= MAX_EVENT_TEXT && srcText != joined) out.add(srcText)
        return out
    }

    private fun inspect(pkg: String, kind: ContextKind, eventTexts: List<String>, t0: Long) {
        val root = rootInActiveWindow ?: return
        val isRealIg = pkg != LAB_SOCIAL
        if (root.packageName?.toString() != pkg) {
            if (isRealIg) DetectorStats.igRootMismatch.incrementAndGet()
            return
        }
        val windowKey = "$pkg:${root.windowId}:${kind.name}"
        val labels = if (kind == ContextKind.SEARCH) eventTexts + focusedSearch(root) else headerLabels(root, isRealIg)
        val candidates = CandidateExtractor.fromLabels(labels)
        if (candidates.isEmpty()) {
            if (isRealIg) DetectorStats.igEmptyCandidates.incrementAndGet()
            if (kind == ContextKind.HEADER) invalidate(pkg)
            return
        }
        recordSignal(kind)
        val decision = Enforcer.get(this).evaluateRisk(ContextSignal(pkg, kind, candidates, windowKey, SystemClock.elapsedRealtime()))
        DetectorStats.lastDecisionLatencyMs.set(SystemClock.elapsedRealtime() - t0)
        handleDecision(pkg, kind, decision, t0)
    }

    private fun recordSignal(kind: ContextKind) {
        DetectorStats.signals.incrementAndGet()
        when (kind) {
            ContextKind.HEADER -> DetectorStats.headerSignals.incrementAndGet()
            ContextKind.SEARCH -> DetectorStats.searchSignals.incrementAndGet()
            ContextKind.COMPOSE -> DetectorStats.composeSignals.incrementAndGet()
        }
    }

    private fun handleDecision(pkg: String, kind: ContextKind, decision: Decision, t0: Long) {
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
                val k = decision.kind.name.lowercase()
                DetectorStats.lastDecision = "observed:$k"
                DetectorStats.lastObservedKind = k
                DetectorStats.observed.incrementAndGet()
                when (decision.kind) {
                    ContextKind.HEADER -> DetectorStats.observedHeader.incrementAndGet()
                    ContextKind.SEARCH -> DetectorStats.observedSearch.incrementAndGet()
                    ContextKind.COMPOSE -> DetectorStats.observedCompose.incrementAndGet()
                }
            }
            Decision.None -> {
                DetectorStats.lastDecision = "none"
                if (kind == ContextKind.HEADER) invalidate(pkg)
            }
        }
    }

    private fun invalidate(pkg: String) {
        val cleared = Enforcer.get(this).invalidateRiskContext(pkg)
        if (cleared > 0) DetectorStats.contextInvalidations.addAndGet(cleared)
    }

    private fun focusedSearch(root: AccessibilityNodeInfo): List<String> {
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return emptyList()
        return if (f.isEditable && !f.isPassword) listOfNotNull(f.text?.toString()) else emptyList()
    }

    /**
     * Rótulos não editáveis na faixa superior da janela (barra de ações/cabeçalho de perfil ou
     * conversa, ~1/6 superior), ignorando listas roláveis (feed, stories, resultados de busca)
     * para evitar falsos positivos sem bloquear ViewPager de navegação entre telas.
     */
    private fun headerLabels(root: AccessibilityNodeInfo, isRealIg: Boolean): List<String> {
        val window = Rect().also(root::getBoundsInScreen)
        val limit = window.top + window.height() / HEADER_BAND_DIVISOR
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        val r = Rect()
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val n = queue.removeFirst()
            visited++
            if (isContentList(n)) continue
            n.getBoundsInScreen(r)
            if (r.top > limit || r.bottom <= window.top) continue
            if (!n.isEditable && n.isVisibleToUser) {
                n.text?.toString()?.let(out::add)
                n.contentDescription?.toString()?.let(out::add)
            }
            enqueueChildren(n, queue)
        }
        if (visited >= MAX_NODES && isRealIg) DetectorStats.igNodesLimitHit.incrementAndGet()
        return out
    }

    private fun isContentList(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return "RecyclerView" in cls || "ListView" in cls || "GridView" in cls || "HorizontalScrollView" in cls
    }

    private fun enqueueChildren(parent: AccessibilityNodeInfo, queue: ArrayDeque<AccessibilityNodeInfo>) {
        val scrollable = ArrayList<AccessibilityNodeInfo>()
        for (i in 0 until parent.childCount) {
            val child = parent.getChild(i) ?: continue
            if (isContentList(child)) continue
            if (child.isScrollable) scrollable.add(child) else queue.add(child)
        }
        queue.addAll(scrollable)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (::thread.isInitialized) thread.quitSafely()
        DetectorStats.connectedAtElapsed = 0
        DetectorStats.disconnects.incrementAndGet()
        runCatching { Enforcer.get(this).reconcileAsync("detector-disconnected") }
        super.onDestroy()
    }

    companion object {
        private const val DEBOUNCE_MS = 150L
        private const val MAX_NODES = 600
        private const val MAX_EVENT_TEXT = 64
        private const val HEADER_BAND_DIVISOR = 6
        const val LAB_SOCIAL = "io.github.igorcv88.relapseguard.lab.social"

        fun component(pkg: String) = "$pkg/${ContextMonitor::class.java.name}"
    }
}
