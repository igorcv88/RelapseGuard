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
                listOf(KnownProfile("p1", "ab".repeat(32), "a… (5)", 7, test = false)),
                listOf(PendingRemoval("p1", Anchor("b", 1, 2, null, null), 9)),
            ),
        )
        assertEquals(state, StateCodec.decode(StateCodec.encode(state)))
    }
}
