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
import io.github.igorcv88.relapseguard.core.EventHint
import io.github.igorcv88.relapseguard.core.InstagramSurface
import io.github.igorcv88.relapseguard.core.ScreenSnapshot
import io.github.igorcv88.relapseguard.core.SurfaceClassifier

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
        DetectorStats.guardEnabledAt.takeIf { it > 0 }?.let {
            DetectorStats.guardConnectMs.set(SystemClock.elapsedRealtime() - it)
            DetectorStats.guardEnabledAt = 0
        }
        stateChanged("detector-connected")
        // Ligado com o app já aberto: a tela atual não gera evento novo, então é lida uma vez.
        INITIAL_SCANS_MS.forEach { handler.postDelayed(::inspectCurrent, it) }
    }

    private fun inspectCurrent() {
        val pkg = rootInActiveWindow?.packageName?.toString() ?: return
        if (pkg in MONITORED) inspect(pkg, EventHint.WINDOW_OR_CONTENT, "", emptyList(), "", "", false, null, SystemClock.elapsedRealtime())
    }

    /** Sob demanda, ligar e desligar é rotina: só atualiza o estado, sem reconciliação root. */
    private fun stateChanged(reason: String) {
        val e = Enforcer.get(this)
        if (DetectorGuard.active(this)) e.refreshDetectorAsync() else e.reconcileAsync(reason)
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
        val clsName = event.className?.toString().orEmpty()
        val hint = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> EventHint.TEXT_CHANGED
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> EventHint.FOCUSED
            else -> EventHint.WINDOW_OR_CONTENT
        }
        val eventTexts = if (hint == EventHint.TEXT_CHANGED) {
            DetectorStats.textEvents.incrementAndGet()
            extractEventTexts(event, event.source)
        } else {
            emptyList()
        }
        val srcId = event.source?.viewIdResourceName?.lowercase().orEmpty()
        val srcHint = (event.source?.hintText?.toString().orEmpty() + " " + event.source?.contentDescription?.toString().orEmpty()).lowercase()
        val srcEditable = event.source?.isEditable == true && event.source?.isPassword != true
        val srcBounds = event.source?.let { Rect().also(it::getBoundsInScreen) }
        if (hint == EventHint.WINDOW_OR_CONTENT) {
            if (pending) return
            pending = true
            handler.postDelayed(
                { pending = false; inspect(pkg, hint, clsName, eventTexts, srcId, srcHint, srcEditable, srcBounds, t0) },
                DEBOUNCE_MS,
            )
        } else {
            handler.post { inspect(pkg, hint, clsName, eventTexts, srcId, srcHint, srcEditable, srcBounds, t0) }
        }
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

    @Suppress("LongParameterList", "CyclomaticComplexMethod")
    private fun inspect(
        pkg: String,
        hint: EventHint,
        eventClassName: String,
        eventTexts: List<String>,
        srcId: String,
        srcHint: String,
        srcEditable: Boolean,
        srcBounds: Rect?,
        t0: Long,
    ) {
        val root = rootInActiveWindow ?: return
        val isRealIg = pkg != LAB_SOCIAL
        if (root.packageName?.toString() != pkg) {
            if (isRealIg) DetectorStats.igRootMismatch.incrementAndGet()
            return
        }
        val scan = scanWindow(root, eventClassName, srcId, srcHint, srcEditable, srcBounds, isRealIg)
        val surface = SurfaceClassifier.classify(scan.snapshot, hint)
        DetectorStats.lastSurface = surface.name.lowercase()
        if (surface == InstagramSurface.MANAGEMENT_MENU) {
            DetectorStats.managementMenuSuppressed.incrementAndGet()
            DetectorStats.lastDecision = "suppressed:management_menu"
            return
        }
        val kind = SurfaceClassifier.contextKindFor(surface)
        if (kind == null) {
            if (hint == EventHint.WINDOW_OR_CONTENT) invalidate(pkg)
            return
        }
        val windowKey = "$pkg:${root.windowId}:${surface.name}"
        val labels = if (kind == ContextKind.SEARCH) eventTexts + focusedSearch(root) else scan.headerLabels
        val candidates = CandidateExtractor.fromLabels(labels)
        if (candidates.isEmpty()) {
            if (isRealIg) DetectorStats.igEmptyCandidates.incrementAndGet()
            if (kind == ContextKind.HEADER) invalidate(pkg)
            return
        }
        recordSignal(kind)
        val enforcer = Enforcer.get(this)
        val decision = enforcer.evaluateRisk(ContextSignal(pkg, kind, candidates, windowKey, SystemClock.elapsedRealtime()))
        val decisionLatency = SystemClock.elapsedRealtime() - t0
        DetectorStats.lastDecisionLatencyMs.set(decisionLatency)
        if (decision == Decision.None && BuildConfig.EXPERIMENTAL_E2E_BUILD && isRealIg) {
            if (enforcer.tryExperimentalTrigger(candidates, surface, kind, t0, decisionLatency)) {
                DetectorStats.experimentalTriggers.incrementAndGet()
                DetectorStats.lastDecision = "experimental:${kind.name.lowercase()}"
                performGlobalAction(GLOBAL_ACTION_HOME)
                enforcer.markExperimentalProtectionStarted(t0)
                return
            }
        }
        handleDecision(pkg, kind, decision, t0)
    }

    private data class WindowScan(val snapshot: ScreenSnapshot, val headerLabels: List<String>)

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun scanWindow(
        root: AccessibilityNodeInfo,
        eventClassName: String,
        srcId: String,
        srcHint: String,
        srcEditable: Boolean,
        srcBounds: Rect?,
        isRealIg: Boolean,
    ): WindowScan {
        val window = Rect().also(root::getBoundsInScreen)
        val displayH = resources.displayMetrics.heightPixels
        val displayW = resources.displayMetrics.widthPixels
        val clsLow = eventClassName.lowercase()
        val isModalWindow = ("dialog" in clsLow || "bottomsheet" in clsLow || "popup" in clsLow || "actionsheet" in clsLow) ||
            (displayH > 0 && window.height() > 0 && window.height() < (displayH * 85) / 100) ||
            (displayW > 0 && window.width() > 0 && window.width() < (displayW * 92) / 100)

        val limit = window.top + window.height() / HEADER_BAND_DIVISOR
        val headerLabels = ArrayList<String>()
        val managementLabels = HashSet<String>()
        var hasManagementMenuId = false
        var hasFeedOrStories = false
        var hasInboxList = false
        var hasProfileCue = !isRealIg
        var hasThreadCue = false
        var hasTopBackNav = false

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>().apply { add(root to false) }
        var visited = 0
        val r = Rect()
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (n, insideList) = queue.removeFirst()
            visited++
            val inList = insideList || isContentList(n)
            val id = n.viewIdResourceName?.lowercase().orEmpty()
            val textStr = n.text?.toString().orEmpty()
            val descStr = n.contentDescription?.toString().orEmpty()

            if (id.isNotEmpty()) {
                if ("action_sheet" in id || "bottom_sheet_menu" in id || "thread_options" in id || "direct_inbox_action" in id) {
                    hasManagementMenuId = true
                }
                if ("feed_tab" in id || "clips_tab" in id || "reel_tray" in id || "stories_tray" in id) {
                    hasFeedOrStories = true
                }
                if ("inbox_recycler" in id || "direct_inbox" in id || "row_inbox_container" in id || "direct_tab_header" in id) {
                    hasInboxList = true
                }
                if ("profile_header" in id || "profile_scoreboard" in id || "follow_button" in id ||
                    "profile_tab_layout" in id || "row_profile_header" in id || "user_profile" in id || "action_bar_title" in id
                ) {
                    hasProfileCue = true
                }
                if ("thread_title" in id || "direct_thread" in id || "row_thread_composer" in id ||
                    "message_list" in id || "direct_call" in id || "direct_video_call" in id || "thread_header" in id
                ) {
                    hasThreadCue = true
                }
                if ("action_bar_button_back" in id || "back_button" in id) {
                    hasTopBackNav = true
                }
            }
            if (n.isVisibleToUser) {
                if (SurfaceClassifier.isManagementActionLabel(textStr)) managementLabels += textStr.trim().lowercase()
                if (SurfaceClassifier.isManagementActionLabel(descStr)) managementLabels += descStr.trim().lowercase()
                val descLow = descStr.trim().lowercase()
                if (descLow == "voltar" || descLow == "back" || descLow == "navigate up") hasTopBackNav = true
            }

            if (!inList) {
                n.getBoundsInScreen(r)
                if (r.top <= limit && r.bottom > window.top && !n.isEditable && n.isVisibleToUser) {
                    if (textStr.isNotEmpty()) headerLabels.add(textStr)
                    if (descStr.isNotEmpty()) headerLabels.add(descStr)
                }
            }
            enqueueChildren(n, inList, queue)
        }
        if (visited >= MAX_NODES && isRealIg) DetectorStats.igNodesLimitHit.incrementAndGet()

        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val effId = srcId.ifEmpty { focused?.viewIdResourceName?.lowercase().orEmpty() }
        val effHint = srcHint.ifBlank {
            (focused?.hintText?.toString().orEmpty() + " " + focused?.contentDescription?.toString().orEmpty()).lowercase()
        }
        val effEditable = srcEditable || (focused?.isEditable == true && focused.isPassword != true)
        val effBounds = srcBounds ?: focused?.let { Rect().also(it::getBoundsInScreen) }
        val inLowerHalf = effBounds != null && window.height() > 0 && effBounds.top >= window.top + window.height() / 2

        val hasCommentOrCaption = effEditable && (
            "comment" in effId || "coment" in effId || "caption" in effId || "bio" in effId || "reply_to_story" in effId ||
                "coment" in effHint || "comment" in effHint || "legenda" in effHint || "caption" in effHint
            )
        val hasSearchCue = effEditable && !hasCommentOrCaption && (
            "search" in effId || "query" in effId || "action_bar_search" in effId ||
                "pesquis" in effHint || "buscar" in effHint || "search" in effHint
            )
        val hasComposerCue = effEditable && !hasCommentOrCaption && !hasSearchCue && (
            "composer" in effId || "message" in effId || "row_thread_composer" in effId ||
                (inLowerHalf && (hasThreadCue || !isRealIg))
            )
        if (hasComposerCue && !hasCommentOrCaption) hasThreadCue = true
        if (!hasProfileCue && !hasThreadCue && hasTopBackNav && headerLabels.isNotEmpty() && !hasFeedOrStories && !hasInboxList) {
            hasProfileCue = true
        }

        return WindowScan(
            ScreenSnapshot(
                isModalWindow = isModalWindow,
                managementActionCount = managementLabels.size,
                hasManagementMenuId = hasManagementMenuId,
                hasFeedOrStoriesShell = hasFeedOrStories,
                hasInboxListShell = hasInboxList,
                hasSearchInputCue = hasSearchCue,
                hasComposerCue = hasComposerCue,
                hasCommentOrCaptionCue = hasCommentOrCaption,
                hasProfileStructuralCue = hasProfileCue,
                hasThreadStructuralCue = hasThreadCue,
                isLabPackage = !isRealIg,
            ),
            headerLabels,
        )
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

    private fun isContentList(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return "RecyclerView" in cls || "ListView" in cls || "GridView" in cls || "HorizontalScrollView" in cls
    }

    private fun enqueueChildren(parent: AccessibilityNodeInfo, insideList: Boolean, queue: ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>) {
        val scrollable = ArrayList<Pair<AccessibilityNodeInfo, Boolean>>()
        for (i in 0 until parent.childCount) {
            val child = parent.getChild(i) ?: continue
            val childInList = insideList || isContentList(child)
            if (child.isScrollable) scrollable.add(child to childInList) else queue.add(child to childInList)
        }
        queue.addAll(scrollable)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (::thread.isInitialized) thread.quitSafely()
        DetectorStats.connectedAtElapsed = 0
        DetectorStats.disconnects.incrementAndGet()
        runCatching { stateChanged("detector-disconnected") }
        super.onDestroy()
    }

    companion object {
        private const val DEBOUNCE_MS = 150L
        private const val MAX_NODES = 600
        private const val MAX_EVENT_TEXT = 64
        private const val HEADER_BAND_DIVISOR = 6
        /** Perfil sintético usado pelo harness. */
        const val LAB_PROFILE = "rg_lab_profile"
        const val LAB_SOCIAL = "io.github.igorcv88.relapseguard.lab.social"

        private val INITIAL_SCANS_MS = longArrayOf(200L, 1_000L)

        /** Os mesmos pacotes de `res/xml/context_monitor.xml`. */
        val MONITORED = setOf("com.instagram.android", "com.instagram.lite", LAB_SOCIAL)

        fun component(pkg: String) = "$pkg/${ContextMonitor::class.java.name}"
    }
}
