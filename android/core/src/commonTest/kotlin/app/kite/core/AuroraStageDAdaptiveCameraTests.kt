package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage D deterministic camera policy: hysteresis bands, far→approach→pass
 * smoothness and bounds, Reduce Motion invariance, next-action selection inputs,
 * and exact-index upcoming-step preview targeting.
 */
class AuroraStageDAdaptiveCameraTests {
    private val key = "route-R:3:2:1200"

    @Test
    fun bandsHysteresisHoldAgainstJitterAroundBoundaries() {
        val policy = DriveCameraPolicy()
        // Initial classification by distance.
        assertEquals(NavCameraBand.FAR, policy.update(key, 3000.0))
        // Inside the FAR exit hysteresis nothing changes.
        assertEquals(NavCameraBand.FAR, policy.update(key, 1400.0))
        assertEquals(NavCameraBand.FAR, policy.update(key, 1200.0))
        assertEquals(NavCameraBand.FAR, policy.update(key, 1100.1))
        assertEquals(NavCameraBand.APPROACH, policy.update(key, 1099.0))
        // APPROACH band is sticky across the whole middle range.
        assertEquals(NavCameraBand.APPROACH, policy.update(key, 350.0))
        assertEquals(NavCameraBand.APPROACH, policy.update(key, 320.1))
        // Enter CLOSE, then jitter around 320-430 m cannot flap the band.
        assertEquals(NavCameraBand.CLOSE, policy.update(key, 319.0))
        for (d in listOf(335.0, 315.0, 400.0, 330.0, 429.0, 340.0)) {
            assertEquals(NavCameraBand.CLOSE, policy.update(key, d), "d=$d")
        }
        assertEquals(NavCameraBand.APPROACH, policy.update(key, 431.0))
        // No actionable next maneuver is the wide FAR state.
        assertEquals(NavCameraBand.FAR, policy.update(key, null))
        // New identity (passed step / reroute) reclassifies immediately, no hysteresis debt.
        assertEquals(NavCameraBand.CLOSE, policy.update("route-R:4:5:3000", 50.0))
        assertEquals(NavCameraBand.APPROACH, policy.update("route-R:4:5:3000", 900.0).also {
            // 900 stays APPROACH only via classify on the new key above? no: same key, band
            // was CLOSE, 900 > EXIT_CLOSE so classify(900) = APPROACH.
        })
        policy.reset()
        assertEquals(NavCameraBand.APPROACH, policy.band)
    }

    @Test
    fun farToApproachToPassIsMonotonicAndBounded() {
        val policy = DriveCameraPolicy()
        var last = Double.MAX_VALUE
        var d = 4000.0
        var maxStepRatio = 0.0
        while (d >= 0.0) {
            val v = policy.view(key, speed = 13.4, toNextAction = d, nextType = ManeuverType.TURN_LEFT)
            assertTrue(v.across in DriveCameraPolicy.MIN_ACROSS..DriveCameraPolicy.MAX_ACROSS, "across=${v.across} at d=$d")
            assertTrue(v.pitch in 0.0..55.0, "pitch=${v.pitch} at d=$d")
            assertTrue(v.across <= last + 0.01, "must not widen while approaching: d=$d ${v.across} > $last")
            if (last != Double.MAX_VALUE && last > 0.0) {
                maxStepRatio = maxOf(maxStepRatio, abs(last - v.across) / last)
            }
            last = v.across
            d -= 25.0
        }
        // Glide easing owns the rest; a single band-boundary target step stays modest.
        assertTrue(maxStepRatio < 0.25, "largest relative target step was $maxStepRatio")
        // At the junction the view is the established close framing.
        assertTrue(last <= 380.0, "close across=$last")
    }

    @Test
    fun farViewWidensALittleAndCloseViewMatchesJunctionFraming() {
        val policy = DriveCameraPolicy()
        val far = policy.view(key, 13.4, 5000.0, ManeuverType.TURN_LEFT)
        val mid = policy.view(key, 13.4, 900.0, ManeuverType.TURN_LEFT)
        assertEquals(NavCameraBand.APPROACH, policy.band)
        assertTrue(far.across > mid.across, "kilometers out sits wider than the approach")
        val close = policy.view(key, 13.4, 50.0, ManeuverType.TURN_LEFT)
        assertEquals(330.0, close.across, 0.1)
        assertEquals(35.0, close.pitch, 0.1)
        // Roundabout close framing keeps the established cap.
        val roundabout = policy.view(key, 13.4, 60.0, ManeuverType.ROUNDABOUT)
        assertTrue(roundabout.across <= 380.0)
    }

    @Test
    fun reduceMotionIgnoresDistanceDrivenZoom() {
        val policy = DriveCameraPolicy()
        val near = policy.view(key, 13.4, 50.0, ManeuverType.TURN_LEFT, reduceMotion = true)
        val far = policy.view(key, 13.4, 5000.0, ManeuverType.TURN_LEFT, reduceMotion = true)
        assertEquals(near, far, "no distance-driven zoom change under Reduce Motion")
        assertEquals(NavCameraBand.APPROACH, policy.band, "band state untouched by RM views")
        // Speed-only base is still bounded.
        assertTrue(near.across in DriveCameraPolicy.MIN_ACROSS..DriveCameraPolicy.MAX_ACROSS)
    }

    @Test
    fun exactIndexPreviewTargetingRejectsStaleLiveAndPassedRows() {
        val shown = listOf(0, 2, 3, 5, 7) // silent / roundabout-exit steps excluded upstream
        // Future rows target themselves exactly, wherever the preview currently sits.
        assertEquals(3, UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 3))
        assertEquals(7, UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 7))
        assertEquals(2, UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 2))
        // The live row and passed rows are not previews.
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 0))
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 2, tappedIndex = 2))
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 2, tappedIndex = 0))
        // A row from a stale composition (not in the shown set) is dropped.
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 4))
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 99))
        // Moving the preview backwards to an earlier future row is exact, not relative.
        assertEquals(3, UpcomingSteps.previewTarget(shown, livePos = 0, tappedIndex = 3))
    }

    @Test
    fun upcomingStepsCarryRealRouteIndicesInOrder() {
        fun m(type: ManeuverType, along: Double, silent: Boolean = false, leaves: Boolean = false) =
            Maneuver(type, "step", LatLng(0.0, 0.0), along, 0.0, silent = silent, leavesRoundabout = leaves)
        val route = Route(
            TravelMode.DRIVE, emptyList(), 5000.0, 600.0, null, null,
            mutableListOf(
                m(ManeuverType.DEPART, 0.0),
                m(ManeuverType.TURN_LEFT, 500.0),
                m(ManeuverType.STRAIGHT, 800.0, silent = true),
                m(ManeuverType.ROUNDABOUT, 1500.0),
                m(ManeuverType.STRAIGHT, 1600.0, leaves = true),
                m(ManeuverType.TURN_RIGHT, 2600.0),
                m(ManeuverType.ARRIVE, 4000.0),
            ),
            source = "test",
        )
        val steps = UpcomingSteps.after(route, primaryIndex = 1, alongMeters = 400.0)
        assertEquals(listOf(3, 5, 6), steps.map { it.index })
        assertEquals(listOf(1100.0, 2200.0, 3600.0), steps.map { it.distanceMeters })
        // Every row the panel can tap is a real future maneuver index.
        val shown = route.maneuvers.indices.filter {
            !route.maneuvers[it].silent && !route.maneuvers[it].leavesRoundabout
        }
        for (step in steps) {
            assertEquals(step.index, UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = step.index))
        }
    }
}
