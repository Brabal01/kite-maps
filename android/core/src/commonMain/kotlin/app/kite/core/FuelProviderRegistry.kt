package app.kite.core

/**
 * Stage I (Checkpoint 1): versioned worldwide fuel-provider registry.
 *
 * Selection is by the geography of the searched window / station ONLY — never by UI
 * language, home country, SIM, IP or the user's own GPS. Searching Rome from Prague in a
 * Czech UI selects the Italian feed automatically. There is no Czech-first routing, no
 * static country switcher and no brand allowlist anywhere in this layer.
 */

enum class FuelMapSurface { APPLE_MAPS, MAPLIBRE }

enum class FuelCredentialStatus { KEYLESS_VERIFIED, REQUIRES_CREDENTIALS, BLOCKED, STATION_SEARCH_ONLY }

/**
 * Release-evidence status per provider/region. `VERIFIED_PRICES` means this adapter was
 * live-probed (real HTTP 200 with station records) on [FuelProviderDescriptor.lastVerifiedAtMillis];
 * fixture-only adapters must say `PARTIAL`, never verified.
 */
enum class FuelCoverageStatus { VERIFIED_PRICES, PARTIAL, REQUIRES_CREDENTIALS, BLOCKED, STATION_SEARCH_ONLY }

data class FuelGeoRegion(
    val countryIso: String,
    val subregion: String?,
    val bounds: FuelGeoBounds,
    val label: String,
) {
    fun covers(p: LatLng): Boolean = bounds.contains(p)
    fun intersects(b: FuelGeoBounds): Boolean = bounds.intersects(b)
}

data class FuelProviderDescriptor(
    val id: String,
    val displayName: String,
    val regions: List<FuelGeoRegion>,
    val grades: List<FuelGrade>,
    val currencies: List<String>,
    val units: List<FuelUnit>,
    val license: String,
    val surfaces: Set<FuelMapSurface> = setOf(FuelMapSurface.APPLE_MAPS, FuelMapSurface.MAPLIBRE),
    /** Feed-declared TTL: observations older than this are STALE, never current prices. */
    val ttlMillis: Long,
    val credentialStatus: FuelCredentialStatus,
    /** Server-side bounded radius cap in km (never fetch a whole country per query). */
    val maxRadiusKm: Double = 50.0,
    val coverageStatus: FuelCoverageStatus,
    val liveVerified: Boolean = false,
    val lastVerifiedAtMillis: Long? = null,
    /** Attribution string surfaces must reproduce verbatim when showing this feed's data. */
    val attribution: String = "",
) {
    val requiresKey: Boolean get() = credentialStatus == FuelCredentialStatus.REQUIRES_CREDENTIALS

    fun covers(p: LatLng): Boolean = regions.any { it.covers(p) }
    fun intersects(b: FuelGeoBounds): Boolean = regions.any { it.intersects(b) }
}

/**
 * I3 coverage evidence, generated from the live registry (never hand-edited numbers).
 * Live-verified rows were probed with real bounded HTTP requests on 2026-12-15;
 * everything else is fixture/credential state. No row claims "all stations current".
 */
object FuelCoverageMatrix {

    private data class UncoveredExample(val label: String, val iso: String, val point: LatLng)

    private val uncoveredExamples = listOf(
        UncoveredExample("Tokyo (no keyless feed registered)", "JP", LatLng(35.68, 139.69)),
        UncoveredExample("São Paulo (no keyless feed registered)", "BR", LatLng(-23.55, -46.63)),
        UncoveredExample("Sydney, NSW (WA feed is strictly Western Australia)", "AU", LatLng(-33.871, 151.21)),
    )

    fun generate(registry: FuelProviderRegistry = FuelProviderRegistry.default): String {
        val sb = StringBuilder()
        sb.appendLine("# Fuel price coverage matrix (Stage I — generated from FuelProviderRegistry)")
        sb.appendLine()
        sb.appendLine("Derived from `FuelProviderRegistry.default` by `FuelCoverageMatrix.generate()`.")
        sb.appendLine("Status meanings: `verified_prices` = live-probed with real bounded HTTP responses")
        sb.appendLine("(2026-12-15); `partial` = adapter exists, not live-verified; `requires_credentials` =")
        sb.appendLine("needs a user key via FuelCredentialProvider (iOS Keychain in Checkpoint 2);")
        sb.appendLine("`station_search_only` = stations remain discoverable via place search with")
        sb.appendLine("`Price unavailable`. Fixture tests never upgrade a row to live-verified, and no row")
        sb.appendLine("claims every station has a current price — freshness is per-station/per-grade TTL.")
        sb.appendLine()
        sb.appendLine("| ISO / subregion | Provider | Verified grades | Currency/unit | TTL | Credentials | Status | License | Surfaces |")
        sb.appendLine("|---|---|---|---|---|---|---|---|---|")
        for (d in registry.descriptors) {
            for (r in d.regions) {
                sb.appendLine(
                    "| ${r.countryIso}${r.subregion?.let { " / $it" } ?: ""} (${r.label}) " +
                        "| ${d.displayName} (`${d.id}`) " +
                        "| ${d.grades.joinToString(", ") { it.name }} " +
                        "| ${d.currencies.joinToString(", ")}/${d.units.joinToString(", ") { it.code }} " +
                        "| ${d.ttlMillis / 3_600_000} h " +
                        "| ${d.credentialStatus.name} " +
                        "| ${statusText(d)} " +
                        "| ${d.license} " +
                        "| ${d.surfaces.joinToString(", ") { it.name }} |",
                )
            }
        }
        sb.appendLine()
        sb.appendLine("## Uncovered / station-search-only examples (computed from the registry)")
        sb.appendLine()
        sb.appendLine("| Market example | Keyless price providers covering it | Credential-gated covering it | Status |")
        sb.appendLine("|---|---|---|---|")
        for (example in uncoveredExamples) {
            val keyless = registry.keylessProvidersForPoint(example.point).map { it.id }
            val gated = registry.providersForPoint(example.point).filter { it.requiresKey }.map { it.id }
            val status = if (keyless.isEmpty()) "station_search_only" else "verified_prices"
            val keylessText = if (keyless.isEmpty()) "—" else keyless.joinToString(", ")
            val gatedText = if (gated.isEmpty()) "—" else gated.joinToString(", ")
            sb.appendLine("| ${example.label} (${example.iso}) | $keylessText | $gatedText | $status |")
        }
        sb.appendLine()
        sb.appendLine("Attribution strings are carried per descriptor/quote and must be reproduced verbatim")
        sb.appendLine("where a surface shows that feed's prices (MIMIT CC BY 4.0, FuelWatch CC BY 4.0,")
        sb.appendLine("Etalab Open Licence, MapaPump personal/non-commercial terms).")
        return sb.toString()
    }

    private fun statusText(d: FuelProviderDescriptor): String = when (d.coverageStatus) {
        FuelCoverageStatus.VERIFIED_PRICES -> "verified_prices (live ${d.lastVerifiedAtMillis?.let { kotlinx.datetime.Instant.fromEpochMilliseconds(it).toString().substring(0, 10) } ?: "fixture"})"
        FuelCoverageStatus.PARTIAL -> "partial"
        FuelCoverageStatus.REQUIRES_CREDENTIALS -> "requires_credentials"
        FuelCoverageStatus.BLOCKED -> "blocked"
        FuelCoverageStatus.STATION_SEARCH_ONLY -> "station_search_only"
    }
}

class FuelProviderRegistry(val descriptors: List<FuelProviderDescriptor>) {

    init {
        require(descriptors.map { it.id }.toSet().size == descriptors.size) { "duplicate fuel provider ids" }
    }

    fun descriptor(id: String): FuelProviderDescriptor? = descriptors.firstOrNull { it.id == id }

    /**
     * Providers whose declared regions intersect the searched bounds. Keyless national
     * feeds sort first, then credential-gated multi-country services (queried only when
     * the user configured a key — see FuelPriceService).
     */
    fun providersForBounds(bounds: FuelGeoBounds): List<FuelProviderDescriptor> =
        descriptors.filter { it.intersects(bounds) }
            .sortedWith(compareBy({ it.requiresKey }, { it.id }))

    fun providersForPoint(point: LatLng): List<FuelProviderDescriptor> =
        descriptors.filter { it.covers(point) }
            .sortedWith(compareBy({ it.requiresKey }, { it.id }))

    /** Keyless providers covering a point — empty means station-search-only there. */
    fun keylessProvidersForPoint(point: LatLng): List<FuelProviderDescriptor> =
        providersForPoint(point).filter { !it.requiresKey }

    companion object {
        /** 2026-12-15T00:00:00Z — the day the keyless adapters below were live-probed. */
        const val LIVE_VERIFIED_DAY_MS = 1_797_292_800_000L

        private fun region(iso: String, sub: String?, lat: Pair<Double, Double>, lng: Pair<Double, Double>, label: String) =
            FuelGeoRegion(iso, sub, FuelGeoBounds(lat.first, lat.second, lng.first, lng.second), label)

        val default = FuelProviderRegistry(
            listOf(
                FuelProviderDescriptor(
                    id = "fr-economie",
                    displayName = "France — data.economie.gouv.fr (prix des carburants)",
                    regions = listOf(region("FR", null, 41.0 to 51.2, -5.5 to 10.0, "France")),
                    grades = listOf(FuelGrade.DIESEL_B7, FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_95_E5, FuelGrade.UNLEADED_98, FuelGrade.LPG, FuelGrade.OTHER),
                    currencies = listOf("EUR"), units = listOf(FuelUnit.LITRE),
                    license = "Etalab Open Licence",
                    ttlMillis = 48L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "Prix des carburants — data.economie.gouv.fr (Etalab Open Licence)",
                ),
                FuelProviderDescriptor(
                    id = "at-econtrol",
                    displayName = "Austria — E-Control Spritpreisrechner",
                    regions = listOf(region("AT", null, 46.3 to 49.1, 9.7 to 17.2, "Austria")),
                    grades = listOf(FuelGrade.DIESEL_B7, FuelGrade.UNLEADED_95_E10, FuelGrade.LPG),
                    currencies = listOf("EUR"), units = listOf(FuelUnit.LITRE),
                    license = "E-Control open data (api.e-control.at)",
                    ttlMillis = 24L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "E-Control Spritpreisrechner",
                ),
                FuelProviderDescriptor(
                    id = "si-goriva",
                    displayName = "Slovenia — Goriva.si",
                    regions = listOf(region("SI", null, 45.4 to 46.9, 13.3 to 16.7, "Slovenia")),
                    grades = listOf(FuelGrade.UNLEADED_95_E10, FuelGrade.DIESEL_B7, FuelGrade.UNLEADED_98, FuelGrade.UNLEADED_100, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG, FuelGrade.CNG),
                    currencies = listOf("EUR"), units = listOf(FuelUnit.LITRE, FuelUnit.KILOGRAM),
                    license = "Goriva.si public API",
                    ttlMillis = 48L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "Goriva.si",
                ),
                FuelProviderDescriptor(
                    id = "it-fuelwide",
                    displayName = "Italy — FuelWide / MIMIT Osservaprezzi",
                    regions = listOf(region("IT", null, 35.4 to 47.2, 6.6 to 18.6, "Italy")),
                    grades = listOf(FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_98, FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG),
                    currencies = listOf("EUR"), units = listOf(FuelUnit.LITRE),
                    license = "CC BY 4.0 (MIMIT)",
                    ttlMillis = 7L * 24 * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "Station prices: MIMIT, CC BY 4.0",
                ),
                FuelProviderDescriptor(
                    id = "au-wa-fuelwide",
                    displayName = "Western Australia — FuelWide / FuelWatch",
                    // Strictly Western Australia: a Sydney/NSW query never selects this adapter.
                    regions = listOf(region("AU", "WA", -35.2 to -13.5, 112.9 to 129.0, "Western Australia")),
                    grades = listOf(FuelGrade.OTHER, FuelGrade.UNLEADED_98, FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG),
                    currencies = listOf("AUD"), units = listOf(FuelUnit.LITRE),
                    license = "CC BY 4.0 (FuelWatch, Government of Western Australia)",
                    ttlMillis = 72L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "Station prices: FuelWatch, Government of Western Australia, CC BY 4.0",
                ),
                FuelProviderDescriptor(
                    id = "gb-cma",
                    displayName = "United Kingdom — CMA Open Fuel Price Scheme (Asda feed)",
                    regions = listOf(region("GB", null, 49.9 to 58.8, -8.2 to 1.8, "United Kingdom")),
                    grades = listOf(FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_95_E5, FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM),
                    currencies = listOf("GBP"), units = listOf(FuelUnit.LITRE),
                    license = "CMA Open Fuel Price Scheme (official open data)",
                    ttlMillis = 48L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.KEYLESS_VERIFIED,
                    coverageStatus = FuelCoverageStatus.VERIFIED_PRICES,
                    liveVerified = true, lastVerifiedAtMillis = LIVE_VERIFIED_DAY_MS,
                    attribution = "UK CMA Open Fuel Price Scheme",
                ),
                FuelProviderDescriptor(
                    id = "cz-mapapump",
                    displayName = "Czech Republic — MapaPump (same global registry, no Czech-first routing)",
                    regions = listOf(region("CZ", null, 48.5 to 51.1, 12.0 to 18.9, "Czech Republic")),
                    grades = listOf(FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_98, FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG, FuelGrade.CNG, FuelGrade.OTHER),
                    currencies = listOf("CZK", "EUR"), units = listOf(FuelUnit.LITRE, FuelUnit.KILOGRAM),
                    license = "MapaPump personal, non-commercial use",
                    ttlMillis = 7L * 24 * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.REQUIRES_CREDENTIALS,
                    maxRadiusKm = 20.0,
                    coverageStatus = FuelCoverageStatus.REQUIRES_CREDENTIALS,
                    attribution = "MapaPump.cz",
                ),
                FuelProviderDescriptor(
                    id = "here-fuel",
                    displayName = "HERE Fuel Prices v3 (licensed multi-country)",
                    regions = listOf(
                        region("EU", null, 35.0 to 72.0, -12.0 to 45.0, "Europe"),
                        region("US-CA-MX", null, 15.0 to 72.0, -170.0 to -52.0, "North America"),
                        region("AU", null, -44.0 to -10.0, 112.0 to 154.0, "Australia"),
                    ),
                    grades = FuelGrade.entries.toList(),
                    currencies = listOf("EUR", "GBP", "USD", "CAD", "AUD", "CZK"),
                    units = listOf(FuelUnit.LITRE, FuelUnit.US_GALLON, FuelUnit.IMPERIAL_GALLON),
                    license = "HERE licensed API (user-configured key; map display per HERE terms)",
                    ttlMillis = 24L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.REQUIRES_CREDENTIALS,
                    coverageStatus = FuelCoverageStatus.REQUIRES_CREDENTIALS,
                    attribution = "HERE Fuel Prices",
                ),
                FuelProviderDescriptor(
                    id = "tomtom-fuel",
                    displayName = "TomTom Fuel Prices (licensed multi-country)",
                    regions = listOf(
                        region("EU", null, 35.0 to 72.0, -12.0 to 45.0, "Europe"),
                        region("US-CA-MX", null, 15.0 to 72.0, -170.0 to -52.0, "North America"),
                        region("AU-NZ", null, -47.0 to -9.0, 110.0 to 180.0, "Australia / New Zealand"),
                        region("AU-NZ", null, -47.0 to -9.0, -180.0 to -170.0, "New Zealand (antimeridian part)"),
                    ),
                    grades = FuelGrade.entries.toList(),
                    currencies = listOf("EUR", "GBP", "USD", "CAD", "AUD", "CZK", "NZD"),
                    units = listOf(FuelUnit.LITRE, FuelUnit.US_GALLON, FuelUnit.IMPERIAL_GALLON),
                    license = "TomTom licensed API (user-configured key; map display per TomTom terms)",
                    ttlMillis = 24L * 3600 * 1000,
                    credentialStatus = FuelCredentialStatus.REQUIRES_CREDENTIALS,
                    coverageStatus = FuelCoverageStatus.REQUIRES_CREDENTIALS,
                    attribution = "TomTom Fuel Prices",
                ),
            ),
        )
    }
}
