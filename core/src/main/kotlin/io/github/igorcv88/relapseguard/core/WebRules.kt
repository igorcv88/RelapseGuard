package io.github.igorcv88.relapseguard.core

/**
 * B3: bloqueio web/rede por nome de host, sem interceptar TLS e sem bloquear IPs compartilhados.
 * Duas regras por domínio, numa cadeia própria (`rg_web`) ligada ao OUTPUT de iptables/ip6tables:
 *  - TLS (TCP 443): SNI do ClientHello contendo `.dominio` ou exatamente `dominio` → REJECT/RST;
 *  - DNS em texto claro (UDP/TCP 53): rótulos `|n|dominio|...|00|` → DROP.
 * Limites declarados: DNS cifrado (DoT/DoH) não é visto, mas o SNI continua; QUIC (UDP 443) e ECH
 * escondem o SNI. Por isso a cobertura WEB nunca é reportada como completa.
 */
object WebRules {
    const val CHAIN = "rg_web"
    private val HOST = Regex("^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    /** Domínios de teste aceitos pelo harness: reservados pela IANA (RFC 2606), sem efeito em serviços reais. */
    val TEST_DOMAINS = setOf("example.org", "example.net")

    /** Pacotes conhecidos de navegadores Android para fallback seletivo de QUIC (UDP 443 -> TCP 443). */
    val KNOWN_BROWSER_PACKAGES: List<String> = listOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.sec.android.app.sbrowser",
        "org.mozilla.firefox",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.opera.browser",
        "com.duckduckgo.mobile.android",
    )

    fun valid(host: String) = HOST.matches(host)

    /** Argumentos de `iptables -A rg_web …` para o conjunto de domínios, em ordem determinística. */
    fun rules(domains: Set<String>): List<String> = domains.sorted().flatMap { d ->
        require(valid(d)) { "invalid domain" }
        listOf(
            "-p tcp --dport 443 -m string --string .$d --algo bm -j REJECT --reject-with tcp-reset",
            "-p tcp --dport 443 -m string --hex-string '|${sniHex(d)}|' --algo bm -j REJECT --reject-with tcp-reset",
            "-p udp --dport 53 -m string --hex-string '|${dnsHex(d)}|' --algo bm -j DROP",
            "-p tcp --dport 53 -m string --hex-string '|${dnsHex(d)}|' --algo bm -j REJECT --reject-with tcp-reset",
        )
    }

    /**
     * B11: fallback seletivo de HTTP/3 (QUIC, UDP 443) restrito aos UIDs de navegadores instalados,
     * forçando fallback padrão para HTTP/2 sobre TLS/TCP 443 onde as regras SNI seletivas atuam,
     * sem bloquear UDP 443 de outros aplicativos (VoIP, chamadas, mensageiros).
     */
    fun browserQuicFallbackRules(browserUids: Set<Int>): List<String> = browserUids
        .filter { it >= 10_000 }
        .sorted()
        .map { uid -> "-p udp --dport 443 -m owner --uid-owner $uid -j REJECT" }

    /** Nome exato no SNI: comprimento (2 bytes) seguido do host. */
    fun sniHex(d: String): String = "%04x".format(d.length) + hex(d.toByteArray(Charsets.US_ASCII))

    /** Nome em formato de rótulos DNS, terminado em 00: casa o nome e todos os subdomínios. */
    fun dnsHex(d: String): String = d.split('.').joinToString("") { l -> "%02x".format(l.length) + hex(l.toByteArray(Charsets.US_ASCII)) } + "00"

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
