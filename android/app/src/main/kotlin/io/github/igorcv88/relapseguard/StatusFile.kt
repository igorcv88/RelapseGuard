package io.github.igorcv88.relapseguard

import android.content.Context
import android.util.AtomicFile
import io.github.igorcv88.relapseguard.core.FlowStatus
import org.json.JSONArray
import org.json.JSONObject

/**
 * Estado sanitizado para o harness físico, em armazenamento DE (legível só pelo app e por root).
 * Contém apenas package IDs de alvos e números; nada de conteúdo de apps ou identificadores pessoais.
 */
object StatusFile {
    const val NAME = "status.json"

    fun write(context: Context, s: Snapshot, reason: String, ownedCount: Int) {
        val flow = s.flow
        val o = JSONObject()
            .put("schema", 1)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("reason", reason)
            .put("wall_ms", s.lastReconcileWallMs ?: 0L)
            .put("elapsed_ms", android.os.SystemClock.elapsedRealtime())
            .put("latency_ms", s.lastReconcileLatencyMs ?: -1L)
            .put("flow", if (flow is FlowStatus.Locked) "LOCKED" else "READY")
            .put("remaining_ms", (flow as? FlowStatus.Locked)?.remainingMs ?: 0L)
            .put("blocked", JSONArray(flow?.blocked?.map { it.name }?.sorted() ?: emptyList<String>()))
            .put("test_package", s.testPackage ?: JSONObject.NULL)
            .put("root", s.root ?: JSONObject.NULL)
            .put("cross_user_events", s.crossUserEvents)
            .put("coverage", JSONObject(s.coverage.byCapability.mapKeys { it.key.name }.mapValues { it.value.name }))
            .put(
                "targets",
                JSONArray(
                    s.targets.entries.sortedBy { "${it.key.userId}:${it.key.packageName}" }.map {
                        JSONObject().put("user", it.key.userId).put("package", it.key.packageName).put("state", it.value.name)
                    },
                ),
            )
            .put("owned_count", ownedCount)
            .put("placeholders", JSONArray(s.placeholders.sorted()))
            .put("placeholder_failures", JSONArray(s.placeholderFailures.sorted()))
            .put("inconclusive", JSONArray(s.inconclusive.sorted()))
            .put(
                "events",
                JSONObject()
                    .put("mode", EventStats.mode)
                    .put("registered_elapsed_ms", EventStats.registeredAtElapsed)
                    .put("counts", JSONObject(EventStats.counts.toMap()))
                    .put("last_event_to_reconcile_ms", EventStats.lastEventToReconcileMs)
                    .put("query_all_packages", context.checkSelfPermission("android.permission.QUERY_ALL_PACKAGES") == android.content.pm.PackageManager.PERMISSION_GRANTED),
            )
            .put(
                "download",
                JSONObject()
                    .put("sessions_abandoned", EventStats.sessionsAbandoned.get())
                    .put("abandon_failures", EventStats.sessionAbandonFailures.get()),
            )
            .put(
                "web",
                JSONObject()
                    .put("domains", JSONArray(s.webDomains.filter { it in io.github.igorcv88.relapseguard.core.WebRules.TEST_DOMAINS }.sorted()))
                    .put("domain_count", s.webDomains.size)
                    .put("rules_ok", s.webRulesOk ?: JSONObject.NULL)
                    .put("hits", s.webHits),
            )
        val f = AtomicFile(java.io.File(context.createDeviceProtectedStorageContext().filesDir, NAME))
        val out = f.startWrite()
        try {
            out.write(o.toString(2).toByteArray())
            f.finishWrite(out)
        } catch (e: java.io.IOException) {
            f.failWrite(out)
            throw e
        }
    }
}
