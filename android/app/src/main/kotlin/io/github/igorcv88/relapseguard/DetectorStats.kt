package io.github.igorcv88.relapseguard

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** C03/C06: contadores do detector em memória. Nenhum texto de tela é guardado ou registrado. */
object DetectorStats {
    @Volatile var connectedAtElapsed: Long = 0
    @Volatile var lastDecision: String = "none"
    val events = AtomicInteger()

    /** Eventos TYPE_VIEW_TEXT_CHANGED recebidos de pacotes monitorados (prova de recepção da busca). */
    val textEvents = AtomicInteger()
    val searchSignals = AtomicInteger()
    val signals = AtomicInteger()
    val triggers = AtomicInteger()
    val testTriggers = AtomicInteger()
    val duplicates = AtomicInteger()

    /** Perfil de teste reconhecido em app real (modo observação, sem ação). */
    val observed = AtomicInteger()

    /** Do evento de acessibilidade até a decisão do motor de risco. */
    val lastDecisionLatencyMs = AtomicLong(-1)

    /** Do evento de acessibilidade até a reconciliação concluída após o gatilho. */
    val lastTriggerToEnforceMs = AtomicLong(-1)
}
