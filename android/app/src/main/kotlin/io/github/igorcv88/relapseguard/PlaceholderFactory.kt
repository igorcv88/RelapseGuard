package io.github.igorcv88.relapseguard

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.igorcv88.relapseguard.core.PackageTarget
import io.github.igorcv88.relapseguard.core.Placeholder
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Gera placeholders no aparelho. A chave de assinatura fica no AndroidKeyStore, não sai do
 * aparelho e é diferente da chave de qualquer app real, garantindo a recusa por assinatura.
 */
class PlaceholderFactory(private val context: Context) {
    private val template: ByteArray by lazy { context.assets.open("placeholder-template.apk").use { it.readBytes() } }

    fun build(packageName: String): File {
        require(PackageTarget.PACKAGE.matches(packageName))
        val dir = File(context.filesDir, "placeholders").apply { mkdirs() }
        val signed = File(dir, "ph-$packageName.apk")
        if (signed.isFile && signed.length() > 0) return signed
        val unsigned = File(context.cacheDir, "ph-$packageName.unsigned.apk")
        unsigned.writeBytes(Placeholder.unsignedApk(template, packageName))
        val (key, cert) = keyPair()
        Placeholder.sign(unsigned, signed, key, cert)
        unsigned.delete()
        return signed
    }

    private fun keyPair(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .build(),
                )
            }.generateKeyPair()
        }
        return ks.getKey(ALIAS, null) as PrivateKey to ks.getCertificate(ALIAS) as X509Certificate
    }

    private companion object {
        const val ALIAS = "relapseguard-placeholder"
    }
}
