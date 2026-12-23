package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class StateCodecTest {
    @Test fun roundTripPreservesEverything() {
        var n = 0
        val engine = SessionEngine("device-aaaa", { "id-%08d".format(++n) })
        val now = Now(1_800_000_000_000L, 5_000, "boot-1", 1_800_000_000_000L)
        val (es, r) = engine.startLocal(EngineState(), now, Policy(version = 1), 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        assertIs<StartResult.Started>(r)
        val store = PolicyStore(Policy(version = 1))
        store.propose(Policy(version = 2, sessionDurationMs = 4 * PolicyLimits.HOUR_MS), now)
        val state = PersistedState(
            deviceId = "device-aaaa",
            engine = es,
            ledger = OwnershipLedger(setOf(PackageTarget(0, "com.example.a")), setOf(PackageTarget(150, "com.example.a")), emptySet()),
            policy = store.current,
            pendingPolicy = store.pending,
            testTargets = mapOf("id-00000002" to "com.example.test"),
            placeholders = setOf("com.example.ph"),
            testDomains = mapOf("s1" to "example.org"),
            profiles = ProfileRegistry(
                listOf(KnownProfile("p1", "ab".repeat(32), "a… (5)", 7, test = false, keyCheck = "ef".repeat(32))),
                listOf(PendingRemoval("p1", Anchor("b", 1, 2, null, null, null), 9)),
            ),
            lifecycle = AgentLifecycle(
                mode = AgentMode.ACTIVE,
                pendingDeactivation = PendingDeactivation(Anchor("boot-1", 5_000, 48 * PolicyLimits.HOUR_MS, now.trustedWallMs, 48 * PolicyLimits.HOUR_MS, "boot-1"), now.wallMs + 48 * PolicyLimits.HOUR_MS),
                confirmation = DeactivationConfirmation(Anchor("boot-1", 5_000, 9, null, null, null), confirmed = true),
            ),
            experimentalTest = ExperimentalDetectorTest(
                state = ExperimentalState.ARMED,
                targetDigest = "cd".repeat(32),
                targetLabel = "p… (6)",
                anchor = null,
                lastMetrics = ExperimentalMetrics("profile_header", "header", 15, 25, 350, 120),
            ),
        )
        assertEquals(state, StateCodec.decode(StateCodec.encode(state)))
    }

    @Test fun decodesLegacyV1StateWithoutNewOptionalFields() {
        val legacy = """
            {
              "state_version": 1,
              "device_id": "device-legacy",
              "policy": {"version": 1, "duration_ms": 21600000, "scope": ["instagram", "dating"], "dating_always_blocked": false},
              "pending_policy": null,
              "sessions": [],
              "seen_events": {},
              "outbox": [],
              "ledger": {"owned": [], "pending_suspend": [], "pending_restore": []},
              "test_targets": {}
            }
        """.trimIndent()
        val decoded = StateCodec.decode(legacy)
        assertEquals("device-legacy", decoded.deviceId)
        assertEquals(true, decoded.policy.detectorDesiredEnabled)
        assertEquals(AgentMode.ACTIVE, decoded.lifecycle.mode)
        assertEquals(null, decoded.lifecycle.confirmation)
        assertEquals(ExperimentalState.DISARMED, decoded.experimentalTest.state)
    }

    @Test fun profileWithoutKeyCheckDecodesAsUnproven() {
        val s = PersistedState("device-aaaa", profiles = ProfileRegistry(listOf(KnownProfile("p1", "ab", "a… (5)", 7))))
        val raw = StateCodec.encode(s).replace(",\"key_check\":null", "").replace("\"key_check\":null,", "")
        assertEquals(false, "key_check" in raw)
        assertEquals(s, StateCodec.decode(raw))
    }
}
