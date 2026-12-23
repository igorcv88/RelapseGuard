package io.github.igorcv88.relapseguard

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** C03/C06: contadores do detector em memória. Nenhum texto de tela é guardado ou registrado. */
object DetectorStats {
    @Volatile var connectedAtElapsed: Long = 0

    /** [DetectorGuard]: app monitorado em primeiro plano (null = não observável). */
    @Volatile var monitoredForeground: Boolean? = null
    @Volatile var guardEnabledAt: Long = 0

    /** Harness: mantém o detector ligado até este instante, sem contrariar a política. */
    @Volatile var holdUntilElapsed: Long = 0

    /** Vezes em que o detector foi desligado por fora com o app monitorado aberto e religado. */
    val guardHeals = AtomicInteger()

    /** Do pedido de ligar até o serviço conectado. */
    val guardConnectMs = AtomicLong(-1)
    @Volatile var lastDecision: String = "none"
    @Volatile var lastObservedKind: String = "none"
    @Volatile var lastSurface: String = "unknown"
    val events = AtomicInteger()
    val igEvents = AtomicInteger()
    val managementMenuSuppressed = AtomicInteger()
    val experimentalTriggers = AtomicInteger()

    /** Eventos TYPE_VIEW_TEXT_CHANGED recebidos de pacotes monitorados (prova de recepção da busca). */
    val textEvents = AtomicInteger()
    val headerSignals = AtomicInteger()
    val searchSignals = AtomicInteger()
    val composeSignals = AtomicInteger()
    val signals = AtomicInteger()
    val triggers = AtomicInteger()
    val testTriggers = AtomicInteger()
    val duplicates = AtomicInteger()

    /** Perfil de teste reconhecido em app real (modo observação, sem ação), separado por tipo. */
    val observed = AtomicInteger()
    val observedHeader = AtomicInteger()
    val observedSearch = AtomicInteger()
    val observedCompose = AtomicInteger()

    /** Diagnóstico estrutural sanitizado (somente contadores; nenhum texto ou handle). */
    val igRootMismatch = AtomicInteger()
    val igEmptyCandidates = AtomicInteger()
    val igNodesLimitHit = AtomicInteger()
    val contextInvalidations = AtomicInteger()
    val disconnects = AtomicInteger()

    /** Do evento de acessibilidade até a decisão do motor de risco. */
    val lastDecisionLatencyMs = AtomicLong(-1)

    /** Do evento de acessibilidade até a reconciliação concluída após o gatilho. */
    val lastTriggerToEnforceMs = AtomicLong(-1)
}
