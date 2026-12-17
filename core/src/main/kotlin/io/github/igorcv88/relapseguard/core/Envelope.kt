package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * D03 — envelope autenticado v1 (mesmas regras de `coordinator/relapseguard/envelope.py`).
 * HMAC-SHA256 com a chave individual do dispositivo sobre a forma canônica em linhas; o corpo é
 * uma string JSON assinada byte a byte. Casos compartilhados: `protocol/fixtures/v1/envelope-cases.json`.
 */
data class Envelope(val kind: String, val deviceId: String, val seq: Long, val sentAt: String, val body: String) {
    fun canonical(): ByteArray = listOf("relapseguard-envelope-v1", kind, deviceId, seq.toString(), sentAt, body)
        .joinToString("\n").toByteArray(Charsets.UTF_8)
}

sealed interface Opened {
    data class Ok(val envelope: Envelope) : Opened
    data class Invalid(val reason: String) : Opened
}

/** Assinatura: no app a chave fica no AndroidKeyStore; aqui só a função. */
fun interface EnvelopeMac {
    fun of(canonical: ByteArray): ByteArray
}

object EnvelopeCodec {
    const val VERSION = 1
    val KINDS = setOf("event", "ack", "state", "receipt", "recovery_request", "recovery_grant")
    private val ID = Regex("^[A-Za-z0-9-]{8,64}$")
    private val UTC = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$")
    private val MAC_HEX = Regex("^[0-9a-f]{64}$")
    private val KEYS = setOf("v", "kind", "device_id", "seq", "sent_at", "body", "mac")
    private const val MAX_BODY = 16 * 1024
    private const val MAX_SEQ = 1L shl 53

    fun hmac(key: ByteArray) = EnvelopeMac { c -> Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(c) }

    fun seal(mac: EnvelopeMac, e: Envelope): String = JSONObject()
        .put("v", VERSION).put("kind", e.kind).put("device_id", e.deviceId).put("seq", e.seq)
        .put("sent_at", e.sentAt).put("body", e.body).put("mac", hex(mac.of(e.canonical())))
        .toString()

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    fun open(mac: EnvelopeMac, raw: String): Opened {
        val o = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return Opened.Invalid("not json")
        }
        if (o.keySet() != KEYS) return Opened.Invalid("fields")
        if (o.opt("v").let { !(it is Int && it == VERSION) }) return Opened.Invalid("version")
        val kind = o.opt("kind") as? String
        if (kind !in KINDS) return Opened.Invalid("kind")
        val dev = (o.opt("device_id") as? String)?.takeIf(ID::matches) ?: return Opened.Invalid("device_id")
        val seq = when (val v = o.opt("seq")) {
            is Int -> v.toLong()
            is Long -> v
            else -> null
        }?.takeIf { it in 1..MAX_SEQ } ?: return Opened.Invalid("seq")
        val sent = (o.opt("sent_at") as? String)?.takeIf(UTC::matches) ?: return Opened.Invalid("sent_at")
        val body = (o.opt("body") as? String)?.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_BODY } ?: return Opened.Invalid("body")
        val given = (o.opt("mac") as? String)?.takeIf(MAC_HEX::matches) ?: return Opened.Invalid("mac format")
        val e = Envelope(kind!!, dev, seq, sent, body)
        val expected = mac.of(e.canonical())
        if (!java.security.MessageDigest.isEqual(expected, unhex(given))) return Opened.Invalid("mac")
        return Opened.Ok(e)
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
