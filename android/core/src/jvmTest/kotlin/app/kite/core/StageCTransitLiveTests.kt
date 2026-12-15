package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C (KITE_NEON_MUSE_V2): Oběhy parse preservation, source policy/merge, vehicle-run
 * resolution, trustworthy progress, fake-clock cadence, and single-line vehicle filtering.
 * Fixtures mirror Neon's live-verified payloads (Prague/Olomouc cells, PID sub-source).
 */
class StageCObehyParseTests {

    private fun vehicleJson(
        id: String = "veh-1",
        lat: Double = 50.08, lon: Double = 14.43,
        positionAt: String? = "2026-12-15T09:00:00+01:00",
        source: String = "pid",
        tripId: String? = "jdf:trip:123",
        routeId: String? = "jdf:route:199001",
        shortName: String = "25",
        mode: String = "bus",
    ): String {
        val pos = if (positionAt == null) "" else """"position_at":"$positionAt","""
        val trip = if (tripId == null) "" else """"trip_id":"$tripId","""
        return """{"vehicle_id":"$id","latitude":$lat,"longitude":$lon,$pos"last_seen":"2026-12-15T09:00:30+01:00","state":"live","delay_min":2,"headsign":"Nádraží","source":"$source",$trip"service_date":"2026-12-15","bearing":90,"line":{"short_name":"$shortName","mode":"$mode","route_type":3,"color":"0066cc","text_color":"ffffff","route_id":"$routeId"}}"""
    }

    private fun answer(vararg vehicles: String) =
        Obehy.parseVehicles(200, """{"vehicles":[${vehicles.joinToString(",")}]}""".toByteArray())

    @Test fun parsePreservesRouteIdUpstreamSourceAndTripIdentity() {
        val parsed = answer(vehicleJson())
        assertEquals(200, parsed.code)
        val v = parsed.vehicles.single()
        assertEquals("jdf:route:199001", v.routeId)
        assertEquals("pid", v.upstreamSource)
        assertEquals("jdf:trip:123", v.tripId)
        assertEquals("2026-12-15", v.serviceDate)
        assertEquals(TransitProvider.OBEHY, v.provider)
        assertTrue(LiveVehicleSourcePolicy.isVerifiedLiveFix(v))
    }

    @Test fun scheduledOnlyRowWithoutAnyObservationIsRejected() {
        val parsed = answer(
            vehicleJson(
                positionAt = null,
            ).replace(""""last_seen":"2026-12-15T09:00:30+01:00",""", ""),
        )
        assertTrue(parsed.vehicles.isEmpty(), "no fix time at all => not a live vehicle")
    }

    @Test fun dedupeNamespacesByUpstreamSourceTripAndDate() {
        val a = answer(vehicleJson(id = "v1", source = "pid")) .vehicles.single()
        val b = answer(vehicleJson(id = "v1", source = "mpvnet")).vehicles.single()
        val deduped = Obehy.dedupe(listOf(a, b, a))
        assertEquals(2, deduped.size, "same vehicle id from different sub-sources stays distinct")
    }
}

class StageCSourcePolicyTests {

    private fun vehicle(
        provider: TransitProvider = TransitProvider.OBEHY,
        id: String = "v1",
        line: String = "25",
        tripId: String? = "trip-1",
        serviceDate: String? = "2026-12-15",
        positionAt: Long? = 1_000L,
        routeId: String? = "route-25",
        upstreamSource: String? = "pid",
        lat: Double = 50.08, lng: Double = 14.43,
    ) = TransitVehicle(
        provider = provider, id = id, line = line, mode = "bus", color = null, textColor = null,
        headsign = "Nádraží", location = LatLng(lat, lng), bearing = null,
        tripId = tripId, serviceDate = serviceDate, positionAt = positionAt, lastSeen = positionAt,
        state = "live", punctuality = null, delayMinutes = null,
        routeId = routeId, upstreamSource = upstreamSource,
    )

    @Test fun resolutionMatrix() {
        assertEquals(
            setOf(TransitProvider.OBEHY),
            LiveVehicleSourcePolicy.resolve(LiveVehicleSourcePref.AUTO, obehyCovers = true).sources,
        )
        val autoOutside = LiveVehicleSourcePolicy.resolve(LiveVehicleSourcePref.AUTO, obehyCovers = false)
        assertTrue(autoOutside.sources.isEmpty())
        assertTrue(autoOutside.outsideCoverage)

        val manualTransitous = LiveVehicleSourcePolicy.resolve(
            LiveVehicleSourcePref.TRANSITOUS, obehyCovers = true,
        )
        assertTrue(manualTransitous.sources.isEmpty(), "Transitous never yields live markers")
        assertTrue(manualTransitous.timetableOnly)

        val manualObehyOutside = LiveVehicleSourcePolicy.resolve(
            LiveVehicleSourcePref.OBEHY, obehyCovers = false,
        )
        assertTrue(manualObehyOutside.sources.isEmpty())
        assertTrue(manualObehyOutside.outsideCoverage)
    }

    @Test fun verifiedFixRequiresObservationTimestamp() {
        assertTrue(LiveVehicleSourcePolicy.isVerifiedLiveFix(vehicle()))
        assertFalse(
            LiveVehicleSourcePolicy.isVerifiedLiveFix(vehicle(positionAt = null)),
            "scheduled-only rows have no fix to draw",
        )
    }

    @Test fun crossFeedDuplicateMergesToNewestFix() {
        val older = vehicle(positionAt = 1_000L)
        val newer = vehicle(
            provider = TransitProvider.OBEHY, positionAt = 5_000L, lat = 50.09,
        )
        val merged = LiveVehicleSourcePolicy.merge(listOf(older, newer))
        assertEquals(1, merged.size)
        assertEquals(5_000L, merged.single().positionAt)
    }

    @Test fun sameLineNumberDifferentAgenciesNeverCollapses() {
        val agencyA = vehicle(id = "a1", tripId = "trip-a", routeId = "route-a", upstreamSource = "pid")
        val agencyB = vehicle(id = "b1", tripId = "trip-b", routeId = "route-b", upstreamSource = "idsok")
        val merged = LiveVehicleSourcePolicy.merge(listOf(agencyA, agencyB))
        assertEquals(2, merged.size)
    }

    @Test fun scheduledOnlyTripIsRejectedFromMerge() {
        val scheduled = vehicle(positionAt = null)
        // lastSeen also falls back in our helper: build one with neither timestamp.
        val bare = scheduled.copy(positionAt = null, lastSeen = null)
        assertTrue(LiveVehicleSourcePolicy.merge(listOf(bare)).isEmpty())
    }

    @Test fun midRequestSourceSwitchInvalidatesLateAnswers() {
        val gate = TransitResponseGate()
        val oldToken = gate.begin()
        gate.invalidate() // user switches vehicle source mid-request
        val late = Obehy.VehiclesAnswer(listOf(vehicle()), 200)
        assertFalse(TransitVehicleRefresh.accepts(late, gate, oldToken, active = true))
        val newToken = gate.begin()
        assertTrue(TransitVehicleRefresh.accepts(late, gate, newToken, active = true))
    }
}

class StageCVehicleRunTests {

    private fun vehicle(
        tripId: String? = "trip-1",
        serviceDate: String? = "2026-12-15",
        routeId: String? = "route-25",
        headsign: String? = "Nádraží",
        provider: TransitProvider = TransitProvider.OBEHY,
        lat: Double = 50.08, lng: Double = 14.43,
        positionAt: Long? = 10_000L,
    ) = TransitVehicle(
        provider = provider, id = "v1", line = "25", mode = "bus", color = null, textColor = null,
        headsign = headsign, location = LatLng(lat, lng), bearing = null,
        tripId = tripId, serviceDate = serviceDate, positionAt = positionAt, lastSeen = positionAt,
        state = "live", punctuality = null, delayMinutes = 3,
        routeId = routeId, upstreamSource = "pid",
    )

    private fun ride(
        tripId: String? = "trip-1",
        routeId: String? = "route-25",
        headsign: String? = "Nádraží",
        provider: TransitProvider = TransitProvider.OBEHY,
        serviceDate: String? = "2026-12-15",
        directionId: String? = "0",
    ): TransitLeg = TransitLeg(
        isWalk = false, mode = "bus", line = "25", headsign = headsign,
        fromName = "Depo", toName = headsign.orEmpty(),
    ).apply {
        this.tripId = tripId
        this.routeId = routeId
        this.provider = provider
        this.serviceDate = serviceDate
        this.directionId = directionId
    }

    private fun trip(vararg rides: TransitLeg) = TransitTrip(
        depart = 0, arrive = 0, durationSeconds = 1800.0, transfers = 0, legs = rides.toList(),
        provider = TransitProvider.OBEHY, serviceDate = "2026-12-15",
    )

    @Test fun exactRunResolvesByTripIdProviderRouteAndDate() {
        val resolved = VehicleRunPolicy.resolveVehicleRun(vehicle(), trip(ride()))
        assertTrue(resolved is VehicleRunResolution.Exact, resolved.toString())
    }

    @Test fun sameLineNumberOtherDirectionOrAgencyNeverMatchesExactTrip() {
        val opposite = ride(headsign = "Depo", directionId = "1")
        val resolved = VehicleRunPolicy.resolveVehicleRun(vehicle(), trip(opposite))
        assertTrue(resolved is VehicleRunResolution.Unavailable, resolved.toString())
    }

    @Test fun routeVariantWhenTripIdUnusableButRouteVerified() {
        val resolved = VehicleRunPolicy.resolveVehicleRun(vehicle(tripId = null), trip(ride()))
        assertTrue(resolved is VehicleRunResolution.LineVariant, resolved.toString())
    }

    @Test fun serviceDateMismatchRejectsExact() {
        val resolved = VehicleRunPolicy.resolveVehicleRun(
            vehicle(serviceDate = "2026-12-16"), trip(ride()),
        )
        assertTrue(resolved is VehicleRunResolution.Unavailable, resolved.toString())
    }

    @Test fun lineNameAloneNeverResolves() {
        val otherRoute = ride(routeId = "route-other", tripId = "trip-9")
        val noRouteVehicle = vehicle(tripId = null, routeId = null)
        val resolved = VehicleRunPolicy.resolveVehicleRun(noRouteVehicle, trip(otherRoute))
        assertTrue(resolved is VehicleRunResolution.Unavailable, resolved.toString())
    }

    @Test fun progressTrustRequiresFreshFixOnPath() {
        val path = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.1), LatLng(50.0, 14.2))
        val fresh = VehicleRunProgressPolicy.progress(
            path, vehicle(lat = 50.0, lng = 14.1, positionAt = 10_000L), nowMillis = 20_000L,
        )!!
        assertTrue(fresh.trustworthy)
        assertTrue(fresh.fraction in 0.4f..0.6f, fresh.toString())

        val stale = VehicleRunProgressPolicy.progress(
            path, vehicle(lat = 50.0, lng = 14.1, positionAt = 10_000L),
            nowMillis = 10_000L + ObehyVehicleStore.freshMs + 1,
        )!!
        assertFalse(stale.trustworthy, "repeated coordinates with an old fix never become fresh")

        val offPath = VehicleRunProgressPolicy.progress(
            path, vehicle(lat = 50.1, lng = 14.1, positionAt = 10_000L), nowMillis = 20_000L,
        )!!
        assertFalse(offPath.trustworthy, "fix far from the run path is not trustworthy progress")
    }

    @Test fun contextPreservesProviderRouteAndSource() {
        val ctx = VehicleRunContext.of(vehicle())
        assertEquals(TransitProvider.OBEHY, ctx.provider)
        assertEquals("pid", ctx.upstreamSource)
        assertEquals("route-25", ctx.routeId)
        assertEquals(3, ctx.delayMinutes)
    }
}

class StageCCadenceTests {

    private fun vehicle(id: String, positionAt: Long) = TransitVehicle(
        provider = TransitProvider.OBEHY, id = id, line = "25", mode = "bus", color = null,
        textColor = null, headsign = null, location = LatLng(50.08, 14.43), bearing = null,
        tripId = "t", serviceDate = "2026-12-15", positionAt = positionAt, lastSeen = positionAt,
        state = "live", punctuality = null, delayMinutes = null,
    )

    @Test fun cadenceConstantsMatchC2Targets() {
        assertEquals(12_000L, TransitVehicleRefresh.intervalMs)
        assertEquals(12_000L, ObehyVehicleStore.revalidationMs)
        assertEquals(10_000L, ObehyVehicleStore.priorityRevalidationMs)
        assertEquals(30_000L, ObehyVehicleStore.idleRevalidationMs)
    }

    @Test fun dueThresholdsPriorityIdleAndBase() {
        val store = ObehyVehicleStore()
        val cell = Obehy.cellFor(50.08, 14.43, 0.25)!!
        val t0 = 1_000_000L
        store.put(cell.key, listOf(vehicle("v", t0)), t0)

        // Base 12s: not due at +11s, due after.
        assertTrue(store.due(listOf(cell.key), t0 + 11_000).isEmpty())
        assertEquals(listOf(cell.key), store.due(listOf(cell.key), t0 + 12_001))
        // Priority 10s: due earlier than base.
        assertTrue(store.due(listOf(cell.key), t0 + 10_500, priorityKey = cell.key).isNotEmpty())
        assertTrue(store.due(listOf(cell.key), t0 + 10_500).isEmpty())
        // Idle 30s: not due at +29s even though base+priority passed.
        assertTrue(store.due(listOf(cell.key), t0 + 29_000, idle = true).isEmpty())
        assertTrue(store.due(listOf(cell.key), t0 + 30_001, idle = true).isNotEmpty())
    }

    @Test fun repeatedCoordinatesWithOldFixStayStaleDespiteFreshFetch() {
        val store = ObehyVehicleStore()
        val cell = Obehy.cellFor(50.08, 14.43, 0.25)!!
        val t0 = 1_000_000L
        store.put(cell.key, listOf(vehicle("v", t0)), t0)
        // Re-fetch at +80 s returns the same coordinates with the same old position_at.
        store.put(cell.key, listOf(vehicle("v", t0)), t0 + 80_000)
        val at100s = store.snapshot(t0 + 100_000)
        assertEquals(1, at100s.size)
        assertFalse(at100s.single().isLive, "fix age (100s) controls freshness, not fetch time")
        assertTrue(at100s.single().stale)
    }

    @Test fun freshFixStaysLiveAcrossRefetch() {
        val store = ObehyVehicleStore()
        val cell = Obehy.cellFor(50.08, 14.43, 0.25)!!
        val t0 = 1_000_000L
        store.put(cell.key, listOf(vehicle("v", t0)), t0)
        store.put(cell.key, listOf(vehicle("v", t0 + 12_000)), t0 + 12_000)
        val snap = store.snapshot(t0 + 20_000)
        assertTrue(snap.single().isLive)
    }
}

class StageCVehicleLineFilterTests {

    private fun vehicle(
        id: String = "v1",
        provider: TransitProvider = TransitProvider.OBEHY,
        routeId: String? = "jdf:route:199001",
        line: String = "25",
        headsign: String? = "Nádraží",
    ) = TransitVehicle(
        provider = provider, id = id, line = line, mode = "bus", color = null, textColor = null,
        headsign = headsign, location = LatLng(50.08, 14.43), bearing = null,
        tripId = "trip-$id", serviceDate = "2026-12-15", positionAt = 5_000L, lastSeen = 5_000L,
        state = "live", punctuality = null, delayMinutes = null,
        routeId = routeId, upstreamSource = "pid",
    )

    private val filter = VehicleLineFilter(
        provider = TransitProvider.OBEHY,
        routeId = "jdf:route:199001",
        line = "25",
        headsign = "Nádraží",
    )

    @Test fun verifiedRouteMatchingIncludingOtherRunsOfSameLine() {
        val sameRouteOtherRun = vehicle(id = "v2")
        val otherRouteSameNumber = vehicle(id = "v3", routeId = "jdf:route:777")
        val otherAgencySameNumber = vehicle(
            id = "v4", provider = TransitProvider.TRANSITOUS, routeId = "jdf:route:199001",
        )
        val oppositeDirection = vehicle(id = "v5", headsign = "Depo")
        val kept = VehicleLineFilterPolicy.filter(
            listOf(sameRouteOtherRun, otherRouteSameNumber, otherAgencySameNumber, oppositeDirection),
            filter,
        )
        assertEquals(listOf("v2"), kept.map { it.id })
    }

    @Test fun ambiguousRouteIdsFallBackToLineWithinProviderOnly() {
        val noRouteFilter = VehicleLineFilter(
            provider = TransitProvider.OBEHY, routeId = null, line = "25",
        )
        val obehy25 = vehicle(id = "a")
        val transitous25 = vehicle(id = "b", provider = TransitProvider.TRANSITOUS, routeId = null)
        val kept = VehicleLineFilterPolicy.filter(listOf(obehy25, transitous25), noRouteFilter)
        assertEquals(listOf("a"), kept.map { it.id })
    }

    @Test fun statusDistinguishesVisibleAreaFromAnywhere() {
        assertEquals(VehicleLineFilterStatus.SHOWING, VehicleLineFilterPolicy.status(2, 2))
        assertEquals(VehicleLineFilterStatus.NONE_IN_VISIBLE_AREA, VehicleLineFilterPolicy.status(0, 3))
        assertEquals(VehicleLineFilterStatus.NONE_REPORTED, VehicleLineFilterPolicy.status(0, 0))
    }

    @Test fun snapshotRoundTripsPriorStateForRestoration() {
        val snapshot = VehicleLineFilterSnapshot(
            filter = filter,
            enabledLayers = setOf(TransitMapLayer.LINES),
            editTarget = TransitMapLayer.LINES,
            panelOpen = true,
            linesModes = setOf(TransitFilterMode.BUS),
            vehicleModes = setOf(TransitFilterMode.TRAM),
            stopModes = TransitFilterMode.entries.toSet(),
            camera = VehicleLineCamera(50.08, 14.43, 12.0),
        )
        assertEquals(setOf(TransitMapLayer.LINES), snapshot.enabledLayers)
        assertEquals(setOf(TransitFilterMode.BUS), snapshot.linesModes)
        assertEquals(setOf(TransitFilterMode.TRAM), snapshot.vehicleModes)
        assertEquals(TransitFilterMode.entries.toSet(), snapshot.stopModes)
        assertEquals(12.0, snapshot.camera?.zoom)
    }
}
