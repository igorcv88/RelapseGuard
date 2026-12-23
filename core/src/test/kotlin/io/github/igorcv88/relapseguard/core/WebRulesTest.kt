package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebRulesTest {
    @Test fun dnsLabelsMatchNameAndSubdomains() {
        // 09 instagram 03 com 00
        assertEquals("09696e7374616772616d03636f6d00", WebRules.dnsHex("instagram.com"))
    }

    @Test fun sniExactNameIsLengthPrefixed() {
        assertEquals("000b6578616d706c652e6f7267", WebRules.sniHex("example.org"))
    }

    @Test fun fourRulesPerDomainDeterministic() {
        val r = WebRules.rules(setOf("tinder.com", "example.org"))
        assertEquals(8, r.size)
        assertTrue(r.first().contains(".example.org"))
        assertEquals(r, WebRules.rules(setOf("example.org", "tinder.com")))
    }

    @Test fun rejectsShellMetacharactersAndUppercase() {
        listOf("a.com;reboot", "Example.org", "x", "a..com", "-j.com").forEach { d ->
            assertFailsWith<IllegalArgumentException> { WebRules.rules(setOf(d)) }
        }
    }

    @Test fun browserQuicFallbackRestrictsOnlyAppUidsInOrder() {
        val r = WebRules.browserQuicFallbackRules(setOf(0, 1000, 10250, 10120))
        assertEquals(
            listOf(
                "-p udp --dport 443 -m owner --uid-owner 10120 -j REJECT",
                "-p udp --dport 443 -m owner --uid-owner 10250 -j REJECT",
            ),
            r,
        )
    }
}

class PlaceholderIdentityTest {
    private val ours = "ab".repeat(32)

    @Test fun oursOnlyWithMarkerAndCertificate() {
        assertEquals(PlaceholderIdentity.OURS, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, ours.uppercase(), ours))
    }

    @Test fun markerWithOtherCertificateIsForeign() {
        assertEquals(PlaceholderIdentity.FOREIGN, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, "cd".repeat(32), ours))
        assertEquals(PlaceholderIdentity.FOREIGN, PlaceholderIdentityCheck.classify(true, "1.0", ours, ours))
    }

    @Test fun unreadableIsInconclusiveNotAbsent() {
        assertEquals(PlaceholderIdentity.INCONCLUSIVE, PlaceholderIdentityCheck.classify(null, null, null, ours))
        assertEquals(PlaceholderIdentity.INCONCLUSIVE, PlaceholderIdentityCheck.classify(true, Placeholder.VERSION_NAME, null, ours))
        assertEquals(PlaceholderIdentity.ABSENT, PlaceholderIdentityCheck.classify(false, null, null, ours))
    }
}
