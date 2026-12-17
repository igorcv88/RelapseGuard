package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Evento de sessão v1. Não carrega mensagem, handle, URL de conversa nem captura.
 * Ver `protocol/session-event.v1.schema.json` e os casos de interoperabilidade em
 * `protocol/fixtures/v1/cases.json` (mesmos casos usados pela implementação Python do coordenador).
 */
data class SessionEvent(
    val eventId: String,
    val sessionId: String,
    val deviceId: String,
    val eventType: EventType,
    val riskCode: RiskCode,
    val policyVersion: Int,
    val catalogVersion: Int,
    val scope: Set<Category>,
    val startedAtMs: Long,
    val expiresAtMs: Long,
) {
    val durationMs: Long get() = expiresAtMs - startedAtMs

    companion object {
        const val PROTOCOL_VERSION = 1
    }
}

enum class EventType(val wire: String) {
    RISK_TRIGGER("risk_trigger"),
    VOLUNTARY("voluntary");

    companion object {
        fun fromWire(code: String) = entries.firstOrNull { it.wire == code }
    }
}

/** Códigos genéricos. Nenhum identifica o perfil ou o conteúdo. */
enum class RiskCode(val wire: String) {
    KNOWN_PROFILE("known_profile"),
    CONTEXTUAL_INTENT("contextual_intent"),
    VOLUNTARY("voluntary"),
    SYNTHETIC_TEST("synthetic_test");

    companion object {
        fun fromWire(code: String) = entries.firstOrNull { it.wire == code }
    }
}

sealed interface Decoded {
    data class Ok(val event: SessionEvent) : Decoded
    data class Invalid(val reason: String) : Decoded
}

object SessionEventCodec {
    private val ID = Regex("^[A-Za-z0-9-]{8,64}$")
    private val ALLOWED_KEYS = setOf(
        "protocol_version", "event_id", "session_id", "device_id", "event_type", "risk_code",
        "policy_version", "catalog_version", "scope", "started_at", "expires_at", "duration_s",
    )

    fun encode(e: SessionEvent): String = JSONObject()
        .put("protocol_version", SessionEvent.PROTOCOL_VERSION)
        .put("event_id", e.eventId)
        .put("session_id", e.sessionId)
        .put("device_id", e.deviceId)
        .put("event_type", e.eventType.wire)
        .put("risk_code", e.riskCode.wire)
        .put("policy_version", e.policyVersion)
        .put("catalog_version", e.catalogVersion)
        .put("scope", JSONArray(e.scope.map { it.wire }.sorted()))
        .put("started_at", Instant.ofEpochMilli(e.startedAtMs).toString())
        .put("expires_at", Instant.ofEpochMilli(e.expiresAtMs).toString())
        .put("duration_s", e.durationMs / 1000)
        .toString()

    /**
     * Decodificação estrita e independente de linguagem: tipos JSON exatos (sem coerção de texto
     * para número ou vice-versa), escopo sem repetição, instantes em UTC com sufixo Z e chaves
     * duplicadas recusadas (pelo parser). Os códigos de motivo são parte do contrato.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    fun decode(raw: String): Decoded {
        val o = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return Decoded.Invalid("not json")
        }
        val unknown = o.keySet() - ALLOWED_KEYS
        if (unknown.isNotEmpty()) return Decoded.Invalid("unknown fields")
        if (int(o, "protocol_version") != SessionEvent.PROTOCOL_VERSION.toLong()) return Decoded.Invalid("protocol version")
        val ids = listOf("event_id", "session_id", "device_id").map { str(o, it) }
        if (ids.any { it == null || !ID.matches(it) }) return Decoded.Invalid("id format")
        val type = str(o, "event_type")?.let(EventType::fromWire) ?: return Decoded.Invalid("event_type")
        val risk = str(o, "risk_code")?.let(RiskCode::fromWire) ?: return Decoded.Invalid("risk_code")
        val scopeArr = o.opt("scope") as? JSONArray ?: return Decoded.Invalid("scope")
        val scopeList = (0 until scopeArr.length()).map {
            (scopeArr.opt(it) as? String)?.let(Category::fromWire) ?: return Decoded.Invalid("scope code")
        }
        if (scopeList.size != scopeList.toSet().size) return Decoded.Invalid("scope")
        val scope = scopeList.toSet()
        if (Category.INSTAGRAM !in scope) return Decoded.Invalid("scope must include instagram")
        val started = str(o, "started_at")?.let(::parseInstant) ?: return Decoded.Invalid("started_at")
        val expires = str(o, "expires_at")?.let(::parseInstant) ?: return Decoded.Invalid("expires_at")
        val duration = int(o, "duration_s")
        if (duration == null || duration * 1000 != expires - started) return Decoded.Invalid("duration mismatch")
        // Prazo fechado: sessões reais só nas durações da política; teste sintético só nas curtas.
        val allowed = if (risk == RiskCode.SYNTHETIC_TEST) PolicyLimits.TEST_SESSION_MS else PolicyLimits.ALLOWED_SESSION_MS
        if (expires - started !in allowed) return Decoded.Invalid("duration not allowed")
        val pv = int(o, "policy_version") ?: 0
        val cv = int(o, "catalog_version") ?: 0
        if (pv !in 1..Int.MAX_VALUE || cv !in 1..Int.MAX_VALUE) return Decoded.Invalid("versions")
        return Decoded.Ok(SessionEvent(ids[0]!!, ids[1]!!, ids[2]!!, type, risk, pv.toInt(), cv.toInt(), scope, started, expires))
    }

    private fun str(o: JSONObject, k: String) = o.opt(k) as? String

    private fun int(o: JSONObject, k: String): Long? = when (val v = o.opt(k)) {
        is Int -> v.toLong()
        is Long -> v
        else -> null
    }

    private val UTC_INSTANT = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$")

    private fun parseInstant(s: String): Long? = if (!UTC_INSTANT.matches(s)) null else try {
        Instant.parse(s).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}
