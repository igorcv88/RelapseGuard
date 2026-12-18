package io.github.igorcv88.relapseguard.core

import com.android.apksig.ApkSigner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Placeholder de instalação: APK inerte (sem código, sem atividades, sem permissões) com o
 * package ID de um alvo ainda não instalado, versionCode máximo e assinatura própria do aparelho.
 * Enquanto existe, o Package Manager recusa antes do commit qualquer instalação do app real
 * (assinatura incompatível e downgrade), pela loja, por APK local ou por sessão em várias partes.
 * É visível em Configurações como "RelapseGuard · bloqueio" e removido ao fim da restrição.
 */
object Placeholder {
    const val VERSION_CODE: Long = Int.MAX_VALUE.toLong()
    const val VERSION_NAME = "relapseguard-placeholder"

    /** Package ID do modelo em `assets/placeholder-template.apk`; o novo ID não pode ser maior. */
    val TEMPLATE_PACKAGE = "aaaaaaaa." + "b".repeat(200)

    /** Substitui o package ID no manifesto binário do modelo e devolve um APK sem assinatura. */
    fun unsignedApk(template: ByteArray, packageName: String): ByteArray {
        require(PackageTarget.PACKAGE.matches(packageName)) { "invalid package" }
        require(packageName.length <= TEMPLATE_PACKAGE.length) { "package too long" }
        val out = ByteArrayOutputStream()
        ZipInputStream(template.inputStream()).use { zin ->
            ZipOutputStream(out).use { zout ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    var data = zin.readBytes()
                    if (e.name == "AndroidManifest.xml") data = renameInManifest(data, TEMPLATE_PACKAGE, packageName)
                    val ne = ZipEntry(e.name)
                    if (e.name == "resources.arsc") {
                        // Android 11+ exige resources.arsc sem compressão; o apksig alinha a 4 bytes.
                        ne.method = ZipEntry.STORED
                        ne.size = data.size.toLong()
                        ne.compressedSize = data.size.toLong()
                        ne.crc = CRC32().apply { update(data) }.value
                    }
                    zout.putNextEntry(ne)
                    zout.write(data)
                    zout.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    /** Assina com esquema v2 (minSdk 26 do modelo dispensa v1). */
    fun sign(unsigned: File, signed: File, key: PrivateKey, cert: X509Certificate) {
        ApkSigner.Builder(listOf(ApkSigner.SignerConfig.Builder("RG", key, listOf(cert)).build()))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
    }

    /**
     * Troca uma string do string pool UTF-16 de um XML binário Android, no mesmo espaço:
     * novo comprimento, caracteres, terminador e zeros até o fim do espaço antigo.
     */
    fun renameInManifest(axml: ByteArray, from: String, to: String): ByteArray {
        require(to.length <= from.length)
        val b = ByteBuffer.wrap(axml.copyOf()).order(ByteOrder.LITTLE_ENDIAN)
        val pool = 8
        require(b.getShort(pool).toInt() == RES_STRING_POOL_TYPE) { "string pool not found" }
        val headerSize = b.getShort(pool + 2).toInt()
        val count = b.getInt(pool + 8)
        val flags = b.getInt(pool + 16)
        val stringsStart = b.getInt(pool + 20)
        require(flags and UTF8_FLAG == 0) { "utf-8 pool not supported" }
        for (i in 0 until count) {
            val at = pool + stringsStart + b.getInt(pool + headerSize + i * 4)
            val len = b.getShort(at).toInt() and 0xffff
            if (len and 0x8000 != 0 || len != from.length) continue
            val s = String(CharArray(len) { b.getChar(at + 2 + it * 2) })
            if (s != from) continue
            b.putShort(at, to.length.toShort())
            for (k in 0 until len + 1) b.putChar(at + 2 + k * 2, if (k < to.length) to[k] else 0.toChar())
            return b.array()
        }
        error("template package not found in manifest")
    }

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val UTF8_FLAG = 0x100
}

data class PlaceholderPlan(val toInstall: Set<String>, val toRemove: Set<String>, val ledgerWithIntent: Set<String>)

/**
 * Placeholders: só para pacotes desejados que não existem como app real em nenhum usuário.
 * Remoção exige o marcador [Placeholder.VERSION_NAME] observado; app real nunca é desinstalado.
 */
object PlaceholderPlanner {
    fun plan(desired: Set<String>, realInstalled: Set<String>, placeholdersInstalled: Set<String>, ledger: Set<String>): PlaceholderPlan {
        val wanted = desired - realInstalled
        val install = wanted - placeholdersInstalled
        return PlaceholderPlan(
            toInstall = install,
            toRemove = placeholdersInstalled - wanted,
            ledgerWithIntent = ledger + install,
        )
    }

    /** Após agir e observar: mantém o que existe como placeholder ou ainda é desejado (nova tentativa). */
    fun resolve(ledger: Set<String>, placeholdersInstalled: Set<String>, desired: Set<String>): Set<String> =
        ledger.filter { it in placeholdersInstalled || it in desired }.toSet()
}

/** Identidade de um pacote instalado com o package ID de um placeholder. */
enum class PlaceholderIdentity { OURS, FOREIGN, ABSENT, INCONCLUSIVE }

object PlaceholderIdentityCheck {
    /**
     * Só é nosso com o marcador de versão **e** o certificado da chave do aparelho. Marcador sem
     * certificado igual é de terceiros: nunca é removido. Leitura incompleta não autoriza ação.
     *
     * @param installed null = leitura inconclusiva; false = ausente em todos os perfis.
     * @param signerSha256 SHA-256 do certificado instalado; null = não foi possível ler.
     */
    fun classify(installed: Boolean?, versionName: String?, signerSha256: String?, ourSha256: String?): PlaceholderIdentity =
        classify(installed, versionName, signerSha256, setOfNotNull(ourSha256))

    /**
     * A10: aceita o certificado atual do AndroidKeyStore **ou** certificados anteriores deste mesmo
     * dispositivo autenticados pelo cofre AEAD (`ownedPlaceholderCertSha256s`), permitindo remover
     * com segurança placeholders de instalações anteriores sem aceitar impostores.
     */
    fun classify(installed: Boolean?, versionName: String?, signerSha256: String?, ourSha256s: Set<String>): PlaceholderIdentity = when {
        installed == null -> PlaceholderIdentity.INCONCLUSIVE
        !installed -> PlaceholderIdentity.ABSENT
        versionName != Placeholder.VERSION_NAME -> PlaceholderIdentity.FOREIGN
        signerSha256 == null || ourSha256s.isEmpty() -> PlaceholderIdentity.INCONCLUSIVE
        ourSha256s.any { signerSha256.equals(it, ignoreCase = true) } -> PlaceholderIdentity.OURS
        else -> PlaceholderIdentity.FOREIGN
    }
}
