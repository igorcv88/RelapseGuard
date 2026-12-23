package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StateStoreTest {
    private class MemorySlot(var content: String? = null) : StateSlot {
        var aside: String? = null
        override fun exists() = content != null
        override fun read() = content!!
        override fun write(raw: String) { content = raw }
        override fun setAside() { aside = content }
    }

    private val now = Now(1_800_000_000_000L, 1_000, "boot-1")
    private val good = PersistedState("device-good", policy = Policy(version = 7))
    private val primary = MemorySlot()
    private val backup = MemorySlot()
    private var ids = 0
    private fun store() = StateStore(primary, backup, { "device-new-${++ids}" })
    private fun corrupt() { primary.content = "{x"; backup.content = "" }

    private fun lock(s: PersistedState): PersistedState {
        var n = 0
        val (es, r) = SessionEngine(s.deviceId, { "id-%08d".format(++n) })
            .startLocal(s.engine, now, s.policy, 1, EventType.VOLUNTARY, RiskCode.VOLUNTARY)
        assertIs<StartResult.Started>(r)
        return s.copy(engine = es)
    }

    @Test fun firstRunCreatesAndPersists() {
        val s = store().load()
        assertEquals(s, store().load())
        assertEquals(primary.content, backup.content)
    }

    @Test fun backupThenMemoryRecoverUnreadablePrimary() {
        val st = store().apply { restore(good) }
        primary.content = "{x"
        assertEquals(good, st.load())
        assertTrue(st.recovered)
        corrupt()
        assertEquals(good, st.load())
        primary.content = null; backup.content = null
        assertEquals(good, st.load())
        assertFalse(st.fault)
        assertEquals(good, StateCodec.decode(primary.content!!))
    }

    @Test fun unreadableStateIsNeverOverwrittenAndDefaultsRestrictive() {
        corrupt()
        val st = store()
        val s = st.load()
        assertTrue(st.fault)
        assertTrue(s.policy.datingAlwaysBlocked)
        val locked = lock(s)
        st.save(locked)
        assertEquals("{x", primary.content)
        assertEquals("", backup.content)
        assertEquals(locked, st.load()) // sessão iniciada na falha continua valendo
    }

    @Test fun contentReadableAgainWinsAndKeepsNewSessions() {
        corrupt()
        val st = store()
        val locked = lock(st.load()).also(st::save)
        primary.content = StateCodec.encode(good)
        val back = st.load()
        assertFalse(st.fault)
        assertEquals(good.deviceId, back.deviceId)
        assertEquals(good.policy, back.policy)
        assertEquals(locked.engine.sessions, back.engine.sessions)
        assertEquals(back, store().load())
    }

    @Test fun vaultRestoreOrProvenLossEndsFaultKeepingOldContentAside() {
        corrupt()
        val a = store().apply { load(); restore(good) }
        assertFalse(a.fault)
        assertEquals(good, a.load())
        assertEquals("{x", primary.aside)

        corrupt()
        val b = store()
        val provisional = b.load()
        b.adoptProvisional()
        assertFalse(b.fault)
        assertEquals(provisional, store().load())
        // A saída normal de 48 h volta a poder ser contada e gravada.
        b.save(provisional.copy(lifecycle = provisional.lifecycle.requestDeactivation(now)))
        assertEquals(PolicyLimits.REDUCTION_GRACE_MS, store().load().lifecycle.graceRemainingMs(now))
    }
}
