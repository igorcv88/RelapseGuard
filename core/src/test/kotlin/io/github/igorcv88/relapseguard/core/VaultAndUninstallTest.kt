package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VaultAndUninstallTest {
    private val h = PolicyLimits.HOUR_MS
    private val m = 60_000L
    private val t0 = 1_800_000_000_000L
    private val signerCert = "aa".repeat(32)
    private val oldPhCert = "bb".repeat(32)
    private val impostorCert = "cc".repeat(32)

    @Test fun vaultRoundTripTamperRejectionAntiRollbackAndHkdfProfileContinuity() {
        val masterKey = VaultCodec.generateMasterKey()
        val deviceId = "dev-vault-0001"
        val now = Now(t0, 10_000, "boot-1", t0)

        // Deriva chave HMAC de perfis via HKDF e cadastra perfil sem texto claro.
        val profKey1 = VaultCodec.deriveProfileHmacKey(masterKey, deviceId)
        val digest1 = VaultCodec.profileDigest(profKey1)
        val (reg, _) = ProfileRegistry().add("target.profile", "p1", now, digest1)
        val state = PersistedState(
            deviceId = deviceId,
            policy = Policy(version = 2, datingAlwaysBlocked = true),
            profiles = reg,
            placeholders = setOf("com.tinder"),
        )
        val payload = VaultPayload(
            state = state,
            syncStateJson = SyncCodec.encode(SyncState(outSeq = 42)),
            syncConfigJson = """{"host":"192.168.1.10","port":8883}""",
            syncHmacKeyHex = "11".repeat(32),
            ownedPlaceholderCertSha256s = setOf(oldPhCert),
            installEpoch = 2,
            vaultGeneration = 5,
            cleanUninstallPrepared = false,
        )
        val sealed = VaultCodec.seal(masterKey, payload, signerCert)
        assertFalse(sealed.contains("target.profile"))

        // Round-trip íntegro.
        val ok = assertIs<VaultOpenResult.Ok>(VaultCodec.open(masterKey, sealed, signerCert, minGeneration = 5))
        assertEquals(payload, ok.payload)

        // Simula destruição do AndroidKeyStore após desinstalação: deriva novamente via HKDF e o perfil continua casando.
        val profKey2 = VaultCodec.deriveProfileHmacKey(masterKey, ok.payload.state.deviceId)
        val digest2 = VaultCodec.profileDigest(profKey2)
        assertNotNull(ok.payload.state.profiles.match("target.profile", digest2))

        // Adulteração de 1 bit no ciphertext falha na tag GCM.
        val tamperedObj = JSONObject(sealed)
        val ct = java.util.Base64.getDecoder().decode(tamperedObj.getString("ct_b64"))
        ct[0] = (ct[0].toInt() xor 0x01).toByte()
        tamperedObj.put("ct_b64", java.util.Base64.getEncoder().encodeToString(ct))
        assertIs<VaultOpenResult.AuthFailed>(VaultCodec.open(masterKey, tamperedObj.toString(), signerCert))

        // Certificado de assinatura diferente no AAD é recusado.
        assertIs<VaultOpenResult.AuthFailed>(VaultCodec.open(masterKey, sealed, "ff".repeat(32)))

        // Rollback (vaultGeneration < minGeneration) é detectado e recusado.
        val rb = assertIs<VaultOpenResult.RollbackDetected>(VaultCodec.open(masterKey, sealed, signerCert, minGeneration = 6))
        assertEquals(5L, rb.seenGeneration)
        assertEquals(6L, rb.minGeneration)
    }

    @Test fun postReinstallReconcilePreservesRemainingTimeAndRecognizesOldPlaceholderCerts() {
        val eng = SessionEngine("dev-reinstall", { "id-${System.nanoTime()}" })
        val start = Now(t0, 10_000, "boot-1", t0)
        val policy = Policy(version = 2, datingAlwaysBlocked = true)
        val (es, _) = eng.startLocal(EngineState(), start, policy, 2, EventType.VOLUNTARY, RiskCode.VOLUNTARY)

        // 1. Reinstalação no MESMO boot após 45 min ausente: retoma em 5 h 15 min (não reinicia para 6 h).
        val after45mSameBoot = Now(t0 + 45 * m, 10_000 + 45 * m, "boot-1", t0 + 45 * m)
        val lockedSame = assertIs<FlowStatus.Locked>(eng.status(es, after45mSameBoot, policy))
        assertEquals(6 * h - 45 * m, lockedSame.remainingMs)

        // 2. Reinstalação APÓS reboot com hora confiável (+2 h): retoma em 4 h.
        val after2hReboot = Now(t0 + 2 * h, 5_000, "boot-2", t0 + 2 * h)
        val lockedReboot = assertIs<FlowStatus.Locked>(eng.status(es, after2hReboot, policy))
        assertEquals(4 * h, lockedReboot.remainingMs)

        // 3. Reinstalação após expiração (+7 h): sessão encerra e preserva política permanente DATING.
        val after7hReboot = Now(t0 + 7 * h, 5_000, "boot-2", t0 + 7 * h)
        val ticked = eng.tick(es, after7hReboot)
        assertTrue(ticked.sessions.isEmpty())
        assertEquals(FlowStatus.Ready(setOf(Category.DATING)), eng.status(ticked, after7hReboot, policy))

        // 4. Histórico autenticado de certificados reconhece placeholder pré-reinstalação como OURS e rejeita impostor.
        val currentCert = "dd".repeat(32)
        val trustedCerts = setOf(oldPhCert, currentCert)
        assertEquals(PlaceholderIdentity.OURS, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, oldPhCert, trustedCerts))
        assertEquals(PlaceholderIdentity.OURS, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, currentCert, trustedCerts))
        assertEquals(PlaceholderIdentity.FOREIGN, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, impostorCert, trustedCerts))
    }

    @Test fun uninstallGateBlocksWhileActiveOrWithAnyResidueAndUnlocksWhenClean() {
        val lcActive = AgentLifecycle(AgentMode.ACTIVE)
        assertFalse(lcActive.isUninstallAuthorized())
        assertEquals(UninstallStage.PROTECTED, lcActive.stage(t0))
        assertFalse(UninstallGate.canUnlock(lcActive.isUninstallAuthorized(), 0, 0, 0))

        // Autorizado por carência de 48 h ou concessão A07, mas ainda com resíduo -> bloqueado!
        val lcA07 = lcActive.authorizeA07Uninstall()
        assertTrue(lcA07.isUninstallAuthorized())
        assertEquals(UninstallStage.READY_TO_CLEAN, lcA07.stage(t0))
        assertFalse(UninstallGate.canUnlock(true, ownedSuspensions = 1, ownedPlaceholders = 0, webRules = 0))
        assertFalse(UninstallGate.canUnlock(true, ownedSuspensions = 0, ownedPlaceholders = 2, webRules = 0))
        assertFalse(UninstallGate.canUnlock(true, ownedSuspensions = 0, ownedPlaceholders = 0, webRules = 4))

        // Somente com zero resíduos próprios libera UNINSTALL_UNLOCKED (janela de 15 min).
        assertTrue(UninstallGate.canUnlock(true, ownedSuspensions = 0, ownedPlaceholders = 0, webRules = 0))
        val unlocked = lcA07.markUninstallUnlocked(t0)
        assertEquals(UninstallStage.UNINSTALL_UNLOCKED, unlocked.stage(t0 + 5 * m))
        // Após 15 min a janela expira automaticamente.
        assertEquals(UninstallStage.READY_TO_CLEAN, unlocked.promote(Now(t0 + 16 * m, 16 * m, "b1"), false).stage(t0 + 16 * m))
    }

    @Test fun ackIncludesOptionalSanitizedHealthAndPreservesLegacyCompatibility() {
        val mac = EnvelopeCodec.hmac(ByteArray(32) { 0x22 })
        val sync = SyncCore("dev-ack-1", mac)
        val (_, legacyRaw) = sync.ack(SyncState(), 10L, mapOf("execution" to "applied"), t0)
        val legacyEnv = assertIs<Opened.Ok>(EnvelopeCodec.open(mac, legacyRaw)).envelope
        assertFalse(JSONObject(legacyEnv.body).has("health"))

        val health = mapOf(
            "agent_mode" to "active",
            "root" to "ok",
            "admin" to "ok",
            "a11y" to "ok",
            "storage" to "ok",
            "install_epoch" to 2,
            "boot_seq" to "a1b2c3d4",
        )
        val (_, healthRaw) = sync.ack(SyncState(outSeq = 1), 11L, mapOf("execution" to "applied"), t0 + 1_000, health)
        val healthEnv = assertIs<Opened.Ok>(EnvelopeCodec.open(mac, healthRaw)).envelope
        val body = JSONObject(healthEnv.body)
        assertEquals(2, body.getJSONObject("health").getInt("install_epoch"))
        assertEquals("ok", body.getJSONObject("health").getString("admin"))
    }
}
