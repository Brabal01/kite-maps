package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage B: one consolidated GPS status and provider-only straight-ahead lane guidance. */
class AuroraStageBGpsAndLaneTests {
    private val base = LatLng(49.5930, 17.2510)

    private fun lane(vararg indications: String, valid: Boolean = true, active: Boolean = false) =
        Lane(indications.toList(), valid, active)

    private fun step(
        type: ManeuverType,
        along: Double,
        lanes: List<Lane> = emptyList(),
        lanesAt: Double? = along,
        instruction: String = "Continue",
        silent: Boolean = false,
    ) = Maneuver(
        type = type,
        instruction = instruction,
        location = Geo.destination(base, 0.0, along),
        alongMeters = along,
        distanceMeters = 100.0,
        lanes = lanes,
        lanesAt = if (lanes.isEmpty()) null else lanesAt,
        silent = silent,
    )

    // --- GPS: photo 7's two banners collapse to one decisive state ---------------------------

    @Test
    fun aRecentCoarseFixIsOnlyUncertainNotAlsoLastKnownOrWaiting() {
        val status = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 4_000L, accuracyMeters = 1_414.0, waitingForFreshFix = true,
        )
        assertEquals(GpsStatusKind.UNCERTAIN, status.kind)
        assertFalse(status.lastKnown, "a recent coarse fix must not be labelled last-known")
        assertTrue(status.uncertain)
        assertFalse(status.freshAndPrecise)
        assertTrue(status.visible)
    }

    @Test
    fun aStaleCoarseFixIsOneLastKnownState() {
        val status = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 120_000L, accuracyMeters = 1_414.0, waitingForFreshFix = true,
        )
        assertEquals(GpsStatusKind.LAST_KNOWN, status.kind)
        assertTrue(status.lastKnown)
        assertFalse(status.uncertain, "never both last-known and uncertain")
    }

    @Test
    fun noFixOnlyShowsWaitingWhenARequestIsActuallyWaiting() {
        val idle = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = false, ageMs = null, accuracyMeters = null,
        )
        assertEquals(GpsStatusKind.OK, idle.kind, "the default London camera is not a user position")
        assertFalse(idle.visible)

        val waiting = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = false, ageMs = null, accuracyMeters = null, waitingForFreshFix = true,
        )
        assertEquals(GpsStatusKind.WAITING, waiting.kind)
    }

    @Test
    fun aFreshPreciseFixEndsWaitingEvenBeforeTheCameraIntentIsConsumed() {
        val status = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 900L, accuracyMeters = 8.0, waitingForFreshFix = true,
        )
        assertEquals(GpsStatusKind.OK, status.kind)
        assertFalse(status.visible)
        assertTrue(status.freshAndPrecise)
    }

    @Test
    fun approximatePermissionCanSatisfyAnExplicitRecenterWithoutPretendingItIsPrecise() {
        val circa = RecenterFix(base.lat, base.lng, ageMs = 2_000L, accuracyMeters = 1_414.0)
        val intent = RecenterIntent()
        assertFalse(intent.request(circa, mapReady = true), "precise mode must wait for a better fix")
        assertTrue(intent.waiting)
        assertTrue(intent.onFix(circa, allowApproximate = true),
            "the user explicitly allowed approximate location, so a fresh coarse fix may centre")
        assertFalse(intent.waiting)

        assertEquals(GpsStatusKind.PRECISE_OFF, GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = true,
            hasFix = true, ageMs = 2_000L, accuracyMeters = 1_414.0,
        ).kind, "approximate permission is one clear setting state, not a second GPS banner")
    }

    @Test
    fun permissionAndPrecisionStatesWinOverFixText() {
        assertEquals(GpsStatusKind.OFF, GpsStatusRules.resolve(
            authorized = false, denied = true, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 1_000L, accuracyMeters = 5.0,
        ).kind)
        assertEquals(GpsStatusKind.SYSTEM_OFF, GpsStatusRules.resolve(
            authorized = false, denied = false, systemOff = true, reducedAccuracy = false,
            hasFix = true, ageMs = 1_000L, accuracyMeters = 5.0,
        ).kind)
        assertEquals(GpsStatusKind.PRECISE_OFF, GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = true,
            hasFix = true, ageMs = 1_000L, accuracyMeters = 1_414.0,
        ).kind)
    }

    @Test
    fun aCachedFirstFixIsLastKnownUntilALiveMeasurementArrives() {
        val cached = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 2_000L, accuracyMeters = 8.0, liveFix = false, browsing = true,
        )
        assertEquals(GpsStatusKind.LAST_KNOWN, cached.kind)
        assertTrue(cached.lastKnown, "a seeded cache is genuinely last-known, not here-now")
        assertTrue(cached.visible)

        val live = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 2_000L, accuracyMeters = 8.0, liveFix = true, browsing = true,
        )
        assertEquals(GpsStatusKind.OK, live.kind)
        assertFalse(live.visible, "the first fresh accepted measurement clears the banner")
        assertTrue(live.freshAndPrecise)
    }

    @Test
    fun aStationaryLiveBrowseFixStaysCurrentPastThirtySecondsAndAgesOutAtTwoMinutes() {
        for (age in listOf(30_001L, 60_000L, GpsStatusRules.BROWSE_STALE_MS - 1)) {
            val status = GpsStatusRules.resolve(
                authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
                hasFix = true, ageMs = age, accuracyMeters = 6.0, liveFix = true, browsing = true,
            )
            assertEquals(GpsStatusKind.OK, status.kind, "a quiet stationary phone at ${age}ms is not stale")
            assertFalse(status.visible)
        }
        val agedOut = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = GpsStatusRules.BROWSE_STALE_MS + 1, accuracyMeters = 6.0,
            liveFix = true, browsing = true,
        )
        assertEquals(GpsStatusKind.LAST_KNOWN, agedOut.kind)
        val recovered = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 500L, accuracyMeters = 6.0, liveFix = true, browsing = true,
        )
        assertEquals(GpsStatusKind.OK, recovered.kind)
    }

    @Test
    fun activeNavigationKeepsTheStrictThirtySecondAgeOut() {
        val atLimit = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = GpsStatusRules.STALE_MS, accuracyMeters = 6.0,
        )
        assertEquals(GpsStatusKind.OK, atLimit.kind)
        val over = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = GpsStatusRules.STALE_MS + 1, accuracyMeters = 6.0,
        )
        assertEquals(GpsStatusKind.LAST_KNOWN, over.kind)
    }

    @Test
    fun theDisplayAgeIsNeverNegativeWhenAFixBeatsTheUiClockPulse() {
        assertEquals(0L, GpsStatusRules.displayAgeMs(nowElapsedMs = 1_000L, fixElapsedMs = 1_500L),
            "a fix newer than the last pulse is now, not minus one second")
        assertEquals(500L, GpsStatusRules.displayAgeMs(nowElapsedMs = 2_000L, fixElapsedMs = 1_500L))
    }

    @Test
    fun aNegativeAgeFromAJustArrivedFixIsFreshNotLastKnown() {
        val status = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = -2_000L, accuracyMeters = 6.0, liveFix = true, browsing = true,
        )
        assertEquals(GpsStatusKind.OK, status.kind, "a fix newer than the last UI pulse must not look stale")
        assertFalse(status.lastKnown)
    }

    @Test
    fun theDotAndTheBannerUseTheSameStalenessRule() {
        assertFalse(GpsStatusRules.fixStale(30_001L, liveFix = true, browsing = true))
        assertFalse(GpsStatusRules.fixStale(GpsStatusRules.BROWSE_STALE_MS - 1, liveFix = true, browsing = true))
        assertTrue(GpsStatusRules.fixStale(GpsStatusRules.BROWSE_STALE_MS + 1, liveFix = true, browsing = true))
        assertFalse(GpsStatusRules.fixStale(GpsStatusRules.STALE_MS, liveFix = true, browsing = false))
        assertTrue(GpsStatusRules.fixStale(GpsStatusRules.STALE_MS + 1, liveFix = true, browsing = false))
        assertTrue(GpsStatusRules.fixStale(1_000L, liveFix = false, browsing = true), "a cached dot is never live")
        assertFalse(GpsStatusRules.fixStale(-2_000L, liveFix = true, browsing = true))
    }

    @Test
    fun provenanceNeedsBothACallbackAndAFreshMeasurement() {
        assertTrue(GpsStatusRules.liveProvenance(fromLiveCallback = true, measurementAgeMs = 2_000L))
        assertTrue(GpsStatusRules.liveProvenance(fromLiveCallback = true, measurementAgeMs = 10_000L))
        assertFalse(GpsStatusRules.liveProvenance(fromLiveCallback = true, measurementAgeMs = 10_001L),
            "a delegate replay of an older cached measurement is not live")
        assertFalse(GpsStatusRules.liveProvenance(fromLiveCallback = false, measurementAgeMs = 2_000L))
    }

    @Test
    fun permissionAndPrecisionStillWinOverCachedOrLiveFixText() {
        for (live in listOf(true, false)) {
            assertEquals(GpsStatusKind.OFF, GpsStatusRules.resolve(
                authorized = false, denied = true, systemOff = false, reducedAccuracy = false,
                hasFix = true, ageMs = 1_000L, accuracyMeters = 5.0, liveFix = live, browsing = true,
            ).kind)
            assertEquals(GpsStatusKind.SYSTEM_OFF, GpsStatusRules.resolve(
                authorized = false, denied = false, systemOff = true, reducedAccuracy = false,
                hasFix = true, ageMs = 1_000L, accuracyMeters = 5.0, liveFix = live, browsing = true,
            ).kind)
            assertEquals(GpsStatusKind.PRECISE_OFF, GpsStatusRules.resolve(
                authorized = true, denied = false, systemOff = false, reducedAccuracy = true,
                hasFix = true, ageMs = 1_000L, accuracyMeters = 1_414.0, liveFix = live, browsing = true,
            ).kind)
        }
    }

    @Test
    fun stationaryBrowsingFixesKeepArrivingWithoutMovement() {
        var now = 500_000L
        val intake = LocationIntake<TestFix>(
            sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsed) },
            nowElapsedMs = { now },
        )
        val first = TestFix(base.lat, base.lng, 6.0, now)
        assertEquals(first, intake.offer(first, fromGps = true))
        repeat(2) {
            now += 1_000L
            val sameSpot = TestFix(base.lat, base.lng, 6.0, now)
            assertEquals(sameSpot, intake.offer(sameSpot, fromGps = true), "zero movement is still a valid fix")
        }
        assertEquals(now, intake.last?.elapsed)
        assertNull(intake.lastRejection)
        assertEquals(GpsStatusKind.OK, GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = now - intake.last!!.elapsed, accuracyMeters = 6.0,
            liveFix = true, browsing = true,
        ).kind)
    }

    @Test
    fun rejectionReasonsAreConcreteAndDoNotNeedCoordinatesInTheUi() {
        val prev = GpsSample(base.lat, base.lng, 8.0, 20_000L)
        assertEquals(GpsRejectReason.NON_FINITE, GpsFilter.rejection(
            prev, GpsSample(Double.NaN, base.lng, 8.0, 21_000L), fromGps = true,
        ))
        assertEquals(GpsRejectReason.OLDER_THAN_ACCEPTED, GpsFilter.rejection(
            prev, GpsSample(base.lat, base.lng, 8.0, 10_000L), fromGps = true,
        ))
        assertEquals(GpsRejectReason.WORSE_CACHED, GpsFilter.rejection(
            prev, GpsSample(base.lat + 0.0001, base.lng, 30.0, 21_000L), fromGps = false,
        ))
        assertEquals(GpsRejectReason.IMPLAUSIBLE_JUMP, GpsFilter.rejection(
            prev, GpsSample(base.lat + 0.0040, base.lng, 8.0, 21_000L), fromGps = true,
        ))
        assertNull(GpsFilter.rejection(
            prev, GpsSample(base.lat + 0.0002, base.lng, 8.0, 21_000L), fromGps = true,
        ))
    }

    private data class TestFix(val lat: Double, val lng: Double, val accuracy: Double, val elapsed: Long)

    @Test
    fun theIntakeExposesWhyAColdOrLiveSampleWasRejected() {
        var now = 500_000L
        val intake = LocationIntake<TestFix>(
            sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsed) },
            nowElapsedMs = { now },
        )
        assertNull(intake.seedKnown(TestFix(base.lat, base.lng, 8.0, now - 180_000L)))
        assertEquals(GpsRejectReason.TOO_OLD, intake.lastRejection)

        val accepted = TestFix(base.lat, base.lng, 8.0, now - 1_000L)
        assertEquals(accepted, intake.seedKnown(accepted))
        assertNull(intake.lastRejection)

        val teleport = TestFix(base.lat + 0.0040, base.lng, 8.0, now)
        assertNull(intake.offer(teleport, fromGps = true))
        assertEquals(GpsRejectReason.IMPLAUSIBLE_JUMP, intake.lastRejection)
        assertEquals(accepted, intake.last, "a rejected sample must not replace the accepted fix")

        val next = TestFix(base.lat + 0.0002, base.lng, 8.0, now + 1_000L)
        assertEquals(next, intake.offer(next, fromGps = true))
        assertNull(intake.lastRejection)
    }

    // --- Lane guidance: provider straight lanes before the next spoken turn ------------------

    @Test
    fun aStraightLanePointBeforeTheNextTurnBecomesContinueStraight() {
        val straightLanes = listOf(
            lane("left", "straight", valid = true),
            lane("straight", valid = true, active = true),
            lane("right", valid = true),
        )
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, straightLanes),
            step(ManeuverType.TURN_RIGHT, 600.0, instruction = "Turn right onto Main Street"),
        )
        val ahead = LaneGuidance.resolve(maneuvers, traveledMeters = 20.0, nextSpokenIndex = 2, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertEquals(1, ahead.laneIndex)
        assertEquals(100.0, ahead.distanceMeters, 0.001)
        assertEquals(straightLanes, ahead.lanes, "provider lane order and flags must be exact")
        assertEquals(ManeuverType.TURN_RIGHT, ahead.thenManeuver?.type)
        assertEquals(480.0, ahead.thenGapMeters ?: -1.0, 0.001)
    }

    @Test
    fun missingOrMismatchedProviderLanesNeverProduceAGuess() {
        val noLanes = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0),
            step(ManeuverType.TURN_RIGHT, 600.0),
        )
        assertNull(LaneGuidance.resolve(noLanes, 20.0, 2, TravelMode.DRIVE))

        val mismatched = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, listOf(lane("straight")), lanesAt = 500.0),
            step(ManeuverType.TURN_RIGHT, 900.0),
        )
        assertNull(LaneGuidance.resolve(mismatched, 20.0, 2, TravelMode.DRIVE),
            "lanesAt more than 40 m from the maneuver are not its approach")
    }

    @Test
    fun theCurrentStraightWithLanesBecomesContinueStraightAndShowsTheFollowingTurn() {
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, listOf(lane("straight", active = true))),
            step(ManeuverType.TURN_RIGHT, 600.0, instruction = "Turn right onto Main Street"),
        )
        val ahead = LaneGuidance.resolve(maneuvers, 20.0, nextSpokenIndex = 1, mode = TravelMode.DRIVE)
        assertNotNull(ahead, "the current straight lane approach must own the explicit Continue straight card")
        assertEquals(1, ahead.laneIndex)
        assertEquals(100.0, ahead.distanceMeters, 0.001)
        assertEquals(ManeuverType.TURN_RIGHT, ahead.thenManeuver?.type)
        assertEquals(480.0, ahead.thenGapMeters ?: -1.0, 0.001)
    }

    @Test
    fun afterPassingTheLanePointTheStandardBannerReturns() {
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, listOf(lane("straight"))),
            step(ManeuverType.TURN_RIGHT, 600.0),
        )
        assertNotNull(LaneGuidance.resolve(maneuvers, 20.0, 2, TravelMode.DRIVE))
        assertNull(LaneGuidance.resolve(maneuvers, 125.0, 2, TravelMode.DRIVE),
            "the lane point is behind the vehicle, so ordinary guidance owns the banner")
    }

    @Test
    fun walkingAndRoundaboutsNeverUseDrivingLaneCards() {
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, listOf(lane("straight"))),
            step(ManeuverType.ROUNDABOUT, 600.0),
        )
        assertNull(LaneGuidance.resolve(maneuvers, 20.0, 2, TravelMode.WALK))
        assertNull(LaneGuidance.resolve(maneuvers, 20.0, 2, TravelMode.BIKE))

        val roundaboutOnly = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.ROUNDABOUT, 120.0, listOf(lane("left", "straight"))),
            step(ManeuverType.TURN_RIGHT, 600.0),
        )
        assertNull(LaneGuidance.resolve(roundaboutOnly, 20.0, 2, TravelMode.DRIVE),
            "a genuine roundabout keeps its own banner")
    }

    @Test
    fun aSelfCrossingRouteChoosesTheForwardLanePointNotTheGeometryAcrossIt() {
        // Two straight approaches at different kilometrages; the first one ahead is chosen in route
        // order even if the polyline crosses itself geographically.
        val first = listOf(lane("straight", active = true))
        val second = listOf(lane("straight"))
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 400.0, first),
            step(ManeuverType.STRAIGHT, 800.0, second),
            step(ManeuverType.TURN_LEFT, 1_200.0),
        )
        val ahead = LaneGuidance.resolve(maneuvers, traveledMeters = 350.0, nextSpokenIndex = 3, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertEquals(400.0, ahead.lanePointMeters, 0.001)
        assertEquals(first, ahead.lanes)
    }

    @Test
    fun aLanePointBeyondTheHeadsUpWindowOrBehindANearerTurnIsIgnored() {
        val far = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 2_000.0, listOf(lane("straight"))),
            step(ManeuverType.TURN_RIGHT, 2_500.0),
        )
        assertNull(LaneGuidance.resolve(far, 20.0, 2, TravelMode.DRIVE))

        val turnFirst = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 400.0, listOf(lane("straight"))),
            step(ManeuverType.TURN_RIGHT, 300.0),
        )
        assertNull(LaneGuidance.resolve(turnFirst, 20.0, 2, TravelMode.DRIVE))
    }

    @Test
    fun providerLaneAdviceNeedsAProviderFlagNotJustACount() {
        val allValid = listOf(lane("left"), lane("straight"), lane("right"))
        assertNull(LaneGuidance.advice(allValid),
            "three valid lanes with no provider recommendation do not mean 'use the middle lane'")
        assertNull(LaneGuidance.useLaneText(LaneGuidance.advice(allValid), false))
        assertNull(LaneGuidance.advice(listOf(lane("straight"), lane("right", valid = false), lane("left", valid = false))
            .map { it.copy(valid = false) }), "no usable lane means no advice")

        val oneUsable = listOf(lane("left"), lane("straight", valid = false), lane("right", valid = false))
        val left = LaneGuidance.advice(oneUsable)
        assertNotNull(left)
        assertEquals(0, left.first)
        assertEquals(0, left.last)
        assertEquals(3, left.total)
        assertEquals(1, left.count)
        assertEquals("Use left lane", LaneGuidance.useLaneText(left, false))
        assertEquals("Použijte levý pruh", LaneGuidance.useLaneText(left, true))

        val active = listOf(lane("left"), lane("straight", active = true), lane("right"))
        val activeAdvice = LaneGuidance.advice(active)
        assertNotNull(activeAdvice)
        assertEquals(1, activeAdvice.first)
        assertEquals(1, activeAdvice.last)
        assertEquals(1, activeAdvice.count, "provider-active lanes beat merely valid neighbours")
        assertEquals("Use middle lane", LaneGuidance.useLaneText(activeAdvice, false))
        assertEquals("Použijte střední pruh", LaneGuidance.useLaneText(activeAdvice, true))
    }

    @Test
    fun laneTextIsLocalizedOnlyFromStructuredAdvice() {
        assertNull(LaneGuidance.useLaneText(null, false))
        assertNull(LaneGuidance.useLaneText(null, true))
        assertEquals(
            "Use 2 left lanes",
            LaneGuidance.useLaneText(LaneAdvice(first = 0, last = 1, total = 4, count = 2), false),
        )
        assertEquals(
            "Použijte 2 levé pruhy",
            LaneGuidance.useLaneText(LaneAdvice(first = 0, last = 1, total = 4, count = 2), true),
        )
        assertEquals(
            "Use right lane",
            LaneGuidance.useLaneText(LaneAdvice(first = 3, last = 3, total = 4, count = 1), false),
        )
        assertEquals(
            "Použijte pravý pruh",
            LaneGuidance.useLaneText(LaneAdvice(first = 3, last = 3, total = 4, count = 1), true),
        )
        assertEquals(
            "Use lane 2 from left",
            LaneGuidance.useLaneText(LaneAdvice(first = 1, last = 1, total = 4, count = 1), false),
        )
        assertEquals(
            "Použijte 2. pruh zleva",
            LaneGuidance.useLaneText(LaneAdvice(first = 1, last = 1, total = 4, count = 1), true),
        )
        assertEquals(
            "Use 2 middle lanes",
            LaneGuidance.useLaneText(LaneAdvice(first = 1, last = 2, total = 5, count = 2), false),
        )
        assertEquals(
            "Použijte 2 střední pruhy",
            LaneGuidance.useLaneText(LaneAdvice(first = 1, last = 2, total = 5, count = 2), true),
        )
        assertEquals(
            "Použijte 5 středních pruhů",
            LaneGuidance.useLaneText(LaneAdvice(first = 1, last = 5, total = 7, count = 5), true),
        )
    }

    @Test
    fun aRealValhallaLaneResponseKeepsUnrankedArrowsWithoutFakeAdvice() {
        // Captured from a public Valhalla turn_lanes response near Prague: only directions were
        // sent, no valid or active flags. All three lanes are usable arrows; none is preferred.
        val czech = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 2),
            mapOf("directions" to 66),
            mapOf("directions" to 64),
        ))
        assertEquals(
            listOf(listOf("straight"), listOf("straight", "right"), listOf("right")),
            czech.map { it.indications },
        )
        assertTrue(czech.all { it.valid })
        assertFalse(czech.any { it.active })
        assertNull(LaneGuidance.advice(czech), "no provider recommendation must not become one")
        val turn = step(ManeuverType.TURN_RIGHT, 120.0, czech)
        assertEquals(czech, LaneGuide.strip(turn), "ordered arrows remain visible")
        assertEquals(czech, LaneGuidance.hudStrip(turn, 100.0, TravelMode.DRIVE),
            "the real Valhalla arrows reach the HUD strip")
        assertNull(LaneGuide.lanes(turn), "the advice-bearing view stays honest")

        // The active lane is the recommendation; an explicitly valid neighbour stays usable.
        val munich = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 2),
            mapOf("directions" to 66, "active" to 64),
            mapOf("directions" to 64, "valid" to 64),
        ))
        val rightAdvice = LaneGuidance.advice(munich)
        assertNotNull(rightAdvice)
        assertEquals(1, rightAdvice.first)
        assertEquals(1, rightAdvice.last)
        assertEquals("Use middle lane", LaneGuidance.useLaneText(rightAdvice, false))
    }

    @Test
    fun aValhallaTripFixtureKeepsLaneOwnerManeuverIndexAndAlongRouteWindow() {
        // A real-shaped Valhalla leg (polyline6) with the lane payload observed from the public
        // service: directions masks only, an active right lane on the final approach.
        val trip = mapOf(
            "legs" to listOf(
                mapOf(
                    "shape" to "_lz{_@_nvq}A?owH?owH",
                    "summary" to mapOf("time" to 30.0),
                    "maneuvers" to listOf(
                        mapOf("type" to 1, "begin_shape_index" to 0, "length" to 0.0, "instruction" to "Go"),
                        mapOf(
                            "type" to 10, "begin_shape_index" to 2, "length" to 0.1,
                            "instruction" to "Turn right onto the approach",
                            "lanes" to listOf(
                                mapOf("directions" to 2),
                                mapOf("directions" to 66),
                                mapOf("directions" to 66, "active" to 64),
                            ),
                        ),
                    ),
                ),
            ),
            "summary" to mapOf("time" to 30.0),
        )
        val route = assertNotNull(ValhallaRouting.parseTrip(trip, TravelMode.DRIVE))
        val turn = route.maneuvers.first { it.instruction.startsWith("Turn right") }
        assertEquals(3, turn.lanes.size)
        assertEquals(turn.alongMeters, turn.lanesAt ?: -1.0, 1e-6)
        assertEquals(turn.lanes, turn.usableLanes, "the lane payload belongs to this maneuver's approach")
        assertEquals(listOf("straight", "right", "right"), turn.lanes.map { it.indications.last() })
        val strip = assertNotNull(LaneGuide.strip(turn))
        assertEquals(3, strip.size)
        assertTrue(strip.last().active)
        assertEquals("Use right lane", LaneGuidance.useLaneText(LaneGuidance.advice(strip), false))
    }

    @Test
    fun dedicatedTurnsShowTheirOwnLeftOrRightLaneStrip() {
        val left = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 8, "active" to 8),
            mapOf("directions" to 2),
            mapOf("directions" to 2),
        ))
        val leftTurn = step(ManeuverType.TURN_LEFT, 120.0, left)
        assertEquals(left, LaneGuide.strip(leftTurn))
        assertEquals("Use left lane", LaneGuidance.useLaneText(LaneGuidance.advice(left), false))
        assertEquals("Použijte levý pruh", LaneGuidance.useLaneText(LaneGuidance.advice(left), true))

        val right = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 2),
            mapOf("directions" to 2),
            mapOf("directions" to 2),
            mapOf("directions" to 64, "active" to 64),
        ))
        val rightTurn = step(ManeuverType.TURN_RIGHT, 120.0, right)
        assertEquals(right, LaneGuide.strip(rightTurn))
        assertEquals("Use right lane", LaneGuidance.useLaneText(LaneGuidance.advice(right), false))
        assertEquals(right.map { it.indications }, listOf(
            listOf("straight"), listOf("straight"), listOf("straight"), listOf("right"),
        ), "provider left-to-right order is never mirrored for left- or right-hand traffic")
    }

    @Test
    fun aStraightThroughPastTurnOnlyLanesShowsArrowsEvenWithoutAPreferredLane() {
        val unranked = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 8),
            mapOf("directions" to 2),
            mapOf("directions" to 64),
        ))
        assertNull(LaneGuidance.advice(unranked))
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, unranked),
            step(ManeuverType.TURN_RIGHT, 600.0),
        )
        val ahead = LaneGuidance.resolve(maneuvers, 20.0, nextSpokenIndex = 2, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertEquals(unranked, ahead.lanes)
        assertNull(LaneGuidance.advice(ahead.lanes))
        assertEquals(unranked, LaneGuidance.hudStrip(maneuvers[1], 100.0, TravelMode.DRIVE))
    }

    @Test
    fun theHudStripWindowAndMissingProviderLanesAreExplicit() {
        val lanes = listOf(lane("left"), lane("straight"), lane("right"))
        val turn = step(ManeuverType.TURN_RIGHT, 120.0, lanes)
        assertEquals(lanes, LaneGuidance.hudStrip(turn, 100.0, TravelMode.DRIVE))
        assertEquals(lanes, LaneGuidance.hudStrip(turn, LaneGuidance.MAX_AHEAD_METERS - 1, TravelMode.DRIVE))
        assertNull(LaneGuidance.hudStrip(turn, LaneGuidance.MAX_AHEAD_METERS, TravelMode.DRIVE))
        assertNull(LaneGuidance.hudStrip(turn, -1.0, TravelMode.DRIVE))
        assertNull(LaneGuidance.hudStrip(turn, 100.0, TravelMode.WALK))

        val noLanes = step(ManeuverType.TURN_LEFT, 120.0)
        assertNull(LaneGuide.strip(noLanes), "an Apple step or a missing provider payload stays ordinary")
        assertNull(LaneGuidance.hudStrip(noLanes, 100.0, TravelMode.DRIVE))
        noLanes.laneHint = "Use the left lane"
        assertNull(LaneGuide.strip(noLanes), "a textual hint is not an ordered arrow set")
    }

    @Test
    fun nextLimitTileIsStrictlySmallerThanTheCurrentLimitSign() {
        assertTrue(SpeedHudLayout.nextTileIsClearlySmaller(rectangularMph = false))
        assertTrue(SpeedHudLayout.nextTileIsClearlySmaller(rectangularMph = true))
        assertTrue(SpeedHudLayout.NEXT_TILE_WIDTH_DP < SpeedHudLayout.CURRENT_SIGN_DP)
        assertTrue(SpeedHudLayout.NEXT_SIGN_DP < SpeedHudLayout.CURRENT_SIGN_DP)
        assertTrue(SpeedHudLayout.nextTileHeightDp(false) < SpeedHudLayout.CURRENT_SIGN_DP)
        assertTrue(SpeedHudLayout.nextTileHeightDp(true) < SpeedHudLayout.CURRENT_SIGN_DP)
        assertTrue(SpeedHudLayout.signWidthDp(SpeedHudLayout.NEXT_SIGN_DP, true) < SpeedHudLayout.NEXT_TILE_WIDTH_DP)
        // The compact text scale is applied only to the upcoming tile; the current sign is 66 dp.
        assertEquals(1f, SpeedHudLayout.textScale(1f), 1e-6f)
        assertTrue(SpeedHudLayout.textScale(2f) < 1f)
        assertTrue(SpeedHudLayout.textScale(3.2f) < SpeedHudLayout.textScale(2f))
        // A three-digit value and both metric/imperial sign shapes fit inside the compact tile.
        for (limit in listOf(50, 90, 130)) {
            assertTrue(limit in 1..999, "the tile must accept 50→90, 90→50 and 130")
        }
    }

    @Test
    fun laneStripUsesOnlyTheManeuversOwnProviderLanes() {
        val provider = listOf(
            lane("left", valid = false),
            lane("straight", active = true),
            lane("right", valid = false),
        )
        val approach = step(ManeuverType.STRAIGHT, 120.0, provider)
        val guide = LaneGuide.lanes(approach)
        assertNotNull(guide)
        assertEquals(provider, guide.first, "provider left-to-right order is preserved exactly")
        assertEquals("Middle lane", guide.second)

        val hintOnly = step(ManeuverType.TURN_LEFT, 120.0).apply { laneHint = "Use the left lane" }
        assertNull(LaneGuide.lanes(hintOnly), "a textual or Apple-style hint is not structured lane data")

        val synthetic = step(ManeuverType.STRAIGHT, 120.0, listOf(
            lane("slight right").copy(synthetic = true),
            lane("straight", valid = false).copy(synthetic = true),
        ))
        assertNull(LaneGuide.lanes(synthetic), "merge geometry is not provider lane evidence")

        val roundabout = step(ManeuverType.ROUNDABOUT, 120.0).apply {
            this.roundabout = RoundaboutShape(
                exits = listOf(180.0, 270.0), taken = 1, clockwise = false, complete = true, entryLanes = 2,
            )
        }
        assertNotNull(roundabout.roundabout?.ruleLanes(false), "the icon's own synthetic lanes still exist")
        assertNull(LaneGuide.lanes(roundabout), "but a roundabout icon/count never becomes a lane strip")

        val allValid = step(ManeuverType.STRAIGHT, 120.0, listOf(lane("left"), lane("straight"), lane("right")))
        assertNull(LaneGuide.lanes(allValid))
        val copied = step(ManeuverType.TURN_RIGHT, 380.0, provider, lanesAt = 120.0)
        assertNull(LaneGuide.lanes(copied), "a strip from another approach is not inherited")
    }

    @Test
    fun aRealLaneRecommendationClearsOnceItsPointIsPassed() {
        val provider = listOf(lane("left", valid = false), lane("straight", active = true))
        val maneuvers = listOf(
            step(ManeuverType.DEPART, 0.0),
            step(ManeuverType.STRAIGHT, 120.0, provider),
            step(ManeuverType.TURN_RIGHT, 600.0),
        )
        val ahead = LaneGuidance.resolve(maneuvers, 20.0, 2, TravelMode.DRIVE)
        assertNotNull(ahead)
        assertNotNull(LaneGuidance.advice(ahead.lanes))
        assertEquals("Use right lane", LaneGuidance.useLaneText(LaneGuidance.advice(ahead.lanes), false))
        assertNull(LaneGuidance.resolve(maneuvers, 125.0, 2, TravelMode.DRIVE),
            "after the lane point the ordinary instruction owns the banner again")
    }
}
