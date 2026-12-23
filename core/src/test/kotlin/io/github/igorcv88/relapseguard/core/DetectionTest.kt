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

    @Test fun displayNameAndPositionAloneDoNotProveIdentity() {
        val e = engine()
        val r = reg("ana")
        // Nome de exibição composto separado por espaço simples NÃO pode ser quebrado em "ana".
        assertTrue(CandidateExtractor.fromLabels(listOf("Ana Maria", "Mensagem para ana")).isEmpty())
        // Handle único ou @ explícito ou delimitador estrutural continuam sendo extraídos.
        assertEquals(setOf("ana"), CandidateExtractor.fromLabels(listOf("ana")))
        assertEquals(setOf("ana"), CandidateExtractor.fromLabels(listOf("Ana Maria · @ana")))
        assertEquals(setOf("ana"), CandidateExtractor.fromLabels(listOf("Ana Maria\nana")))

        // Sem evidência estrutural de superfície (apenas posição na tela), SurfaceClassifier retorna UNKNOWN.
        val unknownSurface = SurfaceClassifier.classify(ScreenSnapshot(), EventHint.WINDOW_OR_CONTENT)
        assertEquals(InstagramSurface.UNKNOWN, unknownSurface)
        assertNull(SurfaceClassifier.contextKindFor(unknownSurface))
        assertEquals(Decision.None, e.evaluate(ContextSignal(ig, ContextKind.HEADER, CandidateExtractor.fromLabels(listOf("Ana Silva")), "w", 0), r, dg))
    }

    @Test fun managementMenuSuppressesOnlyWithConcreteActionsAndHasModalNegativeControls() {
        // Long-press na lista de conversas com ações de gerenciamento -> suprimido.
        val mgmt = ScreenSnapshot(isModalWindow = true, managementActionCount = 3, hasInboxListShell = true, hasThreadStructuralCue = true)
        assertEquals(InstagramSurface.MANAGEMENT_MENU, SurfaceClassifier.classify(mgmt, EventHint.WINDOW_OR_CONTENT))
        assertNull(SurfaceClassifier.contextKindFor(InstagramSurface.MANAGEMENT_MENU))

        // Controle negativo: janela modal SEM ações de gerenciamento (ex.: overlay de perfil ou thread) NÃO é suprimida!
        val modalProfile = ScreenSnapshot(isModalWindow = true, managementActionCount = 0, hasProfileStructuralCue = true)
        assertEquals(InstagramSurface.PROFILE_HEADER, SurfaceClassifier.classify(modalProfile, EventHint.WINDOW_OR_CONTENT))
        assertEquals(ContextKind.HEADER, SurfaceClassifier.contextKindFor(InstagramSurface.PROFILE_HEADER))

        val modalThread = ScreenSnapshot(isModalWindow = true, managementActionCount = 1, hasThreadStructuralCue = true)
        assertEquals(InstagramSurface.THREAD_HEADER, SurfaceClassifier.classify(modalThread, EventHint.WINDOW_OR_CONTENT))
    }

    @Test fun distinguishesThreadOpenFromIndependentComposerDetectionAndIgnoresComments() {
        // 1. Abertura de conversa privada (THREAD_HEADER)
        val threadSnap = ScreenSnapshot(hasThreadStructuralCue = true)
        assertEquals(InstagramSurface.THREAD_HEADER, SurfaceClassifier.classify(threadSnap, EventHint.WINDOW_OR_CONTENT))
        assertEquals(ContextKind.HEADER, SurfaceClassifier.contextKindFor(InstagramSurface.THREAD_HEADER))

        // 2. Composição em conversa privada (DM_COMPOSER) testada independentemente sem depender da abertura ter disparado.
        val e = engine()
        val r = reg("someone.real")
        val composerSnap = ScreenSnapshot(hasThreadStructuralCue = true, hasComposerCue = true)
        val surface = SurfaceClassifier.classify(composerSnap, EventHint.FOCUSED)
        assertEquals(InstagramSurface.DM_COMPOSER, surface)
        val kind = SurfaceClassifier.contextKindFor(surface)!!
        assertEquals(ContextKind.COMPOSE, kind)
        // Sem ter avaliado THREAD_HEADER antes, o foco no compositor dispara independentemente.
        val d = e.evaluate(ContextSignal(ig, kind, setOf("someone.real"), "ig:9:COMPOSE", 1_000), r, dg)
        assertTrue(d is Decision.Trigger && d.kind == ContextKind.COMPOSE)

        // 3. Comentário em post/reel com texto igual ao handle NÃO é SEARCH_INPUT nem DM_COMPOSER.
        val commentSnap = ScreenSnapshot(hasFeedOrStoriesShell = true, hasCommentOrCaptionCue = true, hasComposerCue = true)
        assertEquals(InstagramSurface.UNKNOWN, SurfaceClassifier.classify(commentSnap, EventHint.TEXT_CHANGED))
        assertEquals(InstagramSurface.UNKNOWN, SurfaceClassifier.classify(commentSnap, EventHint.FOCUSED))

        // 4. Pesquisa deliberada vs lista de conversas vs feed/stories.
        assertEquals(InstagramSurface.SEARCH_INPUT, SurfaceClassifier.classify(ScreenSnapshot(hasSearchInputCue = true), EventHint.TEXT_CHANGED))
        assertEquals(InstagramSurface.INBOX_LIST, SurfaceClassifier.classify(ScreenSnapshot(hasInboxListShell = true), EventHint.WINDOW_OR_CONTENT))
        assertEquals(InstagramSurface.FEED_OR_STORIES, SurfaceClassifier.classify(ScreenSnapshot(hasFeedOrStoriesShell = true), EventHint.WINDOW_OR_CONTENT))
    }

    @Test fun experimentalModeIsolationOneShotAndStableUpgradeCleanup() {
        val personal = reg("personal.user")
        // Build estável recusa armar.
        assertIs<ExperimentalDetectorTest.ArmResult.Rejected>(
            ExperimentalDetectorTest().arm("public.account", personal, dg, hasActiveRealSession = false, experimentalBuildEnabled = false),
        )
        // Rejeita perfil pessoal já cadastrado.
        assertIs<ExperimentalDetectorTest.ArmResult.Rejected>(
            ExperimentalDetectorTest().arm("personal.user", personal, dg, hasActiveRealSession = false, experimentalBuildEnabled = true),
        )
        // Rejeita durante sessão real ativa.
        assertIs<ExperimentalDetectorTest.ArmResult.Rejected>(
            ExperimentalDetectorTest().arm("public.account", personal, dg, hasActiveRealSession = true, experimentalBuildEnabled = true),
        )
        // Arma com perfil público institucional, dispara uma única vez por 120 s e desarma automaticamente.
        val armed = assertIs<ExperimentalDetectorTest.ArmResult.Armed>(
            ExperimentalDetectorTest().arm("public.account", personal, dg, hasActiveRealSession = false, experimentalBuildEnabled = true),
        ).next
        assertEquals(ExperimentalState.ARMED, armed.state)
        val running = armed.tryTrigger(setOf("public.account"), dg, t0, experimentalBuildEnabled = true)!!
        assertEquals(ExperimentalState.RUNNING, running.state)
        assertTrue(running.isRunning(t0, experimentalBuildEnabled = true))
        assertEquals(120_000L, running.remainingMs(t0, experimentalBuildEnabled = true))
        // Segundo disparo enquanto RUNNING é ignorado (one-shot).
        assertNull(running.tryTrigger(setOf("public.account"), dg, later(5_000), experimentalBuildEnabled = true))
        // Expiração após 120 s desarma completamente.
        val expired = running.tick(later(120_000), experimentalBuildEnabled = true)
        assertEquals(ExperimentalState.DISARMED, expired.state)
        assertFalse(expired.isRunning(later(120_000), experimentalBuildEnabled = true))

        // Atualização de build experimental (com teste RUNNING) para build estável (experimentalBuildEnabled=false)
        // limpa imediatamente o estado experimental sem deixar suspensões órfãs.
        val migrated = running.tick(later(10_000), experimentalBuildEnabled = false)
        assertEquals(ExperimentalState.DISARMED, migrated.state)
        assertNull(migrated.targetDigest)
        assertNull(migrated.anchor)
        assertFalse(migrated.isRunning(later(10_000), experimentalBuildEnabled = false))
    }

    @Test fun profileRemovalCanBeCancelledImmediately() {
        val r = reg("someone.real")
        val (scheduled, _) = r.requestRemoval("p0", t0)
        assertEquals(1, scheduled.pendingRemovals.size)
        val (cancelled, ok) = scheduled.cancelRemoval("p0")
        assertTrue(ok)
        assertTrue(cancelled.pendingRemovals.isEmpty())
        // Após 48 h o perfil permanece protegido porque a remoção foi cancelada.
        assertEquals(1, cancelled.promote(later(PolicyLimits.REDUCTION_GRACE_MS)).profiles.size)
    }

    @Test fun recognitionIsProvenByTheKeyInUseNotByCount() {
        val a = ProfileRegistry.saltedSha256("a")
        val b = ProfileRegistry.saltedSha256("b")
        val checkA = ProfileKeyCheck.of(a)
        val checkB = ProfileKeyCheck.of(b)
        val now = Now(1, 1, "boot-1")
        assertEquals(ProfileRecognition.NO_PROFILES, ProfileRegistry().add("rg_lab_profile", "t", now, a, test = true).first.recognition(checkA))
        val reg = ProfileRegistry().add("example.profile", "p", now, a).first
        assertEquals(ProfileRecognition.VERIFIED, reg.recognition(checkA))
        assertEquals(ProfileRecognition.REENROLL, reg.recognition(checkB))
        assertEquals(ProfileRecognition.UNVERIFIED, reg.recognition(null))
        // Cadastro antigo, sem verificador: digitar de novo comprova sem duplicar.
        val old = ProfileRegistry(reg.profiles.map { it.copy(keyCheck = null) })
        assertEquals(ProfileRecognition.UNVERIFIED, old.recognition(checkA))
        assertEquals(reg, old.add("example.profile", "p2", now, a).first)
    }

    @Test fun keyThatMadeTheProfilesIsKept() {
        val a = ProfileRegistry.saltedSha256("a")
        val reg = ProfileRegistry().add("example.profile", "p", Now(1, 1, "boot-1"), a).first
        val old = ProfileRegistry(reg.profiles.map { it.copy(keyCheck = null) })
        val check = ProfileKeyCheck.of(a)
        assertEquals(false, reg.shouldImportDerivedKey(check, "derived", preferExisting = false))
        assertEquals(true, reg.shouldImportDerivedKey("other", check, preferExisting = true))
        assertEquals(true, reg.shouldImportDerivedKey(null, "derived", preferExisting = true))
        assertEquals(false, old.shouldImportDerivedKey(check, "derived", preferExisting = true))
        assertEquals(true, old.shouldImportDerivedKey(check, "derived", preferExisting = false))
        assertEquals(true, ProfileRegistry().shouldImportDerivedKey(check, "derived", preferExisting = true))
    }
}
