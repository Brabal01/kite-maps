package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage B: Valhalla instructions on a proven common path with an Apple route.
 *
 * Deterministic synthetic geometry (meters around the equator): east, left, right, left.
 * Covers same-road acceptance, parallel carriageway, a divergent turn branch, a
 * straight-through-a-bend claim, roundabout exits, an off-line candidate maneuver,
 * stale/unsupported inputs, length divergence, and multi-leg via order/seams.
 * No network, no simulated production data: routes are hand-built fixtures.
 */
class AuroraStageBAppleGuideTests {
    private fun p(east: Int, north: Int) = LatLng(north / 110_540.0, east / 111_320.0)

    private val corners = listOf(p(0, 0), p(600, 0), p(600, 600), p(1400, 600), p(1400, 1200))

    private data class Spec(val type: ManeuverType, val text: String, val corner: Int, val exit: Int? = null)

    /** Subdivided polyline (<=100 m hops) with corner indices; optional ±4 m straight jitter. */
    private fun buildLine(pts: List<LatLng>, jitter: Boolean): Pair<List<LatLng>, List<Int>> {
        val out = mutableListOf<LatLng>()
        val cornerIdx = mutableListOf<Int>()
        var hop = 0
        for (s in 0 until pts.size - 1) {
            val a = pts[s]
            val b = pts[s + 1]
            val segLen = a.distanceTo(b)
            val steps = maxOf(1, (segLen / 100.0).toInt())
            if (s == 0) {
                cornerIdx += out.size
                out += a
            }
            val dx = b.lng - a.lng
            val dy = b.lat - a.lat
            val lenDeg = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1e-12)
            for (i in 1..steps) {
                hop++
                val f = i.toDouble() / steps
                var lat = a.lat + dy * f
                var lng = a.lng + dx * f
                val isCorner = i == steps
                if (jitter && !isCorner) {
                    val off = (if (hop % 2 == 0) 4.0 else -4.0) / 111_320.0
                    lat += -dx / lenDeg * off
                    lng += dy / lenDeg * off
                }
                out += LatLng(lat, lng)
                if (isCorner) cornerIdx += out.size - 1
            }
        }
        return out to cornerIdx
    }

    private fun route(
        source: String,
        specs: List<Spec>,
        pts: List<LatLng> = corners,
        jitter: Boolean = false,
        distance: Double = 2600.0,
        seconds: Double = 300.0,
        extra: List<Maneuver> = emptyList(),
    ): Route {
        val (line, cornerIdx) = buildLine(pts, jitter)
        val cum = Geo.cumulative(line)
        val maneuvers = specs.map { s ->
            val at = cum[cornerIdx[s.corner]]
            Maneuver(
                type = s.type,
                instruction = s.text,
                location = line[cornerIdx[s.corner]],
                alongMeters = at,
                distanceMeters = 0.0,
                exit = s.exit,
                lanes = if (s.type == ManeuverType.TURN_LEFT) listOf(Lane(listOf("left"), valid = true, active = true)) else emptyList(),
                lanesAt = if (s.type == ManeuverType.TURN_LEFT) at else null,
            )
        }.toMutableList()
        maneuvers.addAll(extra)
        maneuvers.sortBy { it.alongMeters }
        for (i in 0 until maneuvers.size - 1) {
            maneuvers[i].distanceMeters = maneuvers[i + 1].alongMeters - maneuvers[i].alongMeters
        }
        return Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = distance,
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = "Apple Way",
            maneuvers = maneuvers,
            source = source,
        )
    }

    private fun appleRoute(specs: List<Spec> = defaultAppleSpecs()) =
        route("apple", specs, seconds = 321.0)

    private fun defaultAppleSpecs() = listOf(
        Spec(ManeuverType.DEPART, "Head east", 0),
        Spec(ManeuverType.TURN_LEFT, "Turn left", 1),
        Spec(ManeuverType.TURN_RIGHT, "Turn right", 2),
        Spec(ManeuverType.TURN_LEFT, "Turn left", 3),
        Spec(ManeuverType.ARRIVE, "You have arrived", 4),
    )

    private fun candidateRoute(specs: List<Spec> = defaultCandidateSpecs(), pts: List<LatLng> = corners) =
        route("valhalla", specs, pts = pts, jitter = true, distance = 9999.0, seconds = 999.0)

    private fun defaultCandidateSpecs() = listOf(
        Spec(ManeuverType.DEPART, "Head east on A Street", 0),
        Spec(ManeuverType.TURN_LEFT, "Turn left onto B Street", 1),
        Spec(ManeuverType.TURN_RIGHT, "Turn right onto C Street", 2),
        Spec(ManeuverType.TURN_LEFT, "Turn left onto D Street", 3),
        Spec(ManeuverType.ARRIVE, "You have arrived", 4),
    )

    @Test
    fun sameRoadCandidateInstallsAtomicallyOnAppleGeometry() {
        val apple = appleRoute()
        val candidate = candidateRoute()
        val verdict = AppleValhallaGuide.verify(apple, candidate)
        assertTrue(verdict.accepted, "reason=${verdict.reason}")
        val merged = verdict.route!!
        // Apple owns shape, identity, distance and ETA; Valhalla owns the words.
        assertEquals(apple.id, merged.id)
        assertEquals(apple.polyline, merged.polyline)
        assertEquals(apple.distanceMeters, merged.distanceMeters)
        assertEquals(apple.typicalSeconds, merged.typicalSeconds)
        assertEquals("apple", merged.source)
        assertEquals("valhalla", merged.guidanceSource)
        assertNull(merged.guidanceFallbackReason)
        assertEquals(candidate.maneuvers.map { it.instruction }, merged.maneuvers.map { it.instruction })
        assertEquals(candidate.maneuvers.map { it.type }, merged.maneuvers.map { it.type })
        // Distances recalculated from Apple geometry: monotonic, ending exactly at its length.
        val total = Geo.length(apple.polyline)
        assertEquals(total, merged.maneuvers.last().alongMeters, 0.001)
        assertTrue(merged.maneuvers.zipWithNext().all { (a, b) -> b.alongMeters >= a.alongMeters })
        assertEquals(total, merged.maneuvers.sumOf { it.distanceMeters }, 0.001)
        // Locations snapped onto the Apple line itself.
        val cum = Geo.cumulative(apple.polyline)
        assertTrue(merged.maneuvers.all { Geo.project(it.location, apple.polyline, cum).offset < 0.001 })
        // Valhalla lanes ride along, anchored at the remapped maneuver.
        val leftTurn = merged.maneuvers[1]
        assertEquals(ManeuverType.TURN_LEFT, leftTurn.type)
        assertTrue(leftTurn.lanes.isNotEmpty())
        assertEquals(leftTurn.alongMeters, leftTurn.lanesAt)
        // The Apple original is never mutated by verification.
        assertEquals("Turn left", apple.maneuvers[1].instruction)
        assertNull(apple.guidanceSource)
    }

    @Test
    fun parallelCarriagewayCandidateFailsClosed() {
        val shifted = corners.map { ll(it.lat, it.lng + 35.0 / 111_320.0) }
        val verdict = AppleValhallaGuide.verify(appleRoute(), candidateRoute(pts = shifted))
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET, verdict.reason)
        assertNull(verdict.route)
    }

    @Test
    fun divergentTurnBranchAndStraightThroughBendFailClosed() {
        val wrongTurn = defaultCandidateSpecs().map {
            if (it.corner == 3) it.copy(type = ManeuverType.TURN_RIGHT, text = "Turn right onto D Street") else it
        }
        val v1 = AppleValhallaGuide.verify(appleRoute(), candidateRoute(wrongTurn))
        assertFalse(v1.accepted)
        assertEquals(AppleGuideRejection.MANEUVER_BRANCH, v1.reason)

        val straightThrough = defaultCandidateSpecs().map {
            if (it.corner == 1) it.copy(type = ManeuverType.STRAIGHT, text = "Continue on A Street") else it
        }
        val v2 = AppleValhallaGuide.verify(appleRoute(), candidateRoute(straightThrough))
        assertFalse(v2.accepted)
        assertEquals(AppleGuideRejection.MANEUVER_BRANCH, v2.reason)
    }

    @Test
    fun roundaboutExitMustMatchWhenKnown() {
        val appleSpecs = defaultAppleSpecs().map {
            if (it.corner == 1) it.copy(type = ManeuverType.ROUNDABOUT, text = "At the roundabout, take the 2nd exit", exit = 2) else it
        }
        val wrongExit = defaultCandidateSpecs().map {
            if (it.corner == 1) it.copy(type = ManeuverType.ROUNDABOUT, text = "At the roundabout, take the 3rd exit", exit = 3) else it
        }
        val v = AppleValhallaGuide.verify(appleRoute(appleSpecs), candidateRoute(wrongExit))
        assertFalse(v.accepted)
        assertEquals(AppleGuideRejection.ROUNDABOUT_EXIT, v.reason)

        val rightExit = defaultCandidateSpecs().map {
            if (it.corner == 1) it.copy(type = ManeuverType.ROUNDABOUT, text = "At the roundabout, take the 2nd exit", exit = 2) else it
        }
        val ok = AppleValhallaGuide.verify(appleRoute(appleSpecs), candidateRoute(rightExit))
        assertTrue(ok.accepted, "reason=${ok.reason}")
        assertEquals(2, ok.route!!.maneuvers[1].exit)
    }

    @Test
    fun offLineCandidateManeuverIsUnmatched() {
        val cand = candidateRoute()
        val offLine = Maneuver(
            type = ManeuverType.TURN_LEFT,
            instruction = "Turn left onto Nowhere",
            location = p(700, 300),
            alongMeters = 900.0,
            distanceMeters = 0.0,
        )
        cand.maneuvers.add(2, offLine)
        val verdict = AppleValhallaGuide.verify(appleRoute(), cand)
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.MANEUVER_UNMATCHED, verdict.reason)
    }

    @Test
    fun staleUnsupportedAndMissingCandidatesFailClosed() {
        val apple = appleRoute()
        val cand = candidateRoute()
        assertEquals(
            AppleGuideRejection.STALE,
            AppleValhallaGuide.verify(apple, cand, expectedAppleRouteId = "some-other-route").reason,
        )
        assertEquals(
            AppleGuideRejection.NO_CANDIDATE,
            AppleValhallaGuide.verify(apple, null).reason,
        )
        val walking = appleRoute().also { it.mode = TravelMode.WALK }
        assertEquals(
            AppleGuideRejection.UNSUPPORTED,
            AppleValhallaGuide.verify(walking, cand).reason,
        )
        // An explicit Valhalla route is never re-verified onto itself: same-provider
        // geometry and steps stay untouched, by source check.
        val explicit = candidateRoute()
        assertEquals(
            AppleGuideRejection.UNSUPPORTED,
            AppleValhallaGuide.verify(explicit, cand).reason,
        )
        val shortcutSpecs = listOf(
            Spec(ManeuverType.DEPART, "Head east on A Street", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left onto B Street", 1),
            Spec(ManeuverType.TURN_RIGHT, "Turn right onto C Street", 2),
            Spec(ManeuverType.ARRIVE, "You have arrived", 3),
        )
        val shortcut = candidateRoute(
            specs = shortcutSpecs,
            pts = listOf(p(0, 0), p(600, 0), p(1400, 600), p(1400, 1200)),
        )
        assertEquals(
            AppleGuideRejection.LENGTH,
            AppleValhallaGuide.verify(apple, shortcut).reason,
        )
    }

    @Test
    fun multiLegViaSeamIsCheckedThenDroppedAndReorderedViaFails() {
        val apple = appleRoute()
        val cand = candidateRoute()
        val candCum = Geo.cumulative(cand.polyline)
        val seamAt = Geo.project(p(600, 300), cand.polyline, candCum)
        val seam = Maneuver(
            type = ManeuverType.DEPART,
            instruction = "Depart leg two",
            location = Geo.point(cand.polyline, seamAt.along, candCum),
            alongMeters = seamAt.along,
            distanceMeters = 0.0,
        )
        cand.maneuvers.add(2, seam)
        val via = listOf(p(600, 300), p(1000, 600))
        val ok = AppleValhallaGuide.verify(apple, cand, via)
        assertTrue(ok.accepted, "reason=${ok.reason}")
        // The leg seam is evidence only: no mid-trip DEPART survives into guidance.
        assertEquals(
            listOf(
                ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT,
                ManeuverType.TURN_LEFT, ManeuverType.ARRIVE,
            ),
            ok.route!!.maneuvers.map { it.type },
        )
        val reordered = AppleValhallaGuide.verify(apple, cand, via.reversed())
        assertFalse(reordered.accepted)
        assertEquals(AppleGuideRejection.WAYPOINT_ORDER, reordered.reason)
    }

    // --- B-correction regressions: ordered corridor sampling, no length exemptions. ---

    @Test
    fun shortDistinctPathsSharingEndpointsAreRejected() {
        // 160 m total, same endpoints, opposite legs of the same corner: previously the
        // <200 m corridor exemption accepted this with only DEPART/ARRIVE guidance.
        val applePts = listOf(p(0, 0), p(90, 0), p(90, 70))
        val candPts = listOf(p(0, 0), p(0, 70), p(90, 70))
        val specs = listOf(
            Spec(ManeuverType.DEPART, "Head out", 0),
            Spec(ManeuverType.ARRIVE, "You have arrived", 2),
        )
        val verdict = AppleValhallaGuide.verify(
            route("apple", specs, pts = applePts),
            candidateRoute(specs = specs, pts = candPts),
        )
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET, verdict.reason)
    }

    @Test
    fun smoothAlignedShortRouteStillAccepted() {
        val pts = listOf(p(0, 0), p(90, 0), p(90, 70))
        val specs = listOf(
            Spec(ManeuverType.DEPART, "Head out", 0),
            Spec(ManeuverType.ARRIVE, "You have arrived", 2),
        )
        val verdict = AppleValhallaGuide.verify(
            route("apple", specs, pts = pts),
            candidateRoute(specs = specs, pts = pts),
        )
        assertTrue(verdict.accepted, "reason=${verdict.reason}")
    }

    @Test
    fun divergentFirst80MetersRejectedDespiteMatchingRemainder() {
        val applePts = listOf(p(0, 0), p(2000, 0), p(2000, 600))
        val candPts = listOf(p(0, 0), p(0, 80), p(120, 80), p(120, 0), p(2000, 0), p(2000, 600))
        val apple = route("apple", listOf(
            Spec(ManeuverType.DEPART, "Head east", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left", 1),
            Spec(ManeuverType.ARRIVE, "You have arrived", 2),
        ), pts = applePts)
        val cand = candidateRoute(specs = listOf(
            Spec(ManeuverType.DEPART, "Head north", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left onto the highway", 4),
            Spec(ManeuverType.ARRIVE, "You have arrived", 5),
        ), pts = candPts)
        val verdict = AppleValhallaGuide.verify(apple, cand)
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET, verdict.reason)
    }

    @Test
    fun reversedLoopTraversalFailsOrderedProgress() {
        // Candidate loops 30 m out, drives 30 m west against Apple's eastbound line,
        // then rejoins: proximity stats alone would pass; ordered progress must not.
        val applePts = listOf(p(0, 0), p(4000, 0), p(4000, 500))
        val candPts = listOf(
            p(0, 0), p(2000, 0), p(2000, 30), p(1970, 30), p(1970, 0), p(4000, 0), p(4000, 500),
        )
        val apple = route("apple", listOf(
            Spec(ManeuverType.DEPART, "Head east", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left", 1),
            Spec(ManeuverType.ARRIVE, "You have arrived", 2),
        ), pts = applePts)
        val cand = candidateRoute(specs = listOf(
            Spec(ManeuverType.DEPART, "Head east", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left", 5),
            Spec(ManeuverType.ARRIVE, "You have arrived", 6),
        ), pts = candPts)
        val verdict = AppleValhallaGuide.verify(apple, cand)
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET, verdict.reason)
    }

    @Test
    fun weakBearingEvidenceForActionableManeuverFailsClosed() {
        // A turn 3 m after departure has no usable approach window on either route:
        // unverifiable local evidence must not install Valhalla words.
        val pts = listOf(p(0, 0), p(3, 0), p(3, 600), p(603, 600))
        val specs = listOf(
            Spec(ManeuverType.DEPART, "Head east", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left", 1),
            Spec(ManeuverType.TURN_RIGHT, "Turn right", 2),
            Spec(ManeuverType.ARRIVE, "You have arrived", 3),
        )
        val verdict = AppleValhallaGuide.verify(
            route("apple", specs, pts = pts),
            candidateRoute(specs = specs, pts = pts),
        )
        assertFalse(verdict.accepted)
        assertEquals(AppleGuideRejection.MANEUVER_UNMATCHED, verdict.reason)
    }

    @Test
    fun fallbackIsCompleteAppleStepsWithVisibleReason() {
        val apple = appleRoute()
        val shifted = corners.map { ll(it.lat, it.lng + 35.0 / 111_320.0) }
        val verdict = AppleValhallaGuide.verify(apple, candidateRoute(pts = shifted))
        assertFalse(verdict.accepted)
        // The caller-side fallback contract: keep the whole Apple route, mark why.
        val kept = apple.copy(guidanceFallbackReason = verdict.reason?.name)
        assertEquals(apple.polyline, kept.polyline)
        assertEquals(apple.maneuvers.map { it.instruction }, kept.maneuvers.map { it.instruction })
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET.name, kept.guidanceFallbackReason)
        assertNotEquals("valhalla", kept.guidanceSource)
        // The visible fallback marker is a bare reason token: never raw locations.
        val marker = kept.guidanceFallbackReason!!
        assertTrue(marker.none { it == ',' || it == '.' || it.isDigit() }, marker)
    }

    @Test
    fun genuineDivergenceFallsBackToCoherentValhallaBundle() {
        val apple = appleRoute()
        val shifted = corners.map { ll(it.lat, it.lng + 35.0 / 111_320.0) }
        val candidate = candidateRoute(pts = shifted)
        val guided = AppleValhallaGuide.guidedRoutes(listOf(apple), candidate)
        assertEquals(1, guided.size)
        val bundle = guided[0]
        // No mixed guidance: the whole route is the candidate's own coherent bundle.
        assertEquals("valhalla", bundle.source)
        assertEquals("valhalla", bundle.guidanceSource)
        assertTrue(bundle.guidanceBundle)
        assertNull(bundle.guidanceFallbackReason)
        assertEquals(candidate.polyline, bundle.polyline)
        assertEquals(candidate.maneuvers.map { it.instruction }, bundle.maneuvers.map { it.instruction })
        assertEquals(candidate.maneuvers.map { it.type }, bundle.maneuvers.map { it.type })
        assertEquals(candidate.maneuvers.map { it.alongMeters }, bundle.maneuvers.map { it.alongMeters })
        assertEquals(candidate.maneuvers.map { it.distanceMeters }, bundle.maneuvers.map { it.distanceMeters })
        assertEquals(candidate.maneuvers.map { it.lanes }, bundle.maneuvers.map { it.lanes })
        assertEquals(candidate.id, bundle.id)
        assertEquals(candidate.distanceMeters, bundle.distanceMeters)
        // The Apple original is untouched.
        assertEquals("apple", apple.source)
        assertNull(apple.guidanceSource)
        assertTrue(!apple.guidanceBundle)
    }

    @Test
    fun wrongBranchCandidateStillBundlesItsOwnCoherentInstructions() {
        val wrongTurn = defaultCandidateSpecs().map {
            if (it.corner == 3) it.copy(type = ManeuverType.TURN_RIGHT, text = "Turn right onto D Street") else it
        }
        val candidate = candidateRoute(wrongTurn)
        val guided = AppleValhallaGuide.guidedRoutes(listOf(appleRoute()), candidate)
        assertEquals("valhalla", guided[0].source)
        assertEquals(candidate.maneuvers.map { it.instruction }, guided[0].maneuvers.map { it.instruction },
            "the bundle speaks the candidate's own turns, never Apple's geometry with mismatched words")
    }

    @Test
    fun verifiedPrimaryKeepsAppleShapeAndAlternativesKeepAppleSteps() {
        val apple = appleRoute()
        val alt = appleRoute()
        val guided = AppleValhallaGuide.guidedRoutes(listOf(apple, alt), candidateRoute())
        assertEquals("apple", guided[0].source)
        assertEquals("valhalla", guided[0].guidanceSource)
        assertEquals(apple.polyline, guided[0].polyline)

        // A divergent candidate bundles only the primary; the alternative stays
        // complete Apple steps with the visible reason, never a duplicated bundle.
        val shifted = corners.map { ll(it.lat, it.lng + 35.0 / 111_320.0) }
        val diverged = AppleValhallaGuide.guidedRoutes(listOf(apple, alt), candidateRoute(pts = shifted))
        assertEquals(2, diverged.size)
        assertEquals("valhalla", diverged[0].source)
        assertEquals("apple", diverged[1].source)
        assertEquals(AppleGuideRejection.CORRIDOR_OFFSET.name, diverged[1].guidanceFallbackReason)
        assertEquals(alt.maneuvers.map { it.instruction }, diverged[1].maneuvers.map { it.instruction })
    }

    @Test
    fun noCandidateAndInvalidCandidateKeepDisclosedAppleSteps() {
        val apple = appleRoute()
        val noCandidate = AppleValhallaGuide.guidedRoutes(listOf(apple), null)
        assertEquals("apple", noCandidate[0].source)
        assertEquals(AppleGuideRejection.NO_CANDIDATE.name, noCandidate[0].guidanceFallbackReason)
        assertNull(AppleValhallaGuide.bundle(null))

        val broken = candidateRoute().copy(
            maneuvers = candidateRoute().maneuvers.dropLast(1).toMutableList(),
        )
        assertNull(AppleValhallaGuide.bundle(broken), "no ARRIVE: not a complete bundle")
        val kept = AppleValhallaGuide.guidedRoutes(listOf(apple), broken)
        assertEquals("apple", kept[0].source)
        assertEquals(AppleGuideRejection.UNSUPPORTED.name, kept[0].guidanceFallbackReason)

        val nonMonotone = candidateRoute().copy(
            maneuvers = candidateRoute().maneuvers.reversed().toMutableList(),
        )
        assertNull(AppleValhallaGuide.bundle(nonMonotone), "backwards kilometrage is not coherent progress")
    }

    @Test
    fun emptyAppleListYieldsBundleOrNothing() {
        val candidate = candidateRoute()
        val bundled = AppleValhallaGuide.guidedRoutes(emptyList(), candidate)
        assertEquals(1, bundled.size)
        assertEquals("valhalla", bundled[0].source)
        assertTrue(bundled[0].guidanceBundle)
        assertTrue(AppleValhallaGuide.guidedRoutes(emptyList(), null).isEmpty())
    }

    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)
}
