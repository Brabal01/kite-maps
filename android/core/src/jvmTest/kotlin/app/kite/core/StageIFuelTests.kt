package app.kite.core

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage I Checkpoint 1 (I1+I3): deterministic JVM evidence — no network.
 * Fixtures mirror the live-verified feed shapes probed 2026-12-15 (FR ODS, AT E-Control,
 * SI Goriva, IT/AU FuelWide, UK CMA/Asda, CZ MapaPump docs). Service replay uses injected
 * fetchers; parsing tests hit the real parsers. Live verification ≠ fixture truth: the
 * coverage matrix keeps them separate.
 */

private const val T0 = FuelProviderRegistry.LIVE_VERIFIED_DAY_MS

private class MapCredentials(val map: Map<String, String>) : FuelCredentialProvider {
    override fun credentialFor(providerId: String): String? = map[providerId]
}

private fun testPrice(
    grade: FuelGrade,
    amount: Double,
    currency: String = "EUR",
    unit: FuelUnit = FuelUnit.LITRE,
    scale: Int = 3,
    observedAt: Long? = T0,
    stock: FuelStockStatus = FuelStockStatus.AVAILABLE,
    membershipOnly: Boolean = false,
    rawLabel: String? = null,
): FuelGradePrice = FuelGradePrice.fromAmount(
    grade = grade, amount = amount, scale = scale, currencyCode = currency, unit = unit,
    serviceBasis = FuelServiceBasis.SELF_SERVICE, stockStatus = stock,
    membershipOnly = membershipOnly, observedAtMillis = observedAt, rawGradeLabel = rawLabel,
)

private fun testQuote(
    providerId: String,
    stationId: String,
    lat: Double,
    lng: Double,
    brand: String = "",
    name: String = "Station $stationId",
    address: String? = null,
    side: RoadAccessSide = RoadAccessSide.UNKNOWN,
    prices: List<FuelGradePrice>,
    fetchedAt: Long = T0,
): FuelStationQuote = FuelStationQuote(
    providerId = providerId,
    providerStationId = stationId,
    location = LatLng(lat, lng),
    normalizedBrand = brand,
    stationName = name,
    address = address,
    roadAccessSide = side,
    prices = prices,
    fetchedAtMillis = fetchedAt,
    attribution = "test",
)

class StageIFuelParsingTests {

    @Test fun franceOdsParsesGradesAndRupture() {
        val json = """
            {"total_count":1,"results":[{"id":94160001,"adresse":"186 Avenue Gallieni","ville":"Paris","cp":"94160",
            "geom":{"lon":2.416,"lat":48.847},
            "gazole_prix":2.199,"gazole_maj":"2026-12-01T06:01:00+00:00",
            "e10_prix":2.149,"e10_maj":"2026-12-01T06:00:00+00:00",
            "sp98_prix":2.199,"sp98_maj":"2026-12-01T06:00:00+00:00",
            "sp95_prix":1.999,"sp95_rupture_type":"definitive",
            "gplc_prix":null,"e85_prix":0.999}]}
        """.trimIndent()
        val quotes = FranceFuelAdapter.parse(json.toByteArray(), T0)
        assertEquals(1, quotes.size)
        val q = quotes.single()
        assertEquals("94160001", q.providerStationId)
        assertEquals(48.847, q.location.lat, 1e-9)
        assertEquals(2199L, q.priceFor(FuelGrade.DIESEL_B7)?.priceMinorUnits)
        assertEquals(3, q.priceFor(FuelGrade.DIESEL_B7)?.minorScale)
        assertEquals(2.149, q.priceFor(FuelGrade.UNLEADED_95_E10)!!.amount, 1e-9)
        assertEquals(FuelStockStatus.OUT_OF_STOCK, q.priceFor(FuelGrade.UNLEADED_95_E5)?.stockStatus)
        // Ruptured grade must never display as a current price.
        assertTrue(
            FuelTruthRules.display(q, FuelGrade.UNLEADED_95_E5, T0, 48L * 3600 * 1000) is FuelPriceDisplay.Unavailable,
        )
        // Change-time (maj) is not observation time: fresh fetch shows current prices.
        assertTrue(
            FuelTruthRules.display(q, FuelGrade.UNLEADED_95_E10, T0, 48L * 3600 * 1000) is FuelPriceDisplay.Current,
        )
    }

    @Test fun austriaEControlParsesArrayAndServiceBasis() {
        val json = """
            [{"id":1494440,"name":"TMC Werkstatt & Tankstelle",
              "location":{"address":"Rechte Wienzeile 43","postalCode":"1050","city":"Wien","latitude":48.1963966,"longitude":16.358812},
              "offerInformation":{"service":true,"selfService":false},"open":true,
              "prices":[{"fuelType":"DIE","amount":1.839},{"fuelType":"SUP","amount":1.729}]},
             {"id":1476471,"name":"Turmoel Margareten",
              "location":{"address":"Margaretenstrasse 28","postalCode":"1040","city":"Wien","latitude":48.19633,"longitude":16.36464},
              "offerInformation":{"service":false,"selfService":true},"open":false,
              "prices":[{"fuelType":"DIE","amount":1.899}]}]
        """.trimIndent()
        val quotes = AustriaFuelAdapter.parse(json.toByteArray(), T0)
        assertEquals(2, quotes.size)
        assertEquals(1839L, quotes[0].priceFor(FuelGrade.DIESEL_B7)?.priceMinorUnits)
        assertEquals(FuelServiceBasis.FULL_SERVICE, quotes[0].priceFor(FuelGrade.DIESEL_B7)?.serviceBasis)
        assertEquals(FuelServiceBasis.SELF_SERVICE, quotes[1].priceFor(FuelGrade.DIESEL_B7)?.serviceBasis)
        // Closed station: price retained in data, never displayed as current.
        assertTrue(
            FuelTruthRules.display(quotes[1], FuelGrade.DIESEL_B7, T0, 24L * 3600 * 1000) is FuelPriceDisplay.Unavailable,
        )
    }

    @Test fun sloveniaGorivaParsesAndDropsCorruptPrices() {
        val json = """
            {"count":2,"next":null,"results":[
              {"pk":2048,"name":"PETROL LJUBLJANA - TIVOLSKA","address":"TIVOLSKA CESTA 43","zip_code":"1000",
               "lat":46.0580724,"lng":14.50344546,"direction":"",
               "prices":{"95":1.523,"dizel":1.669,"98":null,"100":1.844,"dizel-premium":null,"avtoplin-lpg":0.995,"cng":-1.0}},
              {"pk":2050,"name":"PETROL LJUBLJANA - CELOVSKA 148","address":"CELOVSKA CESTA 148",
               "lat":46.07303365,"lng":14.48691567,"direction":"Ljubljana -> Kranj",
               "prices":{"95":1.523,"dizel":1.669}}],"position":{"lat":46.0569,"lng":14.5058}}
        """.trimIndent()
        val quotes = SloveniaFuelAdapter.parse(json.toByteArray(), T0)
        assertEquals(2, quotes.size)
        val first = quotes[0]
        assertEquals(1523L, first.priceFor(FuelGrade.UNLEADED_95_E10)?.priceMinorUnits)
        assertEquals(0.995, first.priceFor(FuelGrade.LPG)!!.amount, 1e-9)
        assertNull(first.priceFor(FuelGrade.CNG), "corrupt negative CNG price is dropped, station kept")
        assertEquals("Ljubljana -> Kranj", quotes[1].directionLabel)
    }

    @Test fun italyFuelWideParsesWithMimitAttribution() {
        val json = """
            {"currency":"EUR","attribution":"Station prices: MIMIT, CC BY 4.0",
             "updatedAt":"2026-12-14T10:49:03.330Z",
             "stations":[{"id":"18344","brand":"Api-Ip","address":"Via Viale 1 00185","town":"Roma",
               "lat":41.903,"lon":12.508,
               "prices":{"petrol95":1.889,"petrol98":null,"diesel":2.149,"dieselPremium":2.459,"lpg":null}}]}
        """.trimIndent()
        val quotes = ItalyFuelWideAdapter.parse(json.toByteArray(), T0)
        val q = quotes.single()
        assertEquals("Station prices: MIMIT, CC BY 4.0", q.attribution)
        assertEquals(1889L, q.priceFor(FuelGrade.UNLEADED_95_E10)?.priceMinorUnits)
        assertEquals(FuelGrade.DIESEL_PREMIUM, q.priceFor(FuelGrade.DIESEL_PREMIUM)?.grade)
        assertEquals(FuelServiceBasis.SELF_SERVICE, q.priceFor(FuelGrade.DIESEL_B7)?.serviceBasis)
    }

    @Test fun australiaWaParsesAndFencesOutSydney() {
        val json = """
            {"currency":"AUD","attribution":"Station prices: FuelWatch, Government of Western Australia, CC BY 4.0",
             "updatedAt":"2026-12-14T10:49:26.898Z",
             "stations":[
              {"id":"p1","brand":"Ampol","name":"Ampol Foodary East Perth","lat":-31.948689,"lon":115.869567,
               "prices":{"petrol91":1.92,"petrol98":2.18,"diesel":1.99,"lpg":null}},
              {"id":"s1","brand":"BP","name":"BP Sydney","lat":-33.86,"lon":151.21,
               "prices":{"diesel":1.8}}]}
        """.trimIndent()
        val quotes = AustraliaWaFuelAdapter.parse(json.toByteArray(), T0)
        assertEquals(1, quotes.size, "Sydney station must be fenced out of the WA adapter")
        val q = quotes.single()
        assertEquals("p1", q.providerStationId)
        val u91 = q.prices.first { it.rawGradeLabel == "Unleaded 91" }
        assertEquals(FuelGrade.OTHER, u91.grade)
        assertEquals("AUD", u91.currencyCode)
        assertEquals(2180L, q.priceFor(FuelGrade.UNLEADED_98)?.priceMinorUnits)
    }

    @Test fun ukCmaPenceConvertToGbpWithThreeDecimals() {
        val json = """
            {"last_updated":"15/12/2026 08:26:31",
             "stations":[{"site_id":"gcqfn1wd5k4j","brand":"Asda",
               "address":"Abbey Park - North London Road, Coventry","postcode":"CV3 4AR",
               "location":{"latitude":52.3914,"longitude":-1.4868},
               "prices":{"E10":144.7,"B7":176.7,"SDV":204.9}}]}
        """.trimIndent()
        val quotes = UkCmaFuelAdapter.parse(json.toByteArray(), T0)
        val q = quotes.single()
        val e10 = q.priceFor(FuelGrade.UNLEADED_95_E10)!!
        assertEquals(1447L, e10.priceMinorUnits, "144.7p -> 1447 minor units")
        assertEquals(3, e10.minorScale)
        assertEquals(1.447, e10.amount, 1e-9)
        assertEquals("GBP", e10.currencyCode)
        assertEquals(1767L, q.priceFor(FuelGrade.DIESEL_B7)?.priceMinorUnits)
        assertEquals(FuelGrade.DIESEL_PREMIUM, q.priceFor(FuelGrade.DIESEL_PREMIUM)?.grade)
        assertNotNull(q.observedAt(FuelGrade.UNLEADED_95_E10))
    }

    @Test fun czechMapaPumpParsesEnvelopeAndNeverPutsKeyInUrl() {
        val nearbyJson = """
            {"data":{"stations":[
              {"id":123,"name":"Shell Brno Kounicova","brand":"Shell","address":"Kounicova 1, Brno",
               "lat":49.2,"lng":16.6,"fuel":"diesel","price_czk":38.90,"currency":"CZK","updated_at":"2026-12-15T08:00:00Z"},
              {"id":124,"name":"OMV Praha","brand":"OMV","address":"Vyskočilova 2, Praha",
               "lat":50.07,"lng":14.43,"prices":[{"fuel":"natural95","price":39.9,"currency":"CZK"}]}]},
             "meta":{"request_id":"req_test"}}
        """.trimIndent()
        val quotes = CzechMapaPumpAdapter.parse(nearbyJson.toByteArray(), T0, FuelGrade.DIESEL_B7)
        assertEquals(2, quotes.size)
        assertEquals(38.90, quotes[0].priceFor(FuelGrade.DIESEL_B7)!!.amount, 1e-9)
        assertEquals("CZK", quotes[0].priceFor(FuelGrade.DIESEL_B7)?.currencyCode)
        assertEquals(39.9, quotes[1].priceFor(FuelGrade.UNLEADED_95_E10)!!.amount, 1e-9)

        val pricesJson = """
            {"data":{"station":{"id":123,"name":"Shell Brno Kounicova","brand":"Shell","lat":49.2,"lng":16.6},
                     "prices":{"diesel":{"price":38.9,"updated_at":"2026-12-15T08:00:00Z"},
                               "natural95":{"price":39.9}}}}
        """.trimIndent()
        val detail = CzechMapaPumpAdapter.parseStationPrices(pricesJson.toByteArray(), T0, "123", LatLng(49.2, 16.6))
        assertEquals(38.9, detail.single().priceFor(FuelGrade.DIESEL_B7)!!.amount, 1e-9)

        // Credential hygiene: header only, never the URL (server rejects api_key params too).
        val query = FuelNearQuery(LatLng(50.07, 14.43), 20_000.0, FuelGrade.DIESEL_B7)
        val url = CzechMapaPumpAdapter.nearbyUrl(query)
        assertFalse(url.contains("api_key"))
        assertFalse(url.contains("mp_secretvalue"))
        val headers = CzechMapaPumpAdapter.authHeaders(MapCredentials(mapOf("cz-mapapump" to "mp_secretvalue")))
        assertEquals("Bearer mp_secretvalue", headers?.get("Authorization"))
        assertFalse(url.contains("mp_secretvalue"))
        assertNull(CzechMapaPumpAdapter.authHeaders(NoFuelCredentials))
    }

    @Test fun czechWithoutKeyIsRequiresCredentialsWithoutNetwork() = runBlocking {
        val outcome = CzechMapaPumpAdapter.fetch(FuelNearQuery(LatLng(50.07, 14.43), 5_000.0, FuelGrade.DIESEL_B7), NoFuelCredentials)
        assertTrue(outcome is FuelFetchOutcome.RequiresCredentials)
    }
}

class StageIFuelSelectionTests {

    @Test fun romeSearchSelectsItalianFeedRegardlessOfUserCountry() {
        val registry = FuelProviderRegistry.default
        val romeBounds = FuelGeoBounds.around(LatLng(41.9028, 12.4964), 5_000.0)
        val selected = registry.providersForBounds(romeBounds).map { it.id }
        assertTrue("it-fuelwide" in selected)
        assertFalse("cz-mapapump" in selected, "no Czech-first routing for a Rome search")
        assertTrue(registry.keylessProvidersForPoint(LatLng(41.9028, 12.4964)).any { it.id == "it-fuelwide" })
    }

    @Test fun perthSelectsWaButSydneyDoesNot() {
        val registry = FuelProviderRegistry.default
        assertTrue(registry.keylessProvidersForPoint(LatLng(-31.95, 115.86)).any { it.id == "au-wa-fuelwide" })
        assertFalse(
            registry.providersForPoint(LatLng(-33.86, 151.21)).any { it.id == "au-wa-fuelwide" },
            "WA adapter must never answer for Sydney/NSW",
        )
    }

    @Test fun uncoveredMarketsHaveNoPriceProviders() {
        val registry = FuelProviderRegistry.default
        assertTrue(registry.providersForPoint(LatLng(35.68, 139.69)).isEmpty(), "Tokyo: station search only")
        assertTrue(registry.providersForPoint(LatLng(-23.55, -46.63)).isEmpty(), "São Paulo: station search only")
    }

    @Test fun czechDescriptorIsCredentialGatedInSameRegistry() {
        val cz = FuelProviderRegistry.default.descriptor("cz-mapapump")!!
        assertEquals(FuelCoverageStatus.REQUIRES_CREDENTIALS, cz.coverageStatus)
        assertTrue(cz.requiresKey)
        // Same global registry, no national precedence: CZ sorts with the key-gated group.
        val prague = FuelProviderRegistry.default.providersForPoint(LatLng(50.07, 14.43)).map { it.id }
        assertTrue("cz-mapapump" in prague)
        assertTrue("here-fuel" in prague && "tomtom-fuel" in prague)
    }
}

class StageIFuelServiceReplayTests {

    private fun routeQuote(provider: String, id: String, at: LatLng, grade: FuelGrade, amount: Double): FuelStationQuote =
        testQuote(provider, id, at.lat, at.lng, prices = listOf(testPrice(grade, amount)))

    @Test fun pragueViennaItalyReplayIsolatesCzechCredentialFailure() = runBlocking {
        val route = listOf(
            LatLng(50.0755, 14.4378), LatLng(49.195, 16.606), LatLng(48.2082, 16.3738),
            LatLng(48.3064, 14.2861), LatLng(47.8092, 13.0433), LatLng(47.2692, 11.4041),
            LatLng(45.4384, 10.9916), LatLng(45.0703, 7.6869),
        )
        val called = mutableListOf<String>()
        val service = FuelPriceService(
            credentials = NoFuelCredentials,
            now = { T0 },
            fetcher = { adapter, _ ->
                called += adapter.descriptor.id
                when (adapter.descriptor.id) {
                    "at-econtrol" -> FuelFetchOutcome.Success(
                        listOf(routeQuote("at-econtrol", "at-1", LatLng(48.2082, 16.3738), FuelGrade.DIESEL_B7, 1.839)),
                    )
                    "it-fuelwide" -> FuelFetchOutcome.Success(
                        listOf(routeQuote("it-fuelwide", "it-1", LatLng(45.4384, 10.9916), FuelGrade.DIESEL_B7, 1.749)),
                    )
                    else -> FuelFetchOutcome.Success(emptyList())
                }
            },
        )
        val result = service.alongRoute(route, grade = FuelGrade.DIESEL_B7, routeRevision = 7L, windowMeters = 500_000.0)
        assertFalse(result.staleGeneration)
        assertEquals(FuelProviderCallStatus.REQUIRES_CREDENTIALS, result.providerStatuses["cz-mapapump"])
        assertFalse("cz-mapapump" in called, "no key -> MapaPump is never queried")
        assertEquals(FuelProviderCallStatus.OK, result.providerStatuses["at-econtrol"])
        assertEquals(FuelProviderCallStatus.OK, result.providerStatuses["it-fuelwide"])
        val ids = result.quotes.map { it.identityKey }
        assertTrue("at-econtrol:at-1" in ids && "it-fuelwide:it-1" in ids, "AT and IT survive the CZ credential gap: $ids")
    }

    @Test fun rateLimitedProviderBacksOffAndRetriesAfterRetryAfter() = runBlocking {
        var nowMs = T0
        var atCalls = 0
        val service = FuelPriceService(
            credentials = NoFuelCredentials,
            now = { nowMs },
            fetcher = { adapter, _ ->
                if (adapter.descriptor.id == "at-econtrol") {
                    atCalls++
                    if (atCalls == 1) {
                        FuelFetchOutcome.Failed("at-econtrol", httpCode = 429, retryAfterMillis = 120_000L)
                    } else {
                        FuelFetchOutcome.Success(listOf(routeQuote("at-econtrol", "at-1", LatLng(48.21, 16.37), FuelGrade.DIESEL_B7, 1.839)))
                    }
                } else FuelFetchOutcome.Success(emptyList())
            },
        )
        val vienna = LatLng(48.2082, 16.3738)
        val first = service.nearby(vienna, 5_000.0, FuelGrade.DIESEL_B7)
        assertEquals(FuelProviderCallStatus.RATE_LIMITED, first.providerStatuses["at-econtrol"])
        assertEquals(1, atCalls)
        val second = service.nearby(vienna, 5_000.0, FuelGrade.DIESEL_B7)
        assertEquals(FuelProviderCallStatus.RATE_LIMITED, second.providerStatuses["at-econtrol"])
        assertEquals(1, atCalls, "backoff suppresses immediate retries")
        nowMs += 121_000L
        val third = service.nearby(vienna, 5_000.0, FuelGrade.DIESEL_B7)
        assertEquals(FuelProviderCallStatus.OK, third.providerStatuses["at-econtrol"])
        assertEquals(2, atCalls)
    }

    @Test fun staleRouteRevisionIsRejected() = runBlocking {
        var ref: FuelPriceService? = null
        val service = FuelPriceService(
            credentials = NoFuelCredentials,
            now = { T0 },
            fetcher = { _, _ ->
                ref?.invalidateRoute(99L) // reroute lands mid-flight
                FuelFetchOutcome.Success(listOf(routeQuote("at-econtrol", "at-1", LatLng(48.21, 16.37), FuelGrade.DIESEL_B7, 1.8)))
            },
        )
        ref = service
        val route = listOf(LatLng(48.2082, 16.3738), LatLng(48.3, 16.5))
        val result = service.alongRoute(route, grade = FuelGrade.DIESEL_B7, routeRevision = 1L)
        assertTrue(result.staleGeneration)
        assertTrue(result.quotes.isEmpty(), "superseded revision results are discarded")
    }

    @Test fun stationDetailFallsBackToSecondProviderForMissingGrade() = runBlocking {
        val place = Place(
            id = "osm:esso-rome", name = "Esso Roma", location = LatLng(41.9028, 12.4964),
            source = "osm", address = "Via Roma 1, Roma",
        )
        val service = FuelPriceService(
            credentials = MapCredentials(mapOf("here-fuel" to "test-key")),
            now = { T0 },
            fetcher = { adapter, _ ->
                when (adapter.descriptor.id) {
                    "it-fuelwide" -> FuelFetchOutcome.Success(
                        listOf(
                            testQuote(
                                "it-fuelwide", "it-esso", 41.9029, 12.4965, brand = "Esso", name = "Esso Roma",
                                address = "Via Roma 1, Roma",
                                prices = listOf(testPrice(FuelGrade.UNLEADED_95_E10, 1.889)),
                            ),
                        ),
                    )
                    "here-fuel" -> FuelFetchOutcome.Success(
                        listOf(
                            testQuote(
                                "here-fuel", "here-esso", 41.9029, 12.4964, brand = "Esso", name = "Esso Roma",
                                address = "Via Roma 1, Roma",
                                prices = listOf(testPrice(FuelGrade.DIESEL_B7, 1.749)),
                            ),
                        ),
                    )
                    else -> FuelFetchOutcome.Success(emptyList())
                }
            },
        )
        val result = service.station(place, FuelGrade.DIESEL_B7)
        val diesel = result.matches.firstOrNull { m ->
            FuelTruthRules.currentPrice(m.quote, FuelGrade.DIESEL_B7, T0, 24L * 3600 * 1000) != null
        }
        assertNotNull(diesel, "missing diesel at provider A falls back to provider B")
        assertEquals("here-fuel", diesel.quote.providerId)
    }

    @Test fun antimeridianWindowsSplitCleanly() {
        val polyline = listOf(LatLng(-17.0, 179.0), LatLng(-17.5, -179.5), LatLng(-18.0, -178.0))
        val windows = FuelRouteWindowPlanner.windows(polyline, windowMeters = 10_000.0, overlapMeters = 1_000.0)
        assertTrue(windows.size >= 2)
        assertTrue(windows.any { it.center.lng > 170.0 }, "east side window kept on +lng side")
        assertTrue(windows.any { it.center.lng < -170.0 }, "west side window kept on -lng side")
        assertTrue(windows.none { it.crossesAntimeridian }, "no window straddles ±180°")
    }

    @Test fun sydneyNearbyCallsNoWaAdapterAndReturnsNoPrices() = runBlocking {
        val called = mutableListOf<String>()
        val service = FuelPriceService(
            credentials = NoFuelCredentials,
            now = { T0 },
            fetcher = { adapter, _ -> called += adapter.descriptor.id; FuelFetchOutcome.Success(emptyList()) },
        )
        val result = service.nearby(LatLng(-33.86, 151.21), 5_000.0, FuelGrade.DIESEL_B7)
        assertFalse("au-wa-fuelwide" in called)
        assertTrue(result.quotes.isEmpty(), "stations stay search-visible with Price unavailable (Checkpoint 2)")
    }
}

class StageIFuelTruthAndMatchingTests {

    private val ttl = 24L * 3600 * 1000

    @Test fun staleMembershipOutOfStockAndCorruptNeverShowAsCurrent() {
        val fresh = testQuote("p", "1", 50.0, 14.0, prices = listOf(testPrice(FuelGrade.DIESEL_B7, 1.7, observedAt = T0)))
        assertTrue(FuelTruthRules.display(fresh, FuelGrade.DIESEL_B7, T0 + 1000, ttl) is FuelPriceDisplay.Current)

        val stale = testQuote("p", "2", 50.0, 14.0, prices = listOf(testPrice(FuelGrade.DIESEL_B7, 1.7, observedAt = T0 - ttl - 1)))
        val staleDisplay = FuelTruthRules.display(stale, FuelGrade.DIESEL_B7, T0, ttl)
        assertTrue(staleDisplay is FuelPriceDisplay.LastReported)
        assertEquals(T0 - ttl - 1, (staleDisplay as FuelPriceDisplay.LastReported).observedAtMillis)

        val member = testQuote("p", "3", 50.0, 14.0, prices = listOf(testPrice(FuelGrade.DIESEL_B7, 1.5, membershipOnly = true)))
        assertTrue(FuelTruthRules.display(member, FuelGrade.DIESEL_B7, T0, ttl) is FuelPriceDisplay.Unavailable)

        val oos = testQuote("p", "4", 50.0, 14.0, prices = listOf(testPrice(FuelGrade.DIESEL_B7, 1.7, stock = FuelStockStatus.OUT_OF_STOCK)))
        assertTrue(FuelTruthRules.display(oos, FuelGrade.DIESEL_B7, T0, ttl) is FuelPriceDisplay.Unavailable)

        val corrupt = testQuote(
            "p", "5", 50.0, 14.0,
            prices = listOf(FuelGradePrice(FuelGrade.DIESEL_B7, 0L, 3, "EUR", FuelUnit.LITRE, observedAtMillis = T0)),
        )
        assertTrue(FuelTruthRules.display(corrupt, FuelGrade.DIESEL_B7, T0, ttl) is FuelPriceDisplay.Unavailable)
        assertNull(FuelTruthRules.currentPrice(corrupt, FuelGrade.DIESEL_B7, T0, ttl))
    }

    @Test fun oppositeMotorwaySidesNeverShareAPrice() {
        val place = Place(
            id = "osm:d5-north", name = "Shell D5 směr Praha", location = LatLng(50.0, 14.0),
            source = "osm", address = "D5 km 12",
        )
        val north = testQuote(
            "cz-mapapump", "n1", 50.00036, 14.0, brand = "Shell", name = "Shell D5 směr Praha",
            side = RoadAccessSide.NORTHBOUND,
            prices = listOf(testPrice(FuelGrade.DIESEL_B7, 38.9, currency = "CZK", scale = 2)),
        )
        val south = testQuote(
            "cz-mapapump", "s1", 49.99982, 14.0, brand = "Shell", name = "Shell D5 směr Plzeň",
            side = RoadAccessSide.SOUTHBOUND,
            prices = listOf(testPrice(FuelGrade.DIESEL_B7, 37.9, currency = "CZK", scale = 2)),
        )
        val match = FuelStationMatcher.match(place, listOf(south, north))
        assertNotNull(match)
        assertEquals("n1", match.quote.providerStationId, "own-direction price only, never the cheaper opposite side")
        assertEquals(1, FuelStationMatcher.candidates(place, listOf(south, north)).size)
        assertEquals("praha", FuelStationMatcher.directionToken("Shell D5 směr Praha"))
    }

    @Test fun usAndCanadaUnitsAndGradesStayDistinct() {
        assertEquals(3.785411784, FuelUnit.US_GALLON.litresPerUnit()!!, 1e-12)
        assertEquals(4.54609, FuelUnit.IMPERIAL_GALLON.litresPerUnit()!!, 1e-12)
        assertEquals(1.0, FuelUnit.LITRE.litresPerUnit()!!, 1e-12)
        assertNull(FuelUnit.KILOGRAM.litresPerUnit(), "CNG kilograms never convert to litres")

        val us = testQuote(
            "us", "us1", 40.0, -74.0,
            prices = listOf(testPrice(FuelGrade.US_REGULAR_87, 3.499, currency = "USD", unit = FuelUnit.US_GALLON)),
        )
        val eu = testQuote(
            "eu", "eu1", 50.0, 14.0,
            prices = listOf(testPrice(FuelGrade.UNLEADED_95_E10, 1.789)),
        )
        val ca = testQuote(
            "ca", "ca1", 43.7, -79.4,
            prices = listOf(testPrice(FuelGrade.UNLEADED_95_E10, 1.699, currency = "CAD")),
        )
        val ttlFor: (String) -> Long = { ttl }

        // No trustworthy rate: converted group first, unconverted (CAD) last, US AKI untouched.
        val ranked = FuelPriceComparison.rank(listOf(us, eu, ca), FuelGrade.UNLEADED_95_E10, "EUR", emptyList(), T0, ttlFor)
        assertEquals(listOf("eu1", "ca1"), ranked.map { it.quote.providerStationId })
        assertEquals("CAD/L", ranked[1].groupLabel)
        assertNull(ranked[1].convertedPerLitre)
        assertTrue(FuelPriceComparison.rank(listOf(us, eu, ca), FuelGrade.US_REGULAR_87, "EUR", emptyList(), T0, ttlFor).map { it.quote.providerStationId } == listOf("us1"))

        // With a fresh timestamped rate the US gallon price converts per litre correctly.
        val rates = listOf(FuelExchangeRate("USD", "EUR", 0.92, T0))
        val usRanked = FuelPriceComparison.rank(listOf(us), FuelGrade.US_REGULAR_87, "EUR", rates, T0, ttlFor)
        val expected = 3.499 / 3.785411784 * 0.92
        assertTrue(abs(usRanked.single().convertedPerLitre!! - expected) < 0.001, "US gal -> EUR/L conversion")

        // Stale rate (8 days) is not trusted.
        val staleRates = listOf(FuelExchangeRate("USD", "EUR", 0.92, T0 - 8L * 24 * 3600 * 1000))
        val staleRanked = FuelPriceComparison.rank(listOf(us), FuelGrade.US_REGULAR_87, "EUR", staleRates, T0, ttlFor)
        assertNull(staleRanked.single().convertedPerLitre)
    }

    @Test fun gradeSwitchChangesComparablePrice() {
        val quote = testQuote(
            "p", "g1", 50.0, 14.0,
            prices = listOf(
                testPrice(FuelGrade.DIESEL_B7, 1.659),
                testPrice(FuelGrade.UNLEADED_95_E10, 1.789),
            ),
        )
        val ttlFor: (String) -> Long = { ttl }
        val diesel = FuelPriceComparison.rank(listOf(quote), FuelGrade.DIESEL_B7, "EUR", emptyList(), T0, ttlFor).single()
        val petrol = FuelPriceComparison.rank(listOf(quote), FuelGrade.UNLEADED_95_E10, "EUR", emptyList(), T0, ttlFor).single()
        assertEquals(1.659, diesel.price.amount, 1e-9)
        assertEquals(1.789, petrol.price.amount, 1e-9)
    }
}

class StageIFuelCoverageMatrixTests {

    @Test fun matrixIsDerivedFromRegistryAndWrittenToDocs() {
        val markdown = FuelCoverageMatrix.generate()
        assertTrue(markdown.contains("cz-mapapump"))
        assertTrue(markdown.contains("requires_credentials"))
        assertTrue(markdown.contains("verified_prices"))
        assertTrue(markdown.contains("station_search_only"))
        assertTrue(markdown.contains("Tokyo") && markdown.contains("Sydney"))
        assertTrue(markdown.contains("MIMIT"))

        // Persist the derived matrix (jvmTest working dir is android/core).
        val dir = listOf(File("../../docs"), File("../docs"), File("docs")).firstOrNull { it.isDirectory }
            ?: File("../../docs")
        dir.mkdirs()
        File(dir, "FUEL_COVERAGE_MATRIX.md").writeText(markdown)
    }
}
