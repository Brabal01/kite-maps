package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Stage K integration contracts: one deterministic pass over the cross-phase seams that
 * must still hold together at delivery — AI engine availability (A1), the Photo 7 sheet
 * latch (B/H), verified transit identity + door-to-door ranking (H), geography-only fuel
 * selection + truth rules (I), and the same-geometry traffic repaint lifecycle (J).
 * Pure JVM, no network, no device claims.
 */
class StageKIntegrationTests {

    private val now = 1_800_000_000_000L

    // ---- A1: Apple AI bridge supported/unsupported paths ----

    @Test fun aiMatrixWeakLinkedIosAndIphone14AndFoundation() {
        // iOS 16.0-16.3: weak-linked llama unavailable -> deterministic degradation.
        val weakLinked = KiteAiDeviceCapabilities(
            osMajorVersion = 16, osMinorVersion = 2,
            downloadedModelInstalled = true, downloadedModelReady = true,
        )
        assertEquals(
            KiteAiEngineSelection.Degraded(TripAssistantDegradation.MODEL_NOT_READY),
            KiteAiEngineSelector.select(KiteAiEngine.DOWNLOADED_LLAMA, weakLinked),
        )
        assertEquals(
            KiteAiEngineSelection.Degraded(TripAssistantDegradation.MODEL_NOT_READY),
            KiteAiEngineSelector.select(KiteAiEngine.AUTO_LOCAL, weakLinked),
        )

        // iPhone 14 on iOS 16.4+ without Apple Intelligence: downloaded Qwen is the path.
        val iphone14 = KiteAiDeviceCapabilities(
            osMajorVersion = 16, osMinorVersion = 4,
            downloadedModelInstalled = true, downloadedModelReady = true,
            appleFoundationAvailable = false, appleFoundationLanguageSupported = false,
        )
        assertEquals(
            KiteAiEngineSelection.Selected(KiteAiEngine.DOWNLOADED_LLAMA),
            KiteAiEngineSelector.select(KiteAiEngine.AUTO_LOCAL, iphone14),
        )

        // iOS 26 with Foundation Models ready + language supported: Apple engine selectable.
        val appleReady = KiteAiDeviceCapabilities(
            osMajorVersion = 26, osMinorVersion = 0,
            downloadedModelInstalled = false, downloadedModelReady = false,
            appleFoundationAvailable = true, appleFoundationLanguageSupported = true,
        )
        assertEquals(
            KiteAiEngineSelection.Selected(KiteAiEngine.APPLE_FOUNDATION),
            KiteAiEngineSelector.select(KiteAiEngine.AUTO_LOCAL, appleReady),
        )

        // Private mode stands down before everything.
        assertEquals(
            KiteAiEngineSelection.Degraded(TripAssistantDegradation.PRIVATE_MODE),
            KiteAiEngineSelector.select(
                KiteAiEngine.AUTO_LOCAL,
                iphone14.copy(privateMode = true),
            ),
        )
    }

    // ---- B/H: Photo 7 latch survives a panel switch above MINIMUM ----

    @Test fun sheetBodyLatchImmediateAcrossPanelSwitch() {
        val aboveMinimum = SheetReveal.showsBody(liveHeightDp = 400f, minimumDp = 112f)
        assertTrue(aboveMinimum)
        // Drive -> Transit while bodyAllowed stays true: the new panel starts shown.
        assertTrue(SheetReveal.nextEverShown(wasEverShown = false, bodyAllowed = aboveMinimum))
        assertTrue(SheetReveal.nextEverShown(wasEverShown = false, bodyAllowed = true))
    }

    // ---- H: verified identity + door-to-door ranking with reference time ----

    private fun leg(departMin: Long, arriveMin: Long, tripId: String, line: String = "7"): TransitLeg {
        val base = now
        return TransitLeg(
            isWalk = false,
            mode = "TRAM",
            fromName = "A",
            toName = "B",
            depart = base + departMin * 60_000L,
            arrive = base + arriveMin * 60_000L,
            durationSeconds = (arriveMin - departMin) * 60.0,
        ).apply {
            this.line = line
            this.tripId = tripId
            path = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.05))
        }
    }

    private fun tripOf(leg: TransitLeg): TransitTrip = TransitTrip(
        depart = leg.depart,
        arrive = leg.arrive,
        durationSeconds = leg.durationSeconds,
        transfers = 0,
        legs = listOf(leg),
    )

    @Test fun transitIdentityAndReferenceTimeRankingHoldTogether() {
        val early = tripOf(leg(0, 50, "run-early"))
        val earlyAgain = tripOf(leg(0, 50, "run-early"))
        val lateSameLine = tripOf(leg(120, 170, "run-late"))
        val express = tripOf(leg(10, 35, "run-express"))
        val deduped = TransitItineraryIdentity.dedupe(listOf(early, earlyAgain, lateSameLine, express))
        assertEquals(3, deduped.size, "same run once; same line at a later time kept")

        val rows = TransitComparison.rows(listOf(early, express, lateSameLine), referenceTimeMillis = now)
        val fastest = rows.single { TransitBadge.FASTEST in it.badges }
        assertEquals("run-express", fastest.trip.legs.single().tripId)
        // Departed-trip semantics preserved for the UI copy layer.
        val departed = rows.first { it.trip.id == early.id }
        assertTrue((departed.leaveInMinutes(now + 120_000L) ?: 0L) < 0L)
    }

    // ---- I: geography-only fuel selection + truth rules ----

    @Test fun fuelSelectionBySearchedGeographyAndStaleTruth() {
        val registry = FuelProviderRegistry.default
        val rome = LatLng(41.9028, 12.4964)
        assertTrue(registry.keylessProvidersForPoint(rome).any { it.id == "it-fuelwide" })
        assertFalse(registry.providersForPoint(rome).any { it.id == "cz-mapapump" })
        assertTrue(registry.keylessProvidersForPoint(LatLng(-31.95, 115.86)).any { it.id == "au-wa-fuelwide" })
        assertFalse(registry.providersForPoint(LatLng(-33.86, 151.21)).any { it.id == "au-wa-fuelwide" })

        val quote = FuelStationQuote(
            providerId = "it-fuelwide",
            providerStationId = "it1",
            location = rome,
            prices = listOf(
                FuelGradePrice.fromAmount(
                    FuelGrade.DIESEL_B7, 1.749, 3, "EUR", FuelUnit.LITRE,
                    observedAtMillis = now - 8L * 24 * 3600 * 1000,
                ),
            ),
            fetchedAtMillis = now - 8L * 24 * 3600 * 1000,
        )
        val ttl = registry.descriptor("it-fuelwide")!!.ttlMillis
        assertTrue(
            FuelTruthRules.display(quote, FuelGrade.DIESEL_B7, now, ttl) is FuelPriceDisplay.LastReported,
            "beyond the feed TTL a price is last-reported, never current",
        )
    }

    // ---- J: same-geometry traffic lifecycle still repaints by revision ----

    @Test fun trafficLifecycleRevisionAndBlueRestore() {
        val line = (0..20).map { i -> LatLng(50.0, 14.0 + i * 0.0014) }
        val total = Geo.length(line)
        fun routeWith(spans: List<TrafficSpan>): Route = Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = total,
            typicalSeconds = 180.0,
            trafficSeconds = null,
            summary = "k",
            maneuvers = mutableListOf(),
            trafficSpans = spans,
            source = "google",
        )
        val clear = routeWith(emptyList())
        val jam = routeWith(listOf(TrafficSpan(3, 400.0, 500.0)))
        val worse = routeWith(listOf(TrafficSpan(4, 400.0, 500.0)))
        assertNotEquals(RouteTraffic.trafficRevision(clear), RouteTraffic.trafficRevision(jam))
        assertNotEquals(RouteTraffic.trafficRevision(jam), RouteTraffic.trafficRevision(worse))
        assertNotEquals(
            RouteTraffic.paintKey(jam, 0.0, trafficOn = true),
            RouteTraffic.paintKey(worse, 0.0, trafficOn = true),
        )
        val clearedPlan = RouteTraffic.paintPlan(total, 0.0, RouteTraffic.intervals(clear, 0.0))
        assertEquals(listOf(RoutePaintKind.BLUE), clearedPlan.map { it.kind })
        assertEquals("off", RouteTraffic.paintKey(jam, 0.0, trafficOn = false))
    }

    // ---- J Block C: dense-bus budget seam used by AppleMapContract ----

    @Test fun transitOverlayBudgetCapsDenseBusParts() {
        val center = LatLng(50.0, 14.0)
        fun bus(i: Int): Transitous.Line = Transitous.Line(
            points = listOf(LatLng(50.0 + i * 0.0001, 14.0), LatLng(50.001 + i * 0.0001, 14.001)),
            color = 0xFF0000L,
            metro = false,
            names = listOf("bus-$i"),
            vehicle = TransitLeg.Vehicle.BUS,
            modes = setOf(TransitFilterMode.BUS),
            key = "bus-$i",
            parts = listOf(listOf(LatLng(50.0 + i * 0.0001, 14.0), LatLng(50.001 + i * 0.0001, 14.001))),
        )
        val selected = TransitOverlayBudget.selectLines((0 until 400).map(::bus), focusedKey = null, center = center)
        assertTrue(TransitOverlayBudget.totalParts(selected) <= TransitOverlayBudget.MAX_ITEMS)
        assertEquals(TransitOverlayBudget.MAX_ITEMS, selected.size)
    }
}
