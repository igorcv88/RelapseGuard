package io.github.igorcv88.relapseguard.core

import com.android.apksig.ApkVerifier
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlaceholderTest {
    private val template = File(System.getProperty("relapseguard.template")).readBytes()

    @Test fun renamesPackageAndSignsVerifiably() {
        val dir = createTempDirectory("rg-ph").toFile()
        val ks = File(dir, "k.p12")
        val p = ProcessBuilder(
            "keytool", "-genkeypair", "-keystore", ks.path, "-storetype", "PKCS12", "-storepass", "testpass",
            "-alias", "rg", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=Test",
        ).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        assertEquals(0, p.waitFor())
        val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "testpass".toCharArray()) } }
        val key = store.getKey("rg", "testpass".toCharArray()) as PrivateKey
        val cert = store.getCertificate("rg") as X509Certificate

        val unsigned = File(dir, "u.apk").apply { writeBytes(Placeholder.unsignedApk(template, "com.example.labtarget")) }
        val signed = File(dir, "s.apk")
        Placeholder.sign(unsigned, signed, key, cert)

        val result = ApkVerifier.Builder(signed).build().verify()
        assertTrue(result.isVerified, result.errors.toString())
        assertTrue(result.isVerifiedUsingV2Scheme)
        val manifest = ZipFile(signed).use { z -> z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes() }
        val utf16 = String(manifest, Charsets.UTF_16LE)
        assertTrue("com.example.labtarget" in utf16)
        assertTrue(Placeholder.TEMPLATE_PACKAGE !in utf16)
        dir.deleteRecursively()
    }

    @Test fun rejectsInvalidOrTooLongNames() {
        assertFailsWith<IllegalArgumentException> { Placeholder.unsignedApk(template, "com.x; reboot") }
        assertFailsWith<IllegalArgumentException> { Placeholder.unsignedApk(template, "a." + "b".repeat(300)) }
    }
}

class PlaceholderPlannerTest {
    @Test fun onlyMissingPackagesGetPlaceholdersAndRealAppsAreNeverRemoved() {
        val p = PlaceholderPlanner.plan(
            desired = setOf("com.a", "com.b", "com.c"),
            realInstalled = setOf("com.a"),
            placeholdersInstalled = setOf("com.b", "com.old"),
            ledger = setOf("com.b", "com.old"),
        )
        assertEquals(setOf("com.c"), p.toInstall)
        assertEquals(setOf("com.old"), p.toRemove)
        assertEquals(setOf("com.b", "com.old", "com.c"), p.ledgerWithIntent)
    }

    @Test fun ledgerKeepsFailedDesiredAndDropsRemoved() {
        val l = PlaceholderPlanner.resolve(setOf("com.b", "com.c", "com.old"), placeholdersInstalled = setOf("com.b"), desired = setOf("com.b", "com.c"))
        assertEquals(setOf("com.b", "com.c"), l)
    }

    @Test fun versionNameParsed() {
        assertEquals(Placeholder.VERSION_NAME, PmOutput.versionName("  Package [x]\n    versionName=relapseguard-placeholder\n"))
    }
}
