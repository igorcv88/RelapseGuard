package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * A07 — autoridade de recuperação sob custódia voluntária. Uma ação de recuperação (encerrar
 * sessões, cancelar bloqueio permanente, reduzir política sem carência, desativar detector,
 * desinstalar agente, trocar custodiante) só é executada com uma asserção WebAuthn (passkey) da
 * pessoa de confiança sobre o SHA-256 do pedido canônico. A chave pública fica fixada no aparelho;
 * coordenador e portal só transportam. Sem custodiante (ou indisponível), vale o caminho normal:
 * carência de 48 h. Mesmas regras de `coordinator/relapseguard/recovery.py`.
 */
data class RecoveryRequest(val requestId: String, val deviceId: String, val action: String, val createdAt: String, val expiresAt: String) {
    fun canonical(): ByteArray = listOf("relapseguard-recovery-v1", requestId, deviceId, action, createdAt, expiresAt)
        .joinToString("\n").toByteArray(Charsets.UTF_8)

    fun challenge(): ByteArray = MessageDigest.getInstance("SHA-256").digest(canonical())
}

data class Custodian(val credentialId: String, val publicKeySpki: String, val rpId: String, val origin: String)

data class RecoveryGrant(
    val requestId: String,
    val credentialId: String,
    val authenticatorData: String,
    val clientDataJson: String,
    val signature: String,
)

sealed interface RecoveryCheck {
    data class Valid(val counter: Long) : RecoveryCheck
    data class Invalid(val reason: String) : RecoveryCheck
}

object RecoveryVerifier {
    val ACTIONS = setOf("end_sessions", "cancel_permanent", "reduce_policy_now", "disable_detector", "uninstall_agent", "change_custodian")
    private val ID = Regex("^[A-Za-z0-9-]{8,64}$")
    private val UTC = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$")
    private const val MAX_VALIDITY_MS = 24 * 3_600_000L
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    private fun ms(s: String): Long? = if (UTC.matches(s)) java.time.Instant.parse(s).toEpochMilli() else null

    private fun unb64(s: String): ByteArray? = if (Regex("^[A-Za-z0-9_-]*$").matches(s)) runCatching { Base64.getUrlDecoder().decode(s) }.getOrNull() else null

    fun checkRequest(r: RecoveryRequest): String {
        if (!ID.matches(r.requestId) || !ID.matches(r.deviceId)) return "request id"
        if (r.action !in ACTIONS) return "action"
        val c = ms(r.createdAt)
        val e = ms(r.expiresAt)
        if (c == null || e == null || e - c !in 1..MAX_VALIDITY_MS) return "validity"
        return ""
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongParameterList")
    fun verify(r: RecoveryRequest, g: RecoveryGrant, c: Custodian, nowMs: Long, used: Set<String>, lastCounter: Long = 0): RecoveryCheck {
        checkRequest(r).takeIf { it.isNotEmpty() }?.let { return RecoveryCheck.Invalid(it) }
        if (g.requestId != r.requestId) return RecoveryCheck.Invalid("request mismatch")
        if (r.requestId in used) return RecoveryCheck.Invalid("reused")
        if (nowMs !in ms(r.createdAt)!! until ms(r.expiresAt)!!) return RecoveryCheck.Invalid("expired")
        if (g.credentialId != c.credentialId) return RecoveryCheck.Invalid("credential")
        val cdj = unb64(g.clientDataJson)
        val ad = unb64(g.authenticatorData)
        val sig = unb64(g.signature)
        val cd = cdj?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() }
        if (cdj == null || ad == null || sig == null || cd == null) return RecoveryCheck.Invalid("encoding")
        if (cd.opt("type") != "webauthn.get") return RecoveryCheck.Invalid("type")
        if (cd.opt("challenge") != b64.encodeToString(r.challenge())) return RecoveryCheck.Invalid("challenge")
        if (cd.opt("origin") != c.origin) return RecoveryCheck.Invalid("origin")
        val sha = MessageDigest.getInstance("SHA-256")
        if (ad.size < 37 || !MessageDigest.isEqual(ad.copyOfRange(0, 32), sha.digest(c.rpId.toByteArray()))) return RecoveryCheck.Invalid("rp")
        val flags = ad[32].toInt()
        if (flags and 0x01 == 0) return RecoveryCheck.Invalid("user_presence")
        if (flags and 0x04 == 0) return RecoveryCheck.Invalid("user_verification")
        val counter = ((ad[33].toLong() and 0xff) shl 24) or ((ad[34].toLong() and 0xff) shl 16) or
            ((ad[35].toLong() and 0xff) shl 8) or (ad[36].toLong() and 0xff)
        if (counter != 0L && lastCounter != 0L && counter <= lastCounter) return RecoveryCheck.Invalid("counter")
        val key = runCatching {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64(c.publicKeySpki)))
        }.getOrNull() as? ECPublicKey ?: return RecoveryCheck.Invalid("key")
        if (key.params.curve.field.fieldSize != 256) return RecoveryCheck.Invalid("key")
        val ok = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(ad)
                update(sha.digest(cdj))
                verify(sig)
            }
        }.getOrDefault(false)
        return if (ok) RecoveryCheck.Valid(maxOf(counter, lastCounter)) else RecoveryCheck.Invalid("signature")
    }
}
