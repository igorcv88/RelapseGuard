package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A10 — Derivação HKDF-SHA256 (RFC 5869) pura em JVM, sem dependências externas.
 * Deriva subchaves isoladas por finalidade a partir do segredo mestre do cofre (`VaultMasterKey`).
 */
object HkdfSha256 {
    private const val HMAC_ALG = "HmacSHA256"
    private const val HASH_LEN = 32

    fun derive(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = HASH_LEN): ByteArray {
        require(ikm.isNotEmpty() && length in 1..(255 * HASH_LEN)) { "invalid HKDF parameters" }
        val effSalt = if (salt.isEmpty()) ByteArray(HASH_LEN) else salt
        val prk = hmac(effSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance(HMAC_ALG).apply { init(SecretKeySpec(prk, HMAC_ALG)) }
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copyLen = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, copyLen)
            offset += copyLen
            counter++
        }
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALG).apply { init(SecretKeySpec(key, HMAC_ALG)) }
        return mac.doFinal(data)
    }
}

/**
 * Payload autenticado do cofre persistente (A10).
 * Nenhum identificador de perfil em claro entra aqui: apenas resumos HMAC + rótulos mascarados
 * dentro de [state], histórico público de certificados de placeholders próprios e estado de sync.
 */
data class VaultPayload(
    val state: PersistedState,
    val syncStateJson: String? = null,
    val syncConfigJson: String? = null,
    val syncHmacKeyHex: String? = null,
    val ownedPlaceholderCertSha256s: Set<String> = emptySet(),
    val installEpoch: Int = 1,
    val vaultGeneration: Long = 1,
    val cleanUninstallPrepared: Boolean = false,
)

sealed interface VaultOpenResult {
    data class Ok(val payload: VaultPayload) : VaultOpenResult
    data class RollbackDetected(val seenGeneration: Long, val minGeneration: Long) : VaultOpenResult
    data class AuthFailed(val reason: String) : VaultOpenResult
    data class Invalid(val reason: String) : VaultOpenResult
}

/**
 * Cofre AEAD (AES-256-GCM) versionado com proteção anti-rollback e vínculo criptográfico ao
 * certificado de assinatura do aplicativo (`appSignerCertSha256`) via AAD.
 */
object VaultCodec {
    private const val SCHEMA = 1
    private const val IV_LEN = 12
    private const val SALT_LEN = 16
    private const val TAG_BITS = 128
    private const val INFO_AEAD = "relapseguard-vault-aead-v1"
    private const val INFO_PROFILES = "relapseguard-profile-hmac-v1"
    private val RNG = SecureRandom()

    fun generateMasterKey(): ByteArray = ByteArray(32).also(RNG::nextBytes)

    fun deriveProfileHmacKey(masterKey: ByteArray, deviceId: String): ByteArray {
        require(masterKey.size == 32) { "master key must be 32 bytes" }
        return HkdfSha256.derive(
            ikm = masterKey,
            salt = deviceId.toByteArray(Charsets.UTF_8),
            info = INFO_PROFILES.toByteArray(Charsets.UTF_8),
            length = 32,
        )
    }

    fun profileDigest(profileHmacKey: ByteArray): ProfileDigest = ProfileDigest { normalized ->
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(profileHmacKey, "HmacSHA256")) }
        mac.doFinal(normalized.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun seal(masterKey: ByteArray, payload: VaultPayload, appSignerCertSha256: String): String {
        require(masterKey.size == 32) { "master key must be 32 bytes" }
        require(payload.vaultGeneration >= 1 && payload.installEpoch >= 1) { "generation/epoch must be >= 1" }
        val salt = ByteArray(SALT_LEN).also(RNG::nextBytes)
        val iv = ByteArray(IV_LEN).also(RNG::nextBytes)
        val aeadKey = HkdfSha256.derive(masterKey, salt, INFO_AEAD.toByteArray(Charsets.UTF_8), 32)
        val aad = buildAad(payload.state.deviceId, payload.vaultGeneration, appSignerCertSha256)
        val plain = encodePayload(payload).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(aeadKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
            updateAAD(aad)
        }
        val ct = cipher.doFinal(plain)
        val enc = Base64.getEncoder()
        return JSONObject()
            .put("schema", SCHEMA)
            .put("device_id", payload.state.deviceId)
            .put("vault_generation", payload.vaultGeneration)
            .put("install_epoch", payload.installEpoch)
            .put("salt_b64", enc.encodeToString(salt))
            .put("iv_b64", enc.encodeToString(iv))
            .put("ct_b64", enc.encodeToString(ct))
            .toString()
    }

    @Suppress("ReturnCount")
    fun open(
        masterKey: ByteArray,
        rawEnvelope: String,
        appSignerCertSha256: String,
        minGeneration: Long = 0L,
    ): VaultOpenResult {
        if (masterKey.size != 32) return VaultOpenResult.Invalid("invalid master key length")
        val env = runCatching { JSONObject(rawEnvelope) }.getOrNull() ?: return VaultOpenResult.Invalid("malformed json")
        if (env.optInt("schema", -1) != SCHEMA) return VaultOpenResult.Invalid("unsupported schema")
        val deviceId = env.optString("device_id", "").takeIf { it.isNotEmpty() } ?: return VaultOpenResult.Invalid("missing device_id")
        val gen = env.optLong("vault_generation", -1L)
        if (gen < 1L) return VaultOpenResult.Invalid("invalid vault_generation")
        if (gen < minGeneration) return VaultOpenResult.RollbackDetected(gen, minGeneration)
        val dec = Base64.getDecoder()
        val salt = runCatching { dec.decode(env.getString("salt_b64")) }.getOrNull() ?: return VaultOpenResult.Invalid("bad salt")
        val iv = runCatching { dec.decode(env.getString("iv_b64")) }.getOrNull() ?: return VaultOpenResult.Invalid("bad iv")
        val ct = runCatching { dec.decode(env.getString("ct_b64")) }.getOrNull() ?: return VaultOpenResult.Invalid("bad ct")
        if (salt.size != SALT_LEN || iv.size != IV_LEN || ct.size < 16) return VaultOpenResult.Invalid("bad crypto lengths")
        val aeadKey = HkdfSha256.derive(masterKey, salt, INFO_AEAD.toByteArray(Charsets.UTF_8), 32)
        val aad = buildAad(deviceId, gen, appSignerCertSha256)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(aeadKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
                updateAAD(aad)
            }
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            return VaultOpenResult.AuthFailed(e.javaClass.simpleName)
        }
        return runCatching {
            val p = decodePayload(plain)
            if (p.state.deviceId != deviceId || p.vaultGeneration != gen) {
                VaultOpenResult.AuthFailed("header mismatch")
            } else {
                VaultOpenResult.Ok(p)
            }
        }.getOrElse { VaultOpenResult.Invalid(it.message ?: "decode error") }
    }

    private fun buildAad(deviceId: String, generation: Long, appSignerCertSha256: String): ByteArray =
        "relapseguard-vault-v1|$deviceId|$generation|${appSignerCertSha256.lowercase()}".toByteArray(Charsets.UTF_8)

    private fun encodePayload(p: VaultPayload): String = JSONObject()
        .put("state", JSONObject(StateCodec.encode(p.state)))
        .put("sync_state", p.syncStateJson ?: JSONObject.NULL)
        .put("sync_config", p.syncConfigJson ?: JSONObject.NULL)
        .put("sync_hmac_key_hex", p.syncHmacKeyHex ?: JSONObject.NULL)
        .put("owned_placeholder_certs", JSONArray(p.ownedPlaceholderCertSha256s.map { it.lowercase() }.sorted()))
        .put("install_epoch", p.installEpoch)
        .put("vault_generation", p.vaultGeneration)
        .put("clean_uninstall_prepared", p.cleanUninstallPrepared)
        .toString()

    private fun decodePayload(raw: String): VaultPayload {
        val j = JSONObject(raw)
        val certs = j.optJSONArray("owned_placeholder_certs")?.let { a ->
            (0 until a.length()).map { a.getString(it).lowercase() }.toSet()
        } ?: emptySet()
        return VaultPayload(
            state = StateCodec.decode(j.getJSONObject("state").toString()),
            syncStateJson = if (j.isNull("sync_state")) null else j.optString("sync_state").takeIf { it.isNotEmpty() },
            syncConfigJson = if (j.isNull("sync_config")) null else j.optString("sync_config").takeIf { it.isNotEmpty() },
            syncHmacKeyHex = if (j.isNull("sync_hmac_key_hex")) null else j.optString("sync_hmac_key_hex").takeIf { it.isNotEmpty() },
            ownedPlaceholderCertSha256s = certs,
            installEpoch = j.optInt("install_epoch", 1),
            vaultGeneration = j.optLong("vault_generation", 1L),
            cleanUninstallPrepared = j.optBoolean("clean_uninstall_prepared", false),
        )
    }
}
