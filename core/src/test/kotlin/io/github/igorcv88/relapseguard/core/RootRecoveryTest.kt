package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RootRecoveryTest {
    private val policy = Policy(version = 1)
    private val now = Now(1_800_000_000_000L, 1_000, "boot-1")

    private fun state(device: String, permanent: Boolean, session: Boolean): PersistedState {
        var n = 0
        val eng = SessionEngine(device, newId = { "$device-%08d".format(++n) })
        val es = if (session) eng.startLocal(EngineState(), now, policy, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY).first else EngineState()
        return PersistedState(deviceId = device, engine = es, policy = policy.copy(datingAlwaysBlocked = permanent))
    }

    @Test fun probesFastThenSlow() {
        assertEquals(RootRetry.FAST_MS, RootRetry.delayMs(0))
        assertEquals(RootRetry.FAST_MS, RootRetry.delayMs(RootRetry.FAST_ATTEMPTS - 1))
        assertEquals(RootRetry.SLOW_MS, RootRetry.delayMs(RootRetry.FAST_ATTEMPTS))
        assertEquals(RootRetry.SLOW_MS, RootRetry.delayMs(Int.MAX_VALUE))
    }

    @Test fun lateRestoreKeepsVaultIdentityAndPermanentBlock() {
        val m = LateRestore.merge(state("device-vault", true, false), state("device-local", false, false))
        assertEquals("device-vault", m.deviceId)
        assertTrue(m.policy.datingAlwaysBlocked)
    }

    @Test fun lateRestoreNeverDropsLocalRestrictions() {
        val local = state("device-local", true, true)
        val m = LateRestore.merge(state("device-vault", false, true), local)
        assertEquals(2, m.engine.sessions.size)
        assertTrue(m.policy.datingAlwaysBlocked)
        // Repetir a fusão não duplica sessões.
        assertEquals(2, LateRestore.merge(m, local).engine.sessions.size)
        assertFalse(LateRestore.merge(state("device-vault", false, false), state("device-local", false, false)).policy.datingAlwaysBlocked)
    }
}
