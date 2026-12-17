package io.github.igorcv88.relapseguard.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Grau de evidência de um identificador técnico.
 * CANDIDATE: semente sem verificação; nunca é aplicado.
 * OFFICIAL: confirmado em metadado oficial (ficha da loja, site do serviço), com fonte e data.
 * OBSERVED_LOCAL: observado em aparelho autorizado (pacote instalado + certificado registrado).
 */
enum class Evidence(val wire: String) {
    CANDIDATE("candidate"),
    OFFICIAL("official"),
    OBSERVED_LOCAL("observed_local");

    val enforceable: Boolean get() = this != CANDIDATE

    companion object {
        fun fromWire(s: String) = entries.firstOrNull { it.wire == s }
    }
}

enum class Surface(val wire: String) {
    ANDROID_APP("android_app"),
    WEB("web"),
    STORE_LISTING("store_listing");

    companion object {
        fun fromWire(s: String) = entries.firstOrNull { it.wire == s }
    }
}

data class PackageRef(val id: String, val evidence: Evidence, val variant: String = "official", val note: String = "")
data class DomainRef(val host: String, val evidence: Evidence, val includeSubdomains: Boolean = true)

data class ServiceEntry(
    val id: String,
    val category: Category,
    val packages: List<PackageRef>,
    val domains: List<DomainRef>,
    val surfaces: Set<Surface>,
    val sources: List<String>,
    val verifiedOn: String?,
)

data class ServiceCatalog(val version: Int, val revisedOn: String, val services: List<ServiceEntry>) {
    fun enforceablePackages(categories: Set<Category>): Set<String> = services
        .filter { it.category in categories }
        .flatMap { s -> s.packages.filter { it.evidence.enforceable }.map { it.id } }
        .toSet()

    fun enforceableDomains(categories: Set<Category>): Set<String> = services
        .filter { it.category in categories }
        .flatMap { s -> s.domains.filter { it.evidence.enforceable }.map { it.host } }
        .toSet()

    /** Cobertura explícita: quantos identificadores ainda não podem ser aplicados. */
    fun pendingVerification(): Int = services.sumOf { s ->
        s.packages.count { !it.evidence.enforceable } + s.domains.count { !it.evidence.enforceable }
    }
}

object CatalogValidator {
    private val SERVICE_ID = Regex("^[a-z0-9][a-z0-9_]{1,40}$")
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val HOST = Regex("^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    /**
     * Domínios e pacotes compartilhados cujo bloqueio derrubaria serviços preservados
     * (WhatsApp, Play Store, autenticação, CDNs genéricas). Nenhuma entrada pode ser
     * igual a eles nem domínio-pai deles.
     */
    val PROTECTED_HOSTS = setOf(
        "google.com", "play.google.com", "googleapis.com", "gstatic.com", "googleusercontent.com",
        "gvt1.com", "gvt2.com", "android.com", "samsung.com", "samsungapps.com",
        "facebook.com", "facebook.net", "fbcdn.net", "meta.com", "whatsapp.com", "whatsapp.net",
        "apple.com", "microsoft.com", "cloudflare.com", "cloudfront.net", "akamaihd.net",
        "amazonaws.com", "fastly.net", "appsflyer.com", "branch.io",
    )
    val PROTECTED_PACKAGES = setOf(
        "com.android.vending", "com.google.android.gms", "com.google.android.gsf",
        "com.sec.android.app.samsungapps", "com.whatsapp", "com.whatsapp.w4b",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.facebook.katana", "com.facebook.orca", "com.android.phone", "com.android.settings",
    )

    @Suppress("CyclomaticComplexMethod")
    fun validate(c: ServiceCatalog): List<String> {
        val errors = mutableListOf<String>()
        if (c.version < 1) errors += "catalog version must be >= 1"
        val seenIds = HashSet<String>()
        val pkgOwner = HashMap<String, String>()
        val hostOwner = HashMap<String, String>()
        for (s in c.services) {
            if (!SERVICE_ID.matches(s.id)) errors += "${s.id}: invalid service id"
            if (!seenIds.add(s.id)) errors += "${s.id}: duplicate service id"
            val enforceable = s.packages.any { it.evidence.enforceable } || s.domains.any { it.evidence.enforceable }
            if (enforceable && (s.sources.isEmpty() || s.verifiedOn.isNullOrBlank())) {
                errors += "${s.id}: enforceable entries need sources and verified_on"
            }
            for (p in s.packages) {
                if (!PACKAGE.matches(p.id)) errors += "${s.id}: invalid package ${p.id}"
                if (p.id in PROTECTED_PACKAGES) errors += "${s.id}: protected package ${p.id}"
                pkgOwner.put(p.id, s.id)?.let { errors += "package collision ${p.id}: $it/${s.id}" }
            }
            for (d in s.domains) {
                if (!HOST.matches(d.host)) errors += "${s.id}: invalid host ${d.host}"
                if (PROTECTED_HOSTS.any { d.host == it || d.host.endsWith(".$it") || it.endsWith(".${d.host}") }) {
                    errors += "${s.id}: host ${d.host} overlaps protected infrastructure"
                }
                hostOwner.put(d.host, s.id)?.let { errors += "host collision ${d.host}: $it/${s.id}" }
            }
        }
        // Um host não pode ser subdomínio de outro serviço (bloqueio cruzado acidental).
        for ((h, owner) in hostOwner) {
            for ((other, otherOwner) in hostOwner) {
                if (owner != otherOwner && h.endsWith(".$other")) errors += "host $h of $owner is under $other of $otherOwner"
            }
        }
        return errors
    }
}

object CatalogCodec {
    fun decode(raw: String): ServiceCatalog {
        val o = JSONObject(raw)
        val services = o.getJSONArray("services").objects().map { s ->
            ServiceEntry(
                id = s.getString("id"),
                category = Category.fromWire(s.getString("category")) ?: error("unknown category in ${s.optString("id")}"),
                packages = s.optJSONArray("packages").objects().map { p ->
                    PackageRef(
                        id = p.getString("id"),
                        evidence = evidence(p),
                        variant = p.optString("variant", "official"),
                        note = p.optString("note", ""),
                    )
                },
                domains = s.optJSONArray("domains").objects().map { d ->
                    DomainRef(d.getString("host"), evidence(d), d.optBoolean("include_subdomains", true))
                },
                surfaces = s.optJSONArray("surfaces").strings().map {
                    Surface.fromWire(it) ?: error("unknown surface $it")
                }.toSet(),
                sources = s.optJSONArray("sources").strings(),
                verifiedOn = s.optString("verified_on", "").ifBlank { null },
            )
        }
        return ServiceCatalog(o.getInt("catalog_version"), o.getString("revised_on"), services)
    }

    private fun evidence(o: JSONObject) =
        Evidence.fromWire(o.optString("evidence", "")) ?: error("unknown evidence in ${o.optString("id", o.optString("host"))}")

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
}
