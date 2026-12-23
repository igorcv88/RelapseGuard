package io.github.igorcv88.relapseguard

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import io.github.igorcv88.relapseguard.core.ProfileDigest
import io.github.igorcv88.relapseguard.core.ProfileKeyCheck
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * C02/A10: resumo dos nomes de usuário com HMAC-SHA256 sob chave não exportável do AndroidKeyStore.
 * Na restauração pós-reinstalação (A10), a subchave `K_profiles` derivada por HKDF do cofre AEAD é
 * reimportada no AndroidKeyStore sob este mesmo alias, preservando a correspondência de todos os
 * perfis cadastrados sem jamais armazenar o nome em claro.
 */
object ProfileKey : ProfileDigest {
    private const val ALIAS = "relapseguard-profiles"
    private const val ALGORITHM = "HmacSHA256"

    @Volatile private var key: SecretKey? = null

    @Volatile private var checkCache: String? = null

    /** null quando o KeyStore não respondeu: ausência não comprovada. */
    fun hasKey(): Boolean? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.containsAlias(ALIAS)
    }.getOrNull()

    /** Verificador da chave em uso, obtido pelo mesmo caminho do reconhecimento; null se ela não funcionar. */
    fun check(): String? = checkCache ?: runCatching { ProfileKeyCheck.of(this) }.getOrNull()?.also { checkCache = it }

    /** A10: importa subchave HKDF no AndroidKeyStore (não exportável) para continuidade pós-reinstalação. */
    @Synchronized
    fun importKey(rawKey: ByteArray): Boolean = runCatching {
        require(rawKey.size == 32)
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.setEntry(
            ALIAS,
            KeyStore.SecretKeyEntry(SecretKeySpec(rawKey, ALGORITHM)),
            KeyProtection.Builder(KeyProperties.PURPOSE_SIGN).build(),
        )
        key = null
        checkCache = null
        true
    }.getOrDefault(false)

    private fun key(): SecretKey = key ?: synchronized(this) {
        key ?: run {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build())
                generateKey()
            }
        }.also { key = it }
    }

    override fun of(normalized: String): String {
        val mac = Mac.getInstance(ALGORITHM).apply { init(key()) }
        return mac.doFinal(normalized.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
