package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage D-2a (D6–D9) pure-core contracts: pause gate, trip-action completeness,
 * live-alternatives retention for every mode, along-route detour honesty +
 * preview-before-insert, and arrival-offer / saved-car protection rules.
 */
class AuroraStageD2aTests {
    private fun line(points: List<LatLng>): List<LatLng> = points

    private fun route(
        mode: TravelMode,
        polyline: List<LatLng>,
        duration: Double = 600.0,
        source: String = "valhalla",
    ) = Route(
        mode = mode, polyline = polyline, distanceMeters = Geo.length(polyline),
        typicalSeconds = duration, trafficSeconds = null, summary = null,
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", polyline.first(), 0.0, 100.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", polyline.last(), Geo.length(polyline), 0.0),
        ),
        source = source,
    )

    // ---- D6 pause gate ----

    @Test
    fun guidancePauseSuppressesVoiceAndRerouteButKeepsTripAlive() {
        val gate = GuidancePause()
        assertTrue(gate.acceptsVoice)
        assertTrue(gate.acceptsReroute)
        assertFalse(gate.resume(), "resume when never paused is not a transition")
        gate.pause()
        assertTrue(gate.paused)
        assertFalse(gate.acceptsVoice, "paused: no spoken prompts")
        assertFalse(gate.acceptsReroute, "paused: no automatic rerouting")
        gate.pause()
        assertTrue(gate.paused, "double pause stays paused")
        assertTrue(gate.resume())
        assertFalse(gate.paused)
        assertTrue(gate.acceptsVoice && gate.acceptsReroute)
        assertFalse(gate.resume(), "second resume is a no-op transition")
    }

    // ---- D6 expanded grid completeness ----

    @Test
    fun expandedGridIsCompleteForEveryModeIncludingCycling() {
        for (mode in TravelMode.entries) {
            val withQuick = NavTripActions.actions(mode, quickControls = true)
            assertTrue(
                NavTripActions.required.all { it in withQuick },
                "$mode grid must contain every required action: $withQuick",
            )
            // Voice/location live in the collapsed panel when it fits…
            assertFalse(NavTripActionId.VOICE in withQuick)
            assertFalse(NavTripActionId.MY_LOCATION in withQuick)
            // …and move into the grid when it does not.
            val withoutQuick = NavTripActions.actions(mode, quickControls = false)
            assertTrue(NavTripActionId.VOICE in withoutQuick)
            assertTrue(NavTripActionId.MY_LOCATION in withoutQuick)
            assertTrue(NavTripActions.required.all { it in withoutQuick })
            // No duplicates, stable order: stops first, settings before the panel-only pair.
            assertEquals(withoutQuick.size, withoutQuick.distinct().size)
            assertEquals(NavTripActionId.STOPS_ITINERARY, withoutQuick.first())
            assertTrue(withoutQuick.indexOf(NavTripActionId.NAV_SETTINGS) < withoutQuick.indexOf(NavTripActionId.VOICE))
            assertTrue(withoutQuick.indexOf(NavTripActionId.PAUSE_RESUME) < withoutQuick.indexOf(NavTripActionId.MAP_LAYERS))
        }
        assertTrue(PreviewLayout.supportsAlternatives(TravelMode.BIKE), "D7: cycling alternatives supported")
        assertTrue(PreviewLayout.supportsAlternatives(TravelMode.WALK))
        assertTrue(PreviewLayout.supportsAlternatives(TravelMode.DRIVE))
    }

    // ---- D7 live alternatives retention ----

    @Test
    fun alternativesAreAvailableForDrivingWalkingAndCyclingWithTrueDeltas() {
        val current = line((0..20).map { LatLng(51.50, -0.12 + it * 0.001) })
        // A genuinely divergent candidate: north, east, back south (~500 m north leg).
        val detour = mutableListOf<LatLng>()
        detour += current.first()
        detour += LatLng(51.505, -0.12)
        detour += LatLng(51.505, -0.105)
        detour += LatLng(51.50, -0.105)
        detour += current.last()
        for (mode in TravelMode.entries) {
            val candidate = route(mode, detour, duration = 480.0)
            val outcome = NavAlternatives.outcome(
                routes = listOf(candidate),
                currentPolyline = current,
                referenceSeconds = 600.0,
                referenceMeters = Geo.length(current),
                error = null,
            )
            val ready = outcome as? AlternativeOutcome.Ready
            assertNotNull(ready, "$mode divergent candidate must be offered: $outcome")
            assertEquals(1, ready.candidates.size)
            assertEquals(-120.0, ready.candidates.single().deltaSeconds, 0.001)
            assertTrue(ready.candidates.single().faster)
        }
    }

    @Test
    fun alternativesCancelFailAndEmptyRetainTheActiveTrip() {
        val current = line((0..10).map { LatLng(51.50, -0.12 + it * 0.001) })
        val origin = AlternativeOrigin.snapshot(current.first(), null, 10.0, 100L)!!
        val request = AlternativeRequest(
            id = 7, routeGeneration = 3L, stops = emptyList(), origin = origin,
            referenceSeconds = 600.0, referenceMeters = 1000.0, currentPolyline = current,
        )
        val candidate = AlternativeRoute(route(TravelMode.BIKE, current.reversed(), 500.0), -100.0, 50.0)
        val candidates = listOf(candidate)
        // Preview only ever selects; adoption needs the preview + a still-current request.
        assertEquals(candidate, NavAlternatives.preview(candidates, 0))
        assertNull(NavAlternatives.preview(candidates, 5))
        assertEquals(candidate.route, NavAlternatives.select(request, 7, 3L, emptyList(), stopped = false, arrived = false, candidates, 0))
        // Stale generation (reroute happened), stopped, or arrived: no adoption, trip retained.
        assertNull(NavAlternatives.select(request, 7, 4L, emptyList(), false, false, candidates, 0))
        assertNull(NavAlternatives.select(request, 8, 3L, emptyList(), false, false, candidates, 0))
        assertNull(NavAlternatives.select(request, 7, 3L, emptyList(), stopped = true, arrived = false, candidates, 0))
        assertNull(NavAlternatives.select(request, 7, 3L, emptyList(), stopped = false, arrived = true, candidates, 0))
        assertNull(NavAlternatives.confirm(request, 7, 3L, emptyList(), false, false, candidates, previewIndex = null))
        // Failure and empty outcomes never masquerade as choices.
        assertTrue(NavAlternatives.outcome(emptyList(), current, 600.0, 1000.0) is AlternativeOutcome.NoAlternatives)
        val failed = NavAlternatives.outcome(emptyList(), current, 600.0, 1000.0, error = "offline")
        assertEquals("offline", (failed as AlternativeOutcome.Failed).message)
        assertTrue(NavAlternatives.visibleRoutes(open = false, candidates).isEmpty(), "dismissed panel draws nothing")
        assertEquals(listOf(candidate.route), NavAlternatives.visibleRoutes(open = true, candidates))
    }

    // ---- D8 detour + preview ----

    @Test
    fun alongRouteCategoriesCoverEveryRequiredKind() {
        val required = setOf(
            AlongRouteCategory.FUEL, AlongRouteCategory.CHARGING, AlongRouteCategory.FOOD,
            AlongRouteCategory.PARKING, AlongRouteCategory.TOILETS, AlongRouteCategory.REST_STOP,
        )
        assertTrue(required.all { it in AlongRouteCategory.entries.toSet() })
        assertTrue(AlongRouteCategory.PHARMACY in AlongRouteCategory.entries, "existing pharmacy kept")
        assertTrue(AlongRouteCategory.entries.all { it.query.isNotBlank() })
    }

    @Test
    fun routedDetourIsHonestAndFallbackNeverPretendsToBeRouted() {
        val routed = AlongRouteDetour.routed(180.0, 900.0)
        assertEquals(DetourEstimate(180.0, 900.0, routed = true), routed)
        assertEquals(0.0, AlongRouteDetour.routed(-30.0, 100.0)?.extraSeconds, "negative extra clamps to zero")
        assertNull(AlongRouteDetour.routed(Double.NaN, 100.0))
        // Same engines, different answers: routed comparison wins, in both directions.
        assertEquals(
            DetourEstimate(120.0, 500.0, routed = true),
            AlongRouteDetour.fromDurations(600.0, 720.0, 500.0, straightOffsetMeters = 300.0),
        )
        assertEquals(
            0.0,
            AlongRouteDetour.fromDurations(600.0, 540.0, -50.0, straightOffsetMeters = 300.0)?.extraSeconds,
            "traffic can make the via faster: extra clamps at zero, still routed",
        )
        // No routing answer: straight-line hint with NO seconds and routed=false.
        val hint = AlongRouteDetour.estimate(null, straightOffsetMeters = 250.0)
        assertFalse(hint.routed)
        assertNull(hint.extraSeconds)
        assertEquals(500.0, hint.extraMeters, 0.001)
        val unrouted = AlongRouteDetour.fromDurations(null, null, null, straightOffsetMeters = 100.0)
        assertFalse(unrouted.routed)
        assertNull(unrouted.extraSeconds)
        // A non-routed estimate passed in is never upgraded by estimate().
        assertFalse(AlongRouteDetour.estimate(hint, 999.0).routed)
    }

    @Test
    fun detourPreviewInsertsOnlyOnConfirmAndCancelKeepsEverything() {
        val place = Place("id-1", "Services", LatLng(51.5, -0.11), "osm")
        val preview = AlongRoutePreview()
        assertFalse(preview.previewing)
        assertNull(preview.confirm(), "nothing previewed, nothing inserted")
        val est = AlongRouteDetour.routed(240.0, 1200.0)!!
        assertTrue(preview.select(place, est, aheadMeters = 8000.0))
        assertTrue(preview.previewing)
        assertEquals(place, preview.place)
        // Back/Cancel: preview discarded, no place handed out, route untouched by construction.
        preview.cancel()
        assertFalse(preview.previewing)
        assertNull(preview.confirm())
        // Re-select + confirm is the single insert path.
        assertTrue(preview.select(place, est, aheadMeters = 8000.0))
        assertEquals(place, preview.confirm())
        assertFalse(preview.previewing)
        // A place without a real position can never be previewed.
        val broken = Place("id-2", "Nowhere", LatLng(Double.NaN, 0.0), "osm")
        assertFalse(preview.select(broken, est, 100.0))
        assertFalse(preview.previewing)
    }

    // ---- D9 arrival offers + saved-car guard ----

    @Test
    fun arrivalOffersComeOnlyFromRealEvidenceNearArrival() {
        val dest = LatLng(51.5, -0.12)
        val entranceFar = LatLng(51.5, -0.118) // ~140 m from the pin
        val entranceNear = LatLng(51.5002, -0.12) // ~22 m: inside the pin's own footprint
        val parks = listOf(
            CarPark("p1", "Central", LatLng(51.501, -0.119), 130.0, fee = false, spaces = 200, kind = null),
            CarPark("p2", "Farther", LatLng(51.51, -0.11), 900.0, fee = true, spaces = 50, kind = null),
        )
        val offers = ArrivalOffers.offers(entranceFar, parks, dest, walkMeters = 1200.0, includeFinalWalk = true)
        assertEquals(
            listOf(ArrivalOfferKind.ENTRANCE, ArrivalOfferKind.PARKING, ArrivalOfferKind.FINAL_WALK),
            offers.map { it.kind },
        )
        assertEquals("Central", offers[1].label)
        // Near entrance, no parking data, walk too far: nothing is invented.
        assertTrue(
            ArrivalOffers.offers(entranceNear, emptyList(), dest, walkMeters = 5000.0, includeFinalWalk = true).isEmpty()
        )
        // Walk offer only inside the offer window.
        assertTrue(
            ArrivalOffers.offers(null, emptyList(), dest, walkMeters = 1499.0, includeFinalWalk = true)
                .single().kind == ArrivalOfferKind.FINAL_WALK
        )
        assertTrue(
            ArrivalOffers.offers(null, emptyList(), dest, walkMeters = 1501.0, includeFinalWalk = true).isEmpty()
        )
        assertTrue(ArrivalOffers.offers(null, parks, dest, walkMeters = null, includeFinalWalk = false)
            .none { it.kind == ArrivalOfferKind.FINAL_WALK })

        assertTrue(ArrivalOffers.nearArrival(1499.0, arrived = false))
        assertTrue(ArrivalOffers.nearArrival(1500.0, arrived = false))
        assertFalse(ArrivalOffers.nearArrival(1501.0, arrived = false))
        assertFalse(ArrivalOffers.nearArrival(null, arrived = false))
        assertTrue(ArrivalOffers.nearArrival(null, arrived = true))
    }

    @Test
    fun savedCarIsProtectedFromBriefIntermediateStops() {
        val saved = Place("parking:1", "Parked car", LatLng(51.5, -0.12), "osm")
        val sameSpot = LatLng(51.5001, -0.12)
        val elsewhere = LatLng(51.52, -0.10)
        // Explicit user save and genuine final arrival always may replace the saved car.
        assertTrue(ArrivalOffers.maySaveParking(ParkingSaveContext.EXPLICIT_USER, saved, elsewhere))
        assertTrue(ArrivalOffers.maySaveParking(ParkingSaveContext.FINAL_ARRIVAL, saved, elsewhere))
        assertTrue(ArrivalOffers.maySaveParking(ParkingSaveContext.EXPLICIT_USER, null, elsewhere))
        // A brief intermediate stop elsewhere never overwrites; at the same spot it may.
        assertFalse(ArrivalOffers.maySaveParking(ParkingSaveContext.INTERMEDIATE_STOP, saved, elsewhere))
        assertTrue(ArrivalOffers.maySaveParking(ParkingSaveContext.INTERMEDIATE_STOP, saved, sameSpot))
        assertTrue(ArrivalOffers.maySaveParking(ParkingSaveContext.INTERMEDIATE_STOP, null, elsewhere))
    }
}
