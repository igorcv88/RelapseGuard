package io.github.igorcv88.relapseguard

import android.content.Context
import android.util.Log
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import javax.net.ssl.SSLSocketFactory

/**
 * D05 — transporte MQTT. Só move envelopes; toda decisão (assinatura, seq, aplicação de estado,
 * verificação de recuperação) fica no [Enforcer]/[io.github.igorcv88.relapseguard.core.SyncCore].
 * A proteção local não depende desta conexão: sem coordenador o aparelho aplica e guarda no outbox.
 */
class SyncClient private constructor(private val app: Context) {
    @Volatile private var client: MqttAsyncClient? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile var connected = false
        private set
    @Volatile var lastError: String = ""
        private set
    @Volatile var lastMessageWallMs: Long? = null
        private set

    @Synchronized
    fun start(deviceId: String) {
        if (client != null) return
        val cfg = SyncStore(app).config() ?: return
        val c = try {
            MqttAsyncClient(cfg.uri(), "rg-$deviceId", MemoryPersistence())
        } catch (e: MqttException) {
            lastError = "uri:${e.reasonCode}"
            return
        }
        val base = "rg/v1/$deviceId/"
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                connected = true
                lastError = ""
                runCatching {
                    c.subscribe(arrayOf(base + "state", base + "receipt", base + "recovery"), intArrayOf(1, 1, 1))
                }.onFailure { lastError = "subscribe" }
                Enforcer.get(app).flushSyncAsync()
            }

            override fun connectionLost(cause: Throwable?) {
                connected = false
                lastError = "lost:${cause?.javaClass?.simpleName ?: "?"}"
            }

            override fun messageArrived(topic: String, message: MqttMessage) {
                if (!topic.startsWith(base)) return
                lastMessageWallMs = System.currentTimeMillis()
                Enforcer.get(app).onSyncMessageAsync(String(message.payload, Charsets.UTF_8))
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
        })
        val opts = MqttConnectOptions().apply {
            isAutomaticReconnect = true
            isCleanSession = false
            keepAliveInterval = KEEPALIVE_S
            connectionTimeout = TIMEOUT_S
            maxReconnectDelay = MAX_RECONNECT_MS
            userName = cfg.user
            password = cfg.password.toCharArray()
            if (cfg.tls) socketFactory = SSLSocketFactory.getDefault()
        }
        client = c
        try {
            c.connect(opts, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) = Unit
                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    lastError = "connect:${(exception as? MqttException)?.reasonCode ?: exception?.javaClass?.simpleName}"
                    // Reconexão automática só vale após a primeira conexão; nova tentativa em 60 s.
                    stop()
                    retry(deviceId)
                }
            })
        } catch (e: MqttException) {
            lastError = "connect:${e.reasonCode}"
            stop()
            retry(deviceId)
        }
    }

    private fun retry(deviceId: String) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ if (SyncStore(app).config() != null) start(deviceId) }, RETRY_MS)
    }

    @Synchronized
    fun stop() {
        if (SyncStore(app).config() == null) handler.removeCallbacksAndMessages(null)
        val c = client ?: return
        client = null
        connected = false
        runCatching { if (c.isConnected) c.disconnect(DISCONNECT_MS).waitForCompletion(DISCONNECT_MS) }
        runCatching { c.close(true) }
    }

    /** Publica no tópico de subida do aparelho. Falso se desconectado (o evento segue no outbox). */
    fun publishUp(deviceId: String, raw: String): Boolean {
        val c = client ?: return false
        if (!c.isConnected) return false
        return try {
            c.publish("rg/v1/$deviceId/up", raw.toByteArray(Charsets.UTF_8), 1, false)
            true
        } catch (e: MqttException) {
            Log.w("RelapseGuard", "sync publish failed: ${e.reasonCode}")
            false
        }
    }

    companion object {
        private const val KEEPALIVE_S = 60
        private const val TIMEOUT_S = 15
        private const val MAX_RECONNECT_MS = 120_000
        private const val DISCONNECT_MS = 2_000L
        private const val RETRY_MS = 60_000L

        @Volatile private var instance: SyncClient? = null

        fun get(context: Context): SyncClient = instance ?: synchronized(this) {
            instance ?: SyncClient(context.applicationContext).also { instance = it }
        }
    }
}
