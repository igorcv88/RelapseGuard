package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DetectionTest {
    private val t0 = Now(wallMs = 1_000_000, elapsedMs = 10_000, bootId = "b1", trustedWallMs = null)
    private fun later(ms: Long) = t0.copy(wallMs = t0.wallMs + ms, elapsedMs = t0.elapsedMs + ms)
    private val ig = "com.instagram.android"
    private val lab = "io.github.igorcv88.relapseguard.lab.social"
    private fun engine() = RiskEngine(setOf(ig, lab), setOf(lab))
    private val dg = ProfileRegistry.saltedSha256("salt")
    private fun reg(vararg names: String, test: Boolean = false) = names.foldIndexed(ProfileRegistry()) { i, r, n ->
        r.add(n, "p$i", t0, dg, test).first
    }

    @Test fun normalizesUsernamesStrictly() {
        assertEquals("ana.b_1", ProfileNormalizer.normalize(" @Ana.B_1 "))
        listOf("a..b", ".ab", "ab.", "12:30", "123", "com espaço", "x".repeat(31), "").forEach { assertNull(ProfileNormalizer.normalize(it), it) }
    }

    @Test fun registryStoresNoPlaintext() {
        val r = reg("someone.real")
        val p = r.profiles.single()
        assertFalse(p.digest.contains("someone"))
        assertFalse(p.label.contains("someone"))
        assertEquals(p, r.match("someone.real", dg))
        assertNull(r.match("someone.real", ProfileRegistry.saltedSha256("other-salt")))
    }

    @Test fun realRemovalWaitsGraceTestRemovalIsImmediate() {
        var r = reg("someone.real")
        val (r2, ch) = r.requestRemoval("p0", t0)
        assertIs<ProfileChange.RemovalScheduled>(ch)
        assertEquals(1, r2.promote(later(PolicyLimits.REDUCTION_GRACE_MS - 1)).profiles.size)
        assertEquals(0, r2.promote(later(PolicyLimits.REDUCTION_GRACE_MS)).profiles.size)
        r = reg("lab_profile", test = true)
        assertEquals(ProfileChange.Removed, r.requestRemoval("p0", t0).second)
    }

    @Test fun triggersOnExactHeaderMatchAndDedupesPerWindow() {
        val e = engine()
        val r = reg("someone.real")
        val s = ContextSignal(ig, ContextKind.HEADER, CandidateExtractor.fromLabels(listOf("someone.real")), "w1", 0)
        assertIs<Decision.Trigger>(e.evaluate(s, r, dg))
        assertIs<Decision.Duplicate>(e.evaluate(s.copy(elapsedMs = 5_000), r, dg))
        // Mudança de contexto (outra janela) invalida a deduplicação anterior.
        assertIs<Decision.Trigger>(e.evaluate(s.copy(windowKey = "w2", elapsedMs = 6_000), r, dg))
    }

    @Test fun ignoresLongTextsPartialNamesAndUnregistered() {
        val e = engine()
        val r = reg("someone.real")
        val long = "Hoje conversei com someone.real sobre um assunto qualquer e outras palavras que não importam aqui"
        assertEquals(Decision.None, e.evaluate(ContextSignal(ig, ContextKind.HEADER, CandidateExtractor.fromLabels(listOf(long)), "w", 0), r, dg))
        assertEquals(Decision.None, e.evaluate(ContextSignal(ig, ContextKind.SEARCH, CandidateExtractor.fromLabels(listOf("someone.rea")), "w", 0), r, dg))
        assertEquals(Decision.None, e.evaluate(ContextSignal(ig, ContextKind.HEADER, CandidateExtractor.fromLabels(listOf("other.person")), "w", 0), r, dg))
        assertEquals(Decision.None, e.evaluate(ContextSignal("com.other.app", ContextKind.HEADER, setOf("someone.real"), "w", 0), r, dg))
    }

    @Test fun testProfilesOnlyInLabAndRealProfilesNeverInLab() {
        val e = engine()
        val r = reg("lab_profile", test = true).add("someone.real", "real", t0, dg).first
        // Perfil de teste no app real: só observação, nunca gatilho.
        assertEquals(Decision.Observed("p0", ContextKind.HEADER), e.evaluate(ContextSignal(ig, ContextKind.HEADER, setOf("lab_profile"), "w", 0), r, dg))
        assertEquals(Decision.None, e.evaluate(ContextSignal(lab, ContextKind.HEADER, setOf("someone.real"), "w", 0), r, dg))
        val d = e.evaluate(ContextSignal(lab, ContextKind.SEARCH, setOf("lab_profile"), "lab-w", 0), r, dg)
        assertTrue(d is Decision.Trigger && d.test)
    }

    @Test fun contextInvalidationClearsDedupeInSingleActivityAppsAndSupportsCompose() {
        val e = engine()
        val r = reg("someone.real")
        val s = ContextSignal(ig, ContextKind.HEADER, setOf("someone.real"), "ig:1:HEADER", 0)
        assertIs<Decision.Trigger>(e.evaluate(s, r, dg))
        assertIs<Decision.Duplicate>(e.evaluate(s.copy(elapsedMs = 1_000), r, dg))
        assertEquals(1, e.invalidatePackage(ig))
        assertEquals(0, e.invalidatePackage(ig))
        assertIs<Decision.Trigger>(e.evaluate(s.copy(elapsedMs = 2_000), r, dg))
        val comp = ContextSignal(ig, ContextKind.COMPOSE, setOf("someone.real"), "ig:1:COMPOSE", 3_000)
        val cd = e.evaluate(comp, r, dg)
        assertTrue(cd is Decision.Trigger && cd.kind == ContextKind.COMPOSE)
    }
}
