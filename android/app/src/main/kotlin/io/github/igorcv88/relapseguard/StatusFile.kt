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
            .put("device_id", s.deviceId)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("experimental_build", BuildConfig.EXPERIMENTAL_E2E_BUILD)
            .put("reason", reason)
            .put("wall_ms", s.lastReconcileWallMs ?: 0L)
            .put("elapsed_ms", android.os.SystemClock.elapsedRealtime())
            .put("latency_ms", s.lastReconcileLatencyMs ?: -1L)
            .put("flow", if (flow is FlowStatus.Locked) "LOCKED" else "READY")
            .put("agent_mode", s.agentMode.name)
            .put("deactivation_grace_remaining_ms", s.deactivationGraceRemainingMs ?: JSONObject.NULL)
            .put("deactivation_confirm_remaining_ms", s.deactivationConfirmRemainingMs ?: JSONObject.NULL)
            .put("deactivation_confirmed", s.deactivationConfirmed)
            .put("applying", s.applying)
            .put("applying_stage", s.applyingStage ?: JSONObject.NULL)
            .put("remaining_ms", (flow as? FlowStatus.Locked)?.remainingMs ?: 0L)
            .put("blocked", JSONArray(flow?.blocked?.map { it.name }?.sorted() ?: emptyList<String>()))
            .put("test_package", s.testPackage ?: JSONObject.NULL)
            .put("root", s.root ?: JSONObject.NULL)
            .put("cross_user_events", s.crossUserEvents)
            .put("user_coverage", JSONObject(s.userCoverage.mapKeys { it.key.toString() }))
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
                    .put("hits", s.webHits)
                    .put("quic_fallback_active", s.webQuicFallbackActive),
            )
            .put(
                "detector",
                JSONObject()
                    .put("enabled", s.detectorEnabled)
                    .put("desired_enabled", s.policy.detectorDesiredEnabled)
                    .put("connected", DetectorStats.connectedAtElapsed > 0)
                    .put("on_demand", s.detectorOnDemand)
                    .put("monitored_foreground", DetectorStats.monitoredForeground ?: JSONObject.NULL)
                    .put("guard_heals", DetectorStats.guardHeals.get())
                    .put("guard_connect_ms", DetectorStats.guardConnectMs.get())
                    .put("profiles", s.profiles.count { !it.test })
                    .put("test_profiles", s.profiles.count { it.test })
                    .put("profile_recognition", s.profileRecognition.name)
                    .put("test_profile_recognized", s.testProfileRecognized)
                    .put("pending_removals", s.profileRemovals.size)
                    .put("events", DetectorStats.events.get())
                    .put("ig_events", DetectorStats.igEvents.get())
                    .put("signals", DetectorStats.signals.get())
                    .put("header_signals", DetectorStats.headerSignals.get())
                    .put("text_events", DetectorStats.textEvents.get())
                    .put("search_signals", DetectorStats.searchSignals.get())
                    .put("compose_signals", DetectorStats.composeSignals.get())
                    .put("triggers", DetectorStats.triggers.get())
                    .put("test_triggers", DetectorStats.testTriggers.get())
                    .put("experimental_triggers", DetectorStats.experimentalTriggers.get())
                    .put("management_menu_suppressed", DetectorStats.managementMenuSuppressed.get())
                    .put("duplicates", DetectorStats.duplicates.get())
                    .put("observed", DetectorStats.observed.get())
                    .put("observed_header", DetectorStats.observedHeader.get())
                    .put("observed_search", DetectorStats.observedSearch.get())
                    .put("observed_compose", DetectorStats.observedCompose.get())
                    .put("ig_root_mismatch", DetectorStats.igRootMismatch.get())
                    .put("ig_empty_candidates", DetectorStats.igEmptyCandidates.get())
                    .put("ig_nodes_limit_hit", DetectorStats.igNodesLimitHit.get())
                    .put("context_invalidations", DetectorStats.contextInvalidations.get())
                    .put("disconnects", DetectorStats.disconnects.get())
                    .put("last_surface", DetectorStats.lastSurface)
                    .put("last_decision", DetectorStats.lastDecision)
                    .put("last_observed_kind", DetectorStats.lastObservedKind)
                    .put("last_decision_latency_ms", DetectorStats.lastDecisionLatencyMs.get())
                    .put("last_trigger_to_enforce_ms", DetectorStats.lastTriggerToEnforceMs.get()),
            )
            .put(
                "experimental",
                JSONObject()
                    .put("state", s.experimentalTest.state.name)
                    .put("remaining_ms", s.experimentalRemainingMs)
                    .put("target_label", s.experimentalTest.targetLabel ?: JSONObject.NULL)
                    .put(
                        "metrics",
                        s.experimentalTest.lastMetrics?.let { m ->
                            JSONObject()
                                .put("surface", m.surface ?: JSONObject.NULL)
                                .put("context_kind", m.contextKind ?: JSONObject.NULL)
                                .put("decision_latency_ms", m.decisionLatencyMs)
                                .put("protection_start_latency_ms", m.protectionStartLatencyMs)
                                .put("effective_apply_latency_ms", m.effectiveApplyLatencyMs)
                                .put("restore_latency_ms", m.restoreLatencyMs)
                        } ?: JSONObject.NULL,
                    ),
            )
            .put(
                "sync",
                SyncClient.get(context).let { c ->
                    JSONObject().put("configured", s.syncConfigured).put("connected", c.connected).put("last_error", c.lastError)
                        .put("custodian_pinned", s.custodianPinned).put("pending_recovery", s.pendingRecovery.size)
                        .put("counters", JSONObject(SyncStore(context).state().counters))
                },
            )
            .put("timing", ReconcileTiming.last ?: JSONObject.NULL)
            .put("timing_placeholder", ReconcileTiming.lastPlaceholder ?: JSONObject.NULL)
            .put(
                "health",
                JSONObject()
                    .put("exact_alarm", context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms())
                    .put("battery_exempt", context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))
                    .put("watchdog_starts", EventStats.watchdogStarts.get())
                    .put("watchdog_restarts", EventStats.watchdogRestarts.get())
                    .put("watchdog_running", WatchdogService.running)
                    .put("watchdog_denied", EventStats.watchdogDenied.get())
                    .put("boot_events", JSONObject(EventStats.bootEvents.toMap()))
                    .put("root_probes", EventStats.rootProbes.get())
                    .put("root_missing_since_elapsed_ms", EventStats.rootMissingSince)
                    .put("root_returned_elapsed_ms", EventStats.rootReturnedAt)
                    .put("storage_recovered", s.storageRecovered)
                    .put("storage_fault", s.storageFault)
                    .put("backup_intact", s.backupIntact)
                    .put("boot_id_source", s.bootIdSource)
                    .put("uninstall_protection_active", s.uninstallProtectionActive)
                    .put("pm_uninstall_block_supported", s.pmUninstallBlockSupported ?: JSONObject.NULL)
                    .put("pm_uninstall_blocked", s.pmUninstallBlocked)
                    .put("uninstall_stage", s.uninstallStage.name)
                    .put("admin_disabled_unexpectedly", s.adminDisabledUnexpectedly)
                    .put("vault_ok", s.vaultOk)
                    .put("vault_generation", s.vaultGeneration)
                    .put("install_epoch", s.installEpoch)
                    .put("post_reinstall_orphan_state", s.postReinstallOrphanState),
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
