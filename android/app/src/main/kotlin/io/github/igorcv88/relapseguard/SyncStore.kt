package io.github.igorcv88.relapseguard

import android.content.Context
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.util.AtomicFile
import io.github.igorcv88.relapseguard.core.EnvelopeCodec
import io.github.igorcv88.relapseguard.core.EnvelopeMac
import io.github.igorcv88.relapseguard.core.SyncCodec
import io.github.igorcv88.relapseguard.core.SyncState
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Configuração do transporte (D05). Sem segredo do envelope: a chave HMAC fica no AndroidKeyStore. */
data class SyncConfig(val host: String, val port: Int, val tls: Boolean, val user: String, val password: String) {
    fun uri() = (if (tls) "ssl://" else "tcp://") + host + ":" + port

    companion object {
        private val HOST = Regex("^[A-Za-z0-9.-]{1,253}$")

        fun valid(host: String, port: Int) = HOST.matches(host) && port in 1..65_535
    }
}

/**
 * Arquivos em armazenamento protegido por dispositivo (disponível após reinício, antes do
 * desbloqueio): `sync-config.json` (endereço e credencial do broker, que só dá acesso aos tópicos
 * deste aparelho pela ACL) e `sync-state.json` (seq, custodiante fixado, pedidos de recuperação).
 */
class SyncStore(context: Context) {
    private val dir = context.createDeviceProtectedStorageContext().filesDir
    private val cfgFile = AtomicFile(File(dir, "sync-config.json"))
    private val stateFile = AtomicFile(File(dir, "sync-state.json"))

    @Synchronized
    fun config(): SyncConfig? = try {
        val o = JSONObject(String(cfgFile.readFully(), Charsets.UTF_8))
        SyncConfig(o.getString("host"), o.getInt("port"), o.getBoolean("tls"), o.getString("user"), o.getString("password"))
            .takeIf { SyncKey.present() }
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    @Synchronized
    fun saveConfig(c: SyncConfig?) {
        if (c == null) {
            cfgFile.delete()
            return
        }
        write(cfgFile, JSONObject().put("host", c.host).put("port", c.port).put("tls", c.tls).put("user", c.user).put("password", c.password).toString())
    }

    @Synchronized
    fun state(): SyncState = try {
        SyncCodec.decode(String(stateFile.readFully(), Charsets.UTF_8))
    } catch (_: java.io.FileNotFoundException) {
        SyncState()
    }

    @Synchronized
    fun save(s: SyncState) = write(stateFile, SyncCodec.encode(s))

    private fun write(f: AtomicFile, text: String) {
        val out = f.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: java.io.IOException) {
            f.failWrite(out)
            throw e
        }
    }
}

/** Chave HMAC do envelope importada uma vez no AndroidKeyStore (não exportável depois). */
object SyncKey {
    private const val ALIAS = "relapseguard-sync"
    private val HEX = Regex("^[0-9a-f]{64}$")

    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun present(): Boolean = ks().containsAlias(ALIAS)

    fun import(hex: String): Boolean {
        val h = hex.trim().lowercase()
        if (!HEX.matches(h)) return false
        val raw = EnvelopeCodec.unhex(h)
        ks().setEntry(
            ALIAS,
            KeyStore.SecretKeyEntry(SecretKeySpec(raw, KeyProperties.KEY_ALGORITHM_HMAC_SHA256)),
            KeyProtection.Builder(KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY).build(),
        )
        raw.fill(0)
        return true
    }

    fun delete() = ks().deleteEntry(ALIAS)

    fun mac(): EnvelopeMac {
        val key = ks().getKey(ALIAS, null) as SecretKey
        return EnvelopeMac { c -> Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(c) }
    }
}
