package io.github.igorcv88.relapseguard.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogTest {
    private fun shipped(): ServiceCatalog =
        CatalogCodec.decode(File(System.getProperty("relapseguard.catalog")).readText())

    @Test fun shippedCatalogIsValid() {
        val c = shipped()
        assertEquals(emptyList(), CatalogValidator.validate(c))
        assertTrue(c.services.any { it.category == Category.INSTAGRAM })
        assertEquals(22, c.services.count { it.category == Category.DATING })
        assertEquals(24, c.enforceablePackages(setOf(Category.INSTAGRAM, Category.DATING)).size)
        assertEquals(27, c.enforceableDomains(setOf(Category.INSTAGRAM, Category.DATING)).size)
        // Todos os pacotes de relacionamento e domínios de relacionamento são official; apenas
        // cdninstagram.com e instagr.am seguem candidate por cautela contra CDN compartilhada.
        assertEquals(2, c.pendingVerification())
    }

    @Test fun candidatesAreNeverEnforced() {
        val c = shipped()
        // Enquanto a semente não for verificada, nada é aplicado e a pendência é explícita.
        val all = setOf(Category.INSTAGRAM, Category.DATING)
        val unverified = c.services.all { s -> s.packages.all { !it.evidence.enforceable } && s.domains.all { !it.evidence.enforceable } }
        if (unverified) {
            assertTrue(c.enforceablePackages(all).isEmpty())
            assertTrue(c.pendingVerification() > 0)
        }
    }

    private fun entry(id: String, pkgs: List<String> = emptyList(), hosts: List<String> = emptyList(), ev: Evidence = Evidence.CANDIDATE) =
        ServiceEntry(id, Category.DATING, pkgs.map { PackageRef(it, ev) }, hosts.map { DomainRef(it, ev) }, setOf(Surface.WEB), emptyList(), null)

    @Test fun rejectsCollateralAndCollisions() {
        val bad = ServiceCatalog(1, "2026-12-16", listOf(
            entry("a", pkgs = listOf("com.whatsapp"), hosts = listOf("fbcdn.net")),
            entry("b", hosts = listOf("google.com")),
            entry("c", pkgs = listOf("com.example.same"), hosts = listOf("example.org")),
            entry("d", pkgs = listOf("com.example.same"), hosts = listOf("app.example.org")),
            entry("e", hosts = listOf("*.bad")),
        ))
        val errors = CatalogValidator.validate(bad)
        assertTrue(errors.any { "protected package com.whatsapp" in it })
        assertTrue(errors.any { "fbcdn.net overlaps" in it })
        assertTrue(errors.any { "google.com overlaps" in it })
        assertTrue(errors.any { "package collision com.example.same" in it })
        assertTrue(errors.any { "app.example.org of d is under example.org" in it })
        assertTrue(errors.any { "invalid host *.bad" in it })
    }

    @Test fun enforceableEntriesNeedProvenance() {
        val c = ServiceCatalog(1, "2026-12-16", listOf(entry("example_x", pkgs = listOf("com.example.x"), ev = Evidence.OBSERVED_LOCAL)))
        assertTrue(CatalogValidator.validate(c).any { "need sources" in it })
        val ok = c.copy(services = c.services.map { it.copy(sources = listOf("local:inventory"), verifiedOn = "2026-12-16") })
        assertEquals(emptyList(), CatalogValidator.validate(ok))
        assertEquals(setOf("com.example.x"), ok.enforceablePackages(setOf(Category.DATING)))
        assertTrue(ok.enforceablePackages(setOf(Category.INSTAGRAM)).isEmpty())
    }
}
