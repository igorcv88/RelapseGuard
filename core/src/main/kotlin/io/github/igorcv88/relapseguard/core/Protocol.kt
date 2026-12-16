package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Evento de sessão v1. Não carrega mensagem, handle, URL de conversa nem captura.
 * Ver `protocol/session-event.v1.schema.json`.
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

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    fun decode(raw: String): Decoded {
        val o = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return Decoded.Invalid("not json")
        }
        val unknown = o.keySet() - ALLOWED_KEYS
        if (unknown.isNotEmpty()) return Decoded.Invalid("unknown fields")
        if (o.optInt("protocol_version", -1) != SessionEvent.PROTOCOL_VERSION) return Decoded.Invalid("protocol version")
        val ids = listOf("event_id", "session_id", "device_id").map { o.optString(it, "") }
        if (ids.any { !ID.matches(it) }) return Decoded.Invalid("id format")
        val type = EventType.fromWire(o.optString("event_type")) ?: return Decoded.Invalid("event_type")
        val risk = RiskCode.fromWire(o.optString("risk_code")) ?: return Decoded.Invalid("risk_code")
        val scopeArr = o.optJSONArray("scope") ?: return Decoded.Invalid("scope")
        val scope = (0 until scopeArr.length()).map {
            Category.fromWire(scopeArr.optString(it)) ?: return Decoded.Invalid("scope code")
        }.toSet()
        if (Category.INSTAGRAM !in scope) return Decoded.Invalid("scope must include instagram")
        val started = parseInstant(o.optString("started_at")) ?: return Decoded.Invalid("started_at")
        val expires = parseInstant(o.optString("expires_at")) ?: return Decoded.Invalid("expires_at")
        if (!o.has("duration_s") || o.optLong("duration_s") * 1000 != expires - started) {
            return Decoded.Invalid("duration mismatch")
        }
        val pv = o.optInt("policy_version", 0)
        val cv = o.optInt("catalog_version", 0)
        if (pv < 1 || cv < 1) return Decoded.Invalid("versions")
        return Decoded.Ok(SessionEvent(ids[0], ids[1], ids[2], type, risk, pv, cv, scope, started, expires))
    }

    private fun parseInstant(s: String): Long? = try {
        Instant.parse(s).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}
