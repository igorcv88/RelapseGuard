package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetectorGateTest {
    private val me = "a.b/a.b.Mon"

    @Test fun onOnlyWhileMonitoredAppIsForeground() {
        assertTrue(DetectorGate.shouldEnable(desired = true, needed = true, foreground = true, hold = false))
        assertFalse(DetectorGate.shouldEnable(desired = true, needed = true, foreground = false, hold = false))
    }

    @Test fun unknownForegroundFailsClosed() =
        assertTrue(DetectorGate.shouldEnable(desired = true, needed = true, foreground = null, hold = false))

    @Test fun policyPrevailsOverHoldAndForeground() =
        assertFalse(DetectorGate.shouldEnable(desired = false, needed = true, foreground = true, hold = true))

    @Test fun offWithoutProfilesUnlessHeld() {
        assertFalse(DetectorGate.shouldEnable(desired = true, needed = false, foreground = true, hold = false))
        assertTrue(DetectorGate.shouldEnable(desired = true, needed = false, foreground = false, hold = true))
    }

    @Test fun listEditsPreserveOtherServices() {
        assertEquals("x/y:$me", AccessibilityList.with("x/y", me))
        assertEquals(me, AccessibilityList.with(null, me))
        assertEquals("x/y:a.b/.Mon", AccessibilityList.with("x/y:a.b/.Mon", me))
        assertEquals("x/y:z/w", AccessibilityList.without("x/y:a.b/.Mon:z/w", me))
        assertEquals("", AccessibilityList.without(me, me))
        assertFalse(AccessibilityList.contains("a.b/a.b.Monitor", me))
    }

    @Test fun trackerFollowsLastEventPerApp() {
        val t = ForegroundTracker(setOf("ig", "lab"))
        t.onEvent("other", true)
        assertFalse(t.active)
        // Troca de tela dentro do app: pausa a antiga, retoma a nova.
        t.onEvent("ig", true); t.onEvent("ig", false); t.onEvent("ig", true)
        assertTrue(t.active)
        // Reprocessar a janela sobreposta chega ao mesmo estado.
        t.onEvent("ig", false); t.onEvent("ig", true)
        assertTrue(t.active)
        t.onEvent("ig", false)
        assertFalse(t.active)
    }
}
