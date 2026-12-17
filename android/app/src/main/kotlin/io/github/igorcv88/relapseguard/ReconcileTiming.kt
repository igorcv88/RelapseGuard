package io.github.igorcv88.relapseguard

import android.os.SystemClock
import org.json.JSONObject

/**
 * B03/B07: decomposição de latência de uma reconciliação, só com nomes de fase e milissegundos
 * (sem package IDs). Exportada no status.json: última reconciliação e última que instalou
 * placeholder. Medição passiva; não altera a frequência de reconciliação.
 */
class ReconcileTiming(private val reason: String, private val queuedAt: Long) {
    private val start = SystemClock.elapsedRealtime()
    private var last = start
    private val phases = LinkedHashMap<String, Long>()
    private val flags = LinkedHashMap<String, Any>()

    fun mark(phase: String) {
        val now = SystemClock.elapsedRealtime()
        phases[phase] = (phases[phase] ?: 0) + (now - last)
        last = now
    }

    fun flag(name: String, value: Any) {
        flags[name] = value
    }

    fun finish(): JSONObject {
        val end = SystemClock.elapsedRealtime()
        val ev = EventStats.timeline()
        return JSONObject()
            .put("reason", reason)
            .put("queue_ms", start - queuedAt)
            .put("total_ms", end - start)
            .put("phases", JSONObject(phases as Map<*, *>))
            .put("flags", JSONObject(flags as Map<*, *>))
            .put("event_first_to_start_ms", ev.first?.let { start - it } ?: JSONObject.NULL)
            .put("event_last_to_start_ms", ev.second?.let { start - it } ?: JSONObject.NULL)
            .put("debounce_fired_to_start_ms", ev.third?.let { start - it } ?: JSONObject.NULL)
    }

    companion object {
        @Volatile var last: JSONObject? = null
        @Volatile var lastPlaceholder: JSONObject? = null
    }
}
