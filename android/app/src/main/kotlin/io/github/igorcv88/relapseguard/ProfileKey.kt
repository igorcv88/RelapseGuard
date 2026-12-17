package io.github.igorcv88.relapseguard

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.igorcv88.relapseguard.core.ProfileDigest
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * C02: resumo dos nomes de usuário com HMAC-SHA256 sob chave não exportável do AndroidKeyStore.
 * O estado guarda só o resumo e um rótulo mascarado; sem a chave deste aparelho o resumo não
 * permite testar nomes candidatos fora dele. A chave não exige desbloqueio, para que o detector
 * funcione após reinício; o texto em claro nunca é persistido nem registrado em log.
 */
object ProfileKey : ProfileDigest {
    private const val ALIAS = "relapseguard-profiles"
    private const val ALGORITHM = "HmacSHA256"

    @Volatile private var key: SecretKey? = null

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
