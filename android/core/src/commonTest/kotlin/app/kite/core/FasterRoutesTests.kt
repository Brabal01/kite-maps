package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Field-test rules for "another route" during active guidance. */
class FasterRoutesTests {
    private val start = LatLng(49.5900, 17.2500)
    private val end = LatLng(49.5900, 17.2720)
    private val straight = listOf(start, LatLng(49.5900, 17.2610), end)
    private val branch = listOf(
        start,
        LatLng(49.5900, 17.2550),
        LatLng(49.5940, 17.2600),
        LatLng(49.5900, 17.2660),
        end,
    )

    private fun candidate(seconds: Double, line: List<LatLng> = branch) =
        FasterCandidate(seconds, Geo.length(line), line)

    @Test fun exactSameTimeIsSameSpeed() {
        val c = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(420.0)))
        assertNotNull(c)
        assertEquals(FasterKind.SAME, c.kind)
        assertEquals(0.0, c.savingSeconds, 0.001)
    }

    @Test fun insideTheBandIsApproximatelyEqual() {
        val c = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(410.0)))
        assertEquals(FasterKind.APPROX, c?.kind)
        assertTrue(c!!.savingSeconds in 1.0..FasterRoutes.BAND)
    }

    @Test fun clearlyFasterShowsTheSaving() {
        val c = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(300.0)))
        assertEquals(FasterKind.FASTER, c?.kind)
        assertEquals(120.0, c!!.savingSeconds, 0.001)
        assertTrue(c.divergence >= FasterRoutes.MIN_DIVERGENCE)
    }

    @Test fun clearlySlowerIsHidden() {
        assertNull(FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(460.0))))
    }

    @Test fun duplicateGeometryIsNotAnAlternative() {
        assertNull(FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(300.0, straight))))
    }

    @Test fun tinySnapShiftIsNotAnAlternative() {
        val shifted = straight.map { LatLng(it.lat + 0.00002, it.lng) }
        assertNull(FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(candidate(300.0, shifted))))
    }

    @Test fun bestFasterCandidateWins() {
        val slowerAlt = candidate(405.0)
        val fasterAlt = candidate(330.0)
        val c = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(slowerAlt, fasterAlt))
        assertEquals(1, c?.index)
        assertEquals(FasterKind.FASTER, c?.kind)
    }

    @Test fun exactSameBeatsASlowerApproxCandidate() {
        // 430 s is 10 s slower than the 420 s reference: inside the APPROX band but not equal.
        val slowerApprox = candidate(430.0)
        val exactSame = candidate(420.0)
        assertEquals(FasterKind.APPROX,
            FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(slowerApprox))?.kind)
        val chosen = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(slowerApprox, exactSame))
        assertEquals(1, chosen?.index)
        assertEquals(FasterKind.SAME, chosen?.kind)
        assertEquals(0.0, chosen?.savingSeconds ?: -1.0, 0.001)
    }

    @Test fun rejectedCandidateIsNotOfferedAgainImmediately() {
        val alt = candidate(300.0)
        val sig = FasterRoutes.signature(alt)
        val first = FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(alt))
        assertNotNull(first)
        assertNull(FasterRoutes.choose(420.0, Geo.length(straight), straight, listOf(alt), rejectedSignature = sig))
    }

    @Test fun shortWalkStillGetsAChoice() {
        val walkStart = LatLng(49.5900, 17.2500)
        val walkEnd = LatLng(49.5900, 17.2520)
        val walkStraight = listOf(walkStart, walkEnd)
        val walkBranch = listOf(walkStart, LatLng(49.5912, 17.2500), LatLng(49.5900, 17.2520))
        val c = FasterRoutes.choose(170.0, Geo.length(walkStraight), walkStraight,
            listOf(FasterCandidate(150.0, Geo.length(walkBranch), walkBranch)))
        assertNotNull(c)
        assertEquals(FasterKind.FASTER, c.kind)
    }

    // Stage F: the explicit list may include slower choices, but never the route already driven.

    private fun route(seconds: Double, line: List<LatLng>) =
        Route(TravelMode.DRIVE, line, Geo.length(line), seconds, null, "test", mutableListOf(), source = "test")

    @Test fun explicitAlternativesAreDistinctSortedAndComparedToTheTapRoute() {
        val current = route(420.0, straight)
        val faster = route(300.0, branch)
        val same = route(435.0, listOf(start, LatLng(49.5860, 17.2550),
            LatLng(49.5860, 17.2660), end))
        val duplicate = route(380.0, straight)
        val found = NavAlternatives.candidates(
            listOf(duplicate, same, faster), straight,
            referenceSeconds = current.durationSeconds,
            referenceMeters = current.distanceMeters,
        )
        assertEquals(listOf(faster, same), found.map { it.route })
        assertTrue(found[0].faster)
        assertFalse(found[0].sameTime)
        assertEquals(-120.0, found[0].deltaSeconds, 0.001)
        assertTrue(found[1].sameTime)
        assertEquals(15.0, found[1].deltaSeconds, 0.001)
    }

    @Test fun emptyOrFailedAlternativeAnswersAreNotChoices() {
        val current = route(420.0, straight)
        assertTrue(NavAlternatives.candidates(emptyList(), straight, current.durationSeconds, current.distanceMeters).isEmpty())
        assertEquals(
            AlternativeOutcome.NoAlternatives,
            NavAlternatives.outcome(emptyList(), straight, current.durationSeconds, current.distanceMeters),
        )
        assertEquals(
            AlternativeOutcome.Failed("No internet connection."),
            NavAlternatives.outcome(emptyList(), straight, current.durationSeconds, current.distanceMeters,
                error = "No internet connection."),
        )
    }

    @Test fun dismissalRemovesTheSameCandidateGeometryFromBothRendererContracts() {
        val candidates = listOf(
            AlternativeRoute(route(300.0, branch), deltaSeconds = -120.0, extraMeters = -50.0),
        )
        assertEquals(candidates.map { it.route }, NavAlternatives.visibleRoutes(open = true, candidates))
        assertTrue(NavAlternatives.visibleRoutes(open = false, candidates).isEmpty(),
            "closing the panel leaves no overlay for Apple Maps or MapLibre, and never changes the route")
    }
}
