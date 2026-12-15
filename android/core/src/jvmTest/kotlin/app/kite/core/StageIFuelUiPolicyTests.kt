package app.kite.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage I Checkpoint 2 policy tests: Canada AKI mapping, MapaPump usage parsing + quota
 * tile economy, FuelPresentation sorting, FuelMapLabelPlanner collisions/identity, and
 * every price-text state in EN/CZ. Deterministic, no network.
 */

private const val U0 = FuelProviderRegistry.LIVE_VERIFIED_DAY_MS

private fun uPrice(
    grade: FuelGrade,
    amount: Double,
    currency: String = "EUR",
    unit: FuelUnit = FuelUnit.LITRE,
    scale: Int = 3,
    observedAt: Long? = U0,
    stock: FuelStockStatus = FuelStockStatus.AVAILABLE,
): FuelGradePrice = FuelGradePrice.fromAmount(
    grade = grade, amount = amount, scale = scale, currencyCode = currency, unit = unit,
    serviceBasis = FuelServiceBasis.SELF_SERVICE, stockStatus = stock, observedAtMillis = observedAt,
)

private fun uQuote(
    provider: String,
    id: String,
    lat: Double,
    lng: Double,
    brand: String = "",
    prices: List<FuelGradePrice>,
): FuelStationQuote = FuelStationQuote(
    providerId = provider, providerStationId = id, location = LatLng(lat, lng),
    normalizedBrand = brand, stationName = "Station $id", prices = prices,
    fetchedAtMillis = U0, attribution = "test",
)

private fun uPlace(id: String, name: String, lat: Double, lng: Double, address: String? = null): Place =
    Place(id = id, name = name, location = LatLng(lat, lng), source = "osm", address = address)

class StageIFuelCanadaAndUsageTests {

    @Test fun canadaCad87MapsToUsRegularNeverRon95() {
        val json = """
            {"stations":[{"id":"ca1","name":"Petro-Canada Toronto","brandName":"Petro-Canada",
              "location":{"lat":43.7,"lng":-79.4},
              "prices":[{"fuelType":"87","price":1.699,"currency":"CAD"},
                        {"fuelType":"REGULAR","price":1.699,"currency":"CAD"}]}]}
        """.trimIndent()
        val quotes = HereFuelAdapter.parse(json.toByteArray(), U0)
        val q = quotes.single()
        assertTrue(q.prices.isNotEmpty())
        assertTrue(
            q.prices.all { it.grade != FuelGrade.UNLEADED_95_E10 },
            "CAD AKI 87 must never become EU RON 95",
        )
        assertTrue(q.prices.all { it.grade == FuelGrade.US_REGULAR_87 })
        assertTrue(q.prices.all { it.currencyCode == "CAD" && it.unit == FuelUnit.LITRE })
    }

    @Test fun mapaPumpUsageParsesEnvelopeAndNotice() {
        val json = """
            {"data":{"plan":"Základní","month":{"used":37,"limit":100,"remaining":63,"percent":37.0,
              "resets_at":"2027-01-01T00:00:00Z"},"minute_limit":10},
             "meta":{"request_id":"req_1","usage_notice":"Využito 80 % měsíční kvóty"}}
        """.trimIndent()
        val usage = CzechMapaPumpAdapter.parseUsage(json.toByteArray())
        assertEquals("Základní", usage.plan)
        assertEquals(37, usage.used)
        assertEquals(100, usage.limit)
        assertEquals(63, usage.remaining)
        assertEquals(37.0, usage.percent)
        assertEquals(10, usage.minuteLimit)
        assertEquals("Využito 80 % měsíční kvóty", usage.notice)
        assertNotNullValue(usage.resetsAtMillis)
    }

    private fun assertNotNullValue(v: Any?) = assertTrue(v != null)

    @Test fun czechQuotaTileServesSecondNearbyFromCache() = runBlocking {
        var calls = 0
        var lastLimit = -1
        var lastRadius = -1.0
        val service = FuelPriceService(
            credentials = object : FuelCredentialProvider {
                override fun credentialFor(providerId: String): String? =
                    if (providerId == "cz-mapapump") "mp_test" else null
            },
            now = { U0 },
            fetcher = { adapter, query ->
                calls++
                lastLimit = query.limit
                lastRadius = query.radiusMeters
                FuelFetchOutcome.Success(
                    listOf(uQuote("cz-mapapump", "cz1", 50.0, 14.0, prices = listOf(uPrice(FuelGrade.DIESEL_B7, 38.9, currency = "CZK", scale = 2)))),
                )
            },
        )
        service.nearby(LatLng(50.0, 14.0), 8_000.0, FuelGrade.DIESEL_B7)
        service.nearby(LatLng(50.05, 14.05), 8_000.0, FuelGrade.DIESEL_B7)
        assertEquals(1, calls, "second nearby inside the same 0.15° CZ tile must come from cache")
        assertEquals(20, lastLimit, "MapaPump is queried with the quota-saving limit=20")
        assertTrue(lastRadius in 5_000.0..20_000.0, "effective CZ radius bounded to the free-tier window: $lastRadius")
    }
}

class StageIFuelPresentationTests {

    private val ttlFor: (String) -> Long = { FuelProviderRegistry.default.descriptor(it)?.ttlMillis ?: 86_400_000L }

    @Test fun sortingUnknownsLastAndOffRouteHasNoDetour() {
        val places = listOf(uPlace("a", "A", 50.0, 14.0), uPlace("b", "B", 50.01, 14.0), uPlace("c", "C", 50.02, 14.0))
        val rows = FuelPresentation.rowsForPlaces(
            places,
            quoteForPlace = { null },
            aheadForPlace = { null },
            detourForPlace = { null },
            distanceForPlace = { 1_000.0 },
        )
        assertTrue(rows.all { it.detour == null && it.aheadMeters == null }, "off-route rows never invent a detour")

        val routed = FuelPresentationRow(places[0], detour = AlongRouteDetour.routed(300.0, 4_000.0))
        val hint = FuelPresentationRow(places[1], detour = AlongRouteDetour.straightLineHint(500.0))
        val unknown = FuelPresentationRow(places[2])
        val sorted = FuelPresentation.sortRows(
            listOf(unknown, hint, routed), FuelSortMode.SMALLEST_DETOUR, FuelGrade.DIESEL_B7, "EUR", emptyList(), U0, ttlFor,
        )
        assertEquals(listOf("a", "b", "c"), sorted.map { it.place.id }, "routed < hint < unknown")
    }

    @Test fun lowestPriceComparesOnlyEquivalentAndGroupsUnknownCurrency() {
        val eurQuote = uQuote("eu", "eur1", 50.0, 14.0, prices = listOf(uPrice(FuelGrade.DIESEL_B7, 1.659)))
        val cadQuote = uQuote("ca", "ca1", 50.01, 14.0, prices = listOf(uPrice(FuelGrade.DIESEL_B7, 1.899, currency = "CAD")))
        val petrolOnly = uQuote("eu", "p1", 50.02, 14.0, prices = listOf(uPrice(FuelGrade.UNLEADED_95_E10, 1.5)))
        val rows = listOf(
            FuelPresentationRow(uPlace("ca", "CA", 50.01, 14.0), quote = cadQuote, aheadMeters = 100.0),
            FuelPresentationRow(uPlace("pt", "PT", 50.02, 14.0), quote = petrolOnly, aheadMeters = 50.0),
            FuelPresentationRow(uPlace("eu", "EU", 50.0, 14.0), quote = eurQuote, aheadMeters = 9_000.0),
            FuelPresentationRow(uPlace("no", "NO", 50.03, 14.0), quote = null, aheadMeters = 9_999.0),
        )
        val sorted = FuelPresentation.sortRows(rows, FuelSortMode.LOWEST_PRICE, FuelGrade.DIESEL_B7, "EUR", emptyList(), U0, ttlFor)
        assertEquals(
            listOf("eu", "ca", "pt", "no"), sorted.map { it.place.id },
            "converted EUR first, unconverted CAD group next, no-diesel/no-price last (unknowns last)",
        )
    }

    @Test fun nearestAheadUsesAheadThenDistance() {
        val rows = listOf(
            FuelPresentationRow(uPlace("far", "Far", 50.05, 14.0), aheadMeters = 5_000.0),
            FuelPresentationRow(uPlace("near", "Near", 50.001, 14.0), aheadMeters = 200.0),
            FuelPresentationRow(uPlace("off", "Off", 50.0, 14.0), distanceMeters = 50.0),
        )
        val sorted = FuelPresentation.sortRows(rows, FuelSortMode.NEAREST_AHEAD, FuelGrade.DIESEL_B7, "EUR", emptyList(), U0, ttlFor)
        assertEquals(listOf("off", "near", "far"), sorted.map { it.place.id })
    }
}

class StageIFuelMapLabelTests {

    private val ttlFor: (String) -> Long = { 86_400_000L }

    @Test fun plannerFiltersCollisionsAndPrioritisesSelected() {
        val selected = uPlace("sel", "Shell Vybraná", 50.0, 14.0)
        val close = uPlace("close", "Shell Blízká", 50.0009, 14.0) // ~100 m away
        val far = uPlace("far", "Shell Daleká", 50.01, 14.0) // ~1.1 km away
        val rows = listOf(
            FuelPresentationRow(close, quote = uQuote("p", "close", 50.0009, 14.0, prices = listOf(uPrice(FuelGrade.DIESEL_B7, 1.7)))),
            FuelPresentationRow(far, quote = uQuote("p", "far", 50.01, 14.0, prices = listOf(uPrice(FuelGrade.DIESEL_B7, 1.8)))),
            FuelPresentationRow(selected, quote = uQuote("p", "sel", 50.0, 14.0, brand = "Shell", prices = listOf(uPrice(FuelGrade.DIESEL_B7, 1.6)))),
        )
        val labels = FuelMapLabelPlanner.plan(
            rows, FuelGrade.DIESEL_B7, U0, ttlFor, czech = true,
            selectedPlaceId = "sel", zoom = 14.0,
        )
        assertEquals("sel", labels.first().placeId, "selected station always first/kept")
        assertTrue(labels.none { it.placeId == "close" }, "100 m neighbour collides at zoom 14 (300 m separation)")
        assertTrue(labels.any { it.placeId == "far" })
        // Shared identity: bubble id derives from the row's place id.
        assertEquals("fuel-price:sel", labels.first().id)
        assertEquals(labels.first().placeId, labels.first().sharedId)
        assertTrue(labels.first().selected)
    }

    @Test fun plannerKeepsRowOrderWithoutSelection() {
        val rows = listOf(
            FuelPresentationRow(uPlace("a", "A", 50.0, 14.0)),
            FuelPresentationRow(uPlace("b", "B", 50.02, 14.0)),
        )
        val labels = FuelMapLabelPlanner.plan(rows, FuelGrade.DIESEL_B7, U0, ttlFor, czech = false, zoom = 16.0)
        assertEquals(listOf("a", "b"), labels.map { it.placeId })
        assertEquals("Price unavailable", labels[0].title)
    }
}

class StageIFuelFormattingTests {

    @Test fun exactLocalizedFormatsForEveryMarket() {
        val czk = FuelGradePrice.fromAmount(FuelGrade.DIESEL_B7, 34.90, 2, "CZK", FuelUnit.LITRE)
        assertEquals("34,90 Kč/l", FuelText.formatPrice(czk, czech = true))
        assertEquals("34.90 Kč/l", FuelText.formatPrice(czk, czech = false))

        val eur = FuelGradePrice.fromAmount(FuelGrade.UNLEADED_95_E10, 1.789, 3, "EUR", FuelUnit.LITRE)
        assertEquals("1,789 €/l", FuelText.formatPrice(eur, czech = true))
        assertEquals("1.789 €/l", FuelText.formatPrice(eur, czech = false))

        val gbp = FuelGradePrice(grade = FuelGrade.UNLEADED_95_E10, priceMinorUnits = 1447, minorScale = 3, currencyCode = "GBP", unit = FuelUnit.LITRE)
        assertEquals("£1.447/l", FuelText.formatPrice(gbp, czech = false))

        val usd = FuelGradePrice.fromAmount(FuelGrade.US_REGULAR_87, 3.89, 2, "USD", FuelUnit.US_GALLON)
        assertEquals("$3.89/US gal", FuelText.formatPrice(usd, czech = false))

        val aud = FuelGradePrice.fromAmount(FuelGrade.DIESEL_B7, 1.95, 2, "AUD", FuelUnit.LITRE)
        assertEquals("A\$1.95/l", FuelText.formatPrice(aud, czech = false))
    }

    @Test fun displayStatesCurrentLastReportedUnavailableOutOfStock() {
        val ttl = 86_400_000L
        fun quoteWith(price: FuelGradePrice) = uQuote("p", "s", 50.0, 14.0, prices = listOf(price))

        val current = quoteWith(uPrice(FuelGrade.DIESEL_B7, 1.659))
        assertEquals("1,659 €/l", FuelText.displayText(current, FuelGrade.DIESEL_B7, U0 + 1000, ttl, czech = true))
        assertEquals("1.659 €/l", FuelText.displayText(current, FuelGrade.DIESEL_B7, U0 + 1000, ttl, czech = false))

        val stale = quoteWith(uPrice(FuelGrade.DIESEL_B7, 1.659, observedAt = U0 - ttl - 1))
        assertTrue(FuelText.displayText(stale, FuelGrade.DIESEL_B7, U0, ttl, czech = true).startsWith("Poslední cena"))
        assertTrue(FuelText.displayText(stale, FuelGrade.DIESEL_B7, U0, ttl, czech = false).startsWith("Last reported"))

        val oos = quoteWith(uPrice(FuelGrade.DIESEL_B7, 1.659, stock = FuelStockStatus.OUT_OF_STOCK))
        assertEquals("Vyprodáno", FuelText.displayText(oos, FuelGrade.DIESEL_B7, U0, ttl, czech = true))
        assertEquals("Out of stock", FuelText.displayText(oos, FuelGrade.DIESEL_B7, U0, ttl, czech = false))

        assertEquals("Cena nedostupná", FuelText.displayText(null, FuelGrade.DIESEL_B7, U0, ttl, czech = true))
        assertEquals("Price unavailable", FuelText.displayText(current, FuelGrade.LPG, U0, ttl, czech = false))
    }
}
