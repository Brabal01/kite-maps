package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * D2 lane-split replay: a nearer junction gets an actionable instruction at the split itself,
 * with the route's REAL movement preserved end to end, honest highlights, one voice cue per
 * meaningful split, and nothing at ordinary intersections. Pure core: no city-specific rules,
 * travel order is provider/OSM order on both driving sides.
 */
class LaneSplitTests {
    private val base = LatLng(49.5930, 17.2510)

    private fun lane(
        vararg indications: String,
        valid: Boolean = true,
        active: Boolean = false,
        synthetic: Boolean = false,
        known: Boolean = true,
        recommended: List<String>? = null,
    ) = Lane(
        indications.toList(), valid, active, synthetic = synthetic, known = known,
        recommendedDirections = recommended,
    )

    private fun step(
        type: ManeuverType,
        along: Double,
        lanes: List<Lane> = emptyList(),
        instruction: String = "Continue",
    ) = Maneuver(
        type = type,
        instruction = instruction,
        location = Geo.destination(base, 0.0, along),
        alongMeters = along,
        distanceMeters = 100.0,
        lanes = lanes,
        lanesAt = if (lanes.isEmpty()) null else along,
    )

    /** Two straight lanes + a right-turn-only lane: the actionable "use the two left lanes". */
    private val twoLeft = listOf(lane("straight"), lane("straight"), lane("right", valid = false))

    /** LHT mirror in travel order: left turn-only lane, two straight lanes to its right. */
    private val twoRight = listOf(lane("left", valid = false), lane("straight"), lane("straight"))

    private fun split(
        meters: Double,
        lanes: List<Lane> = twoLeft,
        movement: ManeuverType = ManeuverType.STRAIGHT,
        sameJunction: Boolean = false,
        mapped: Boolean = false,
    ) = LaneSplit(meters, lanes, movement, sameJunctionAsNext = sameJunction, mapped = mapped)

    private fun LaneSplitTracker.tick(
        candidate: LaneSplit?,
        traveled: Double,
        speed: Double = 15.0,
        reliable: Boolean = true,
        generation: Long = 1L,
        urgent: Boolean = false,
        voice: Boolean = true,
    ) = update(candidate, traveled, speed, reliable, generation, urgent, voice)

    // --- Advice: contiguity and honesty ------------------------------------------------------

    @Test
    fun disjointValidLanesNeverProduceAdvice() {
        // Lanes 0 and 2 valid, lane 1 invalid: advising "the two left lanes" would include
        // the invalid middle lane. No recommendation — but the arrows themselves stay honest.
        val disjoint = listOf(lane("straight"), lane("right", valid = false), lane("straight"))
        assertNull(LaneGuidance.advice(disjoint), "disjoint valid lanes must not become a range")
        assertNull(LaneGuidance.splitAdvice(disjoint, ManeuverType.STRAIGHT))
        assertNull(LaneGuidance.splitText(LaneGuidance.splitAdvice(disjoint, ManeuverType.STRAIGHT), ManeuverType.STRAIGHT, czech = false))
        // Disjoint ACTIVE lanes (provider flags) are rejected the same way.
        val disjointActive = listOf(lane("straight", active = true), lane("right", valid = false), lane("straight", active = true))
        assertNull(LaneGuidance.advice(disjointActive))
    }

    @Test
    fun allServingLanesAreAnOrdinaryIntersectionNotASplit() {
        val allStraight = listOf(lane("straight"), lane("straight"), lane("straight"))
        assertNull(LaneGuidance.splitAdvice(allStraight, ManeuverType.STRAIGHT),
            "every lane serves straight: no cue, no voice chatter")
        assertNull(LaneGuidance.splitAdvice(listOf(lane("straight", synthetic = true), lane("right", valid = false)), ManeuverType.STRAIGHT),
            "synthetic (geometry-derived) lanes never advise")
        assertNull(LaneGuidance.splitAdvice(listOf(lane("straight", known = false), lane("right", valid = false)), ManeuverType.STRAIGHT),
            "unknown evidence never advises")
    }

    // --- Cue text EN/CZ, both driving sides, center-only, nearby exit ------------------------

    @Test
    fun twoLeftLanesTextInEnglishAndCzech() {
        val advice = LaneGuidance.splitAdvice(twoLeft, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(0, advice.first); assertEquals(1, advice.last); assertEquals(2, advice.count)
        assertEquals("Use 2 left lanes", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
        assertEquals("Použijte 2 levé pruhy", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = true))
    }

    @Test
    fun twoRightLanesTextInEnglishAndCzech() {
        // Left-hand-traffic geometry in TRAVEL order: same contiguous-range logic, mirrored.
        val advice = LaneGuidance.splitAdvice(twoRight, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(1, advice.first); assertEquals(2, advice.last)
        assertEquals("Use 2 right lanes", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
        assertEquals("Použijte 2 pravé pruhy", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = true))
    }

    @Test
    fun centerOnlyThroughLaneText() {
        val centerOnly = listOf(lane("left", valid = false), lane("straight"), lane("right", valid = false))
        val advice = LaneGuidance.splitAdvice(centerOnly, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(1, advice.first); assertEquals(1, advice.last)
        assertEquals("Use middle lane", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
        assertEquals("Použijte střední pruh", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = true))
    }

    @Test
    fun nearbyExitLaneStillCuesTheThroughLanes() {
        val exitAhead = listOf(lane("straight"), lane("straight"), lane("slight right", valid = false))
        val advice = LaneGuidance.splitAdvice(exitAhead, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals("Use 2 left lanes", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false),
            "an exit-only lane is a split too: route straight, cue the through lanes")
    }

    @Test
    fun mixedStraightTurnLanesKeepPerArrowEvidenceAndHighlight() {
        // Lane 1 serves BOTH straight and right (combined arrow): it is highlighted for the
        // straight movement; lane 2 (right only) is not. Indications stay in travel order.
        val mixed = listOf(lane("straight"), lane("straight", "right"), lane("right", valid = false))
        val s = split(meters = 1000.0, lanes = mixed)
        assertEquals(listOf("straight"), s.lanes[0].indications)
        assertEquals(listOf("straight", "right"), s.lanes[1].indications)
        assertEquals(listOf("right"), s.lanes[2].indications)
        val advice = LaneGuidance.splitAdvice(mixed, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(setOf(0, 1), (advice.first..advice.last).toSet())
    }

    // --- Movement preservation through resolve() ----------------------------------------------

    @Test
    fun straightSplitKeepsDistancesToSplitAndLaterTurnDistinct() {
        val maneuvers = listOf(
            step(ManeuverType.STRAIGHT, 250.0, twoLeft),
            step(ManeuverType.TURN_RIGHT, 1250.0, instruction = "Turn right"),
        )
        val ahead = LaneGuidance.resolve(maneuvers, traveledMeters = 20.0, nextSpokenIndex = 1, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertEquals(ManeuverType.STRAIGHT, ahead.movement)
        assertEquals(250.0, ahead.lanePointMeters)
        assertEquals(230.0, ahead.distanceMeters)
        assertEquals(1250.0, ahead.thenManeuver?.alongMeters, "later turn stays distinguishable")
        assertFalse(ahead.sameJunction)
    }

    @Test
    fun forkRightMovementSurvivesResolveWithForkText() {
        val forkLanes = listOf(lane("straight"), lane("straight"), lane("slight right"))
        val maneuvers = listOf(
            step(ManeuverType.FORK_RIGHT, 250.0, forkLanes),
            step(ManeuverType.TURN_LEFT, 2250.0, instruction = "Turn left"),
        )
        val ahead = LaneGuidance.resolve(maneuvers, traveledMeters = 20.0, nextSpokenIndex = 1, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertEquals(ManeuverType.FORK_RIGHT, ahead.movement, "fork movement must not flatten to STRAIGHT")
        val advice = LaneGuidance.splitAdvice(ahead.lanes, ahead.movement)
        assertNotNull(advice)
        assertEquals("Keep right at the fork", LaneGuidance.splitText(advice, ahead.movement, czech = false))
        assertEquals("Držte se vpravo na rozvětvení", LaneGuidance.splitText(advice, ahead.movement, czech = true))
    }

    @Test
    fun forkLeftTextMirrors() {
        val lanes = listOf(lane("slight left"), lane("straight"), lane("straight"))
        val advice = LaneGuidance.splitAdvice(lanes, ManeuverType.FORK_LEFT)
        assertNotNull(advice)
        assertEquals("Keep left at the fork", LaneGuidance.splitText(advice, ManeuverType.FORK_LEFT, czech = false))
        assertEquals("Držte se vlevo na rozvětvení", LaneGuidance.splitText(advice, ManeuverType.FORK_LEFT, czech = true))
    }

    @Test
    fun sameJunctionLanePointCollapsesIntoOnePresentation() {
        // Lane point 10m before the spoken turn at (nearly) the same junction: same junction,
        // so the UI shows one combined text and no duplicated split distance.
        val maneuvers = listOf(
            step(ManeuverType.STRAIGHT, 1000.0, twoLeft),
            step(ManeuverType.TURN_RIGHT, 1010.0, instruction = "Turn right"),
        )
        val ahead = LaneGuidance.resolve(maneuvers, traveledMeters = 900.0, nextSpokenIndex = 1, mode = TravelMode.DRIVE)
        assertNotNull(ahead)
        assertTrue(ahead.sameJunction, "lane point within the same-junction gap collapses")
        // And when the lane point IS the next spoken step itself.
        val ownStep = listOf(step(ManeuverType.STRAIGHT, 1000.0, twoLeft))
        val own = LaneGuidance.resolve(ownStep, traveledMeters = 900.0, nextSpokenIndex = 0, mode = TravelMode.DRIVE)
        assertNotNull(own)
        assertTrue(own.sameJunction)
    }

    @Test
    fun resolveRejectsSyntheticAndNonDrive() {
        val synthetic = listOf(
            step(ManeuverType.STRAIGHT, 250.0, listOf(lane("straight", synthetic = true), lane("right", valid = false))),
            step(ManeuverType.TURN_RIGHT, 1250.0),
        )
        assertNull(LaneGuidance.resolve(synthetic, 20.0, 1, TravelMode.DRIVE),
            "synthetic merge geometry is never a split cue")
        val real = listOf(
            step(ManeuverType.STRAIGHT, 250.0, twoLeft),
            step(ManeuverType.TURN_RIGHT, 1250.0),
        )
        assertNull(LaneGuidance.resolve(real, 20.0, 1, TravelMode.WALK), "walking: no lane split")
        assertNull(LaneGuidance.resolve(real, 20.0, 1, TravelMode.BIKE), "cycling: no lane split")
    }

    @Test
    fun chooseSplitPrefersProviderUnlessMappedClearlyNearer() {
        val provider = split(490.0)
        val mapped = split(480.0, mapped = true)
        assertEquals(provider, LaneGuidance.chooseSplit(provider, mapped), "within 15m slack provider wins")
        assertEquals(mapped, LaneGuidance.chooseSplit(split(500.0), mapped), "clearly nearer mapped wins")
        assertEquals(mapped, LaneGuidance.chooseSplit(null, mapped))
        assertEquals(provider, LaneGuidance.chooseSplit(provider, null))
    }

    @Test
    fun mappedCrossingCarriesMovementEvidence() {
        // The mapped path's Crossing now carries its (bearing-verified straight-through)
        // movement into the split instead of Navigator re-hardcoding STRAIGHT downstream.
        val crossing = TurnLaneGuide.Crossing(meters = 1000.0, lanes = twoLeft, movement = ManeuverType.STRAIGHT)
        val s = LaneSplit(crossing.meters, crossing.lanes, crossing.movement, mapped = true)
        assertEquals(ManeuverType.STRAIGHT, s.movement)
        assertEquals("Use 2 left lanes",
            LaneGuidance.splitText(LaneGuidance.splitAdvice(s.lanes, s.movement), s.movement, czech = false))
    }

    // --- Tracker replay: approach -> stopped -> crossed -> second -> reroute -> GPS loss ------

    @Test
    fun replayApproachStoppedCrossedSecondSplitRerouteAndGpsLoss() {
        val tracker = LaneSplitTracker()
        val first = split(1000.0)
        val second = split(1150.0)

        // Far outside the speed-aware approach window (150m at 15 m/s): nothing yet.
        var r = tracker.tick(first, traveled = 600.0)
        assertNull(r.shown); assertFalse(r.speak)

        // Approach: shown at 150m out and spoken exactly once (timely window 200m at 15 m/s).
        r = tracker.tick(first, traveled = 850.0)
        assertEquals(first, r.shown); assertTrue(r.speak, "one timely cue at the approach")
        r = tracker.tick(first, traveled = 870.0)
        assertEquals(first, r.shown); assertFalse(r.speak, "duplicate cue suppressed")

        // Stopped jitter: stabilised — same split stays, never re-speaks.
        r = tracker.tick(first, traveled = 855.0, speed = 0.0)
        assertEquals(first, r.shown); assertFalse(r.speak)
        // A second split briefly becoming the candidate while stopped must not swap/flash.
        r = tracker.tick(second, traveled = 858.0, speed = 0.0)
        assertEquals(first, r.shown, "stopped freeze: no swap between splits")

        // Crossed the first: it retires on passage and the SECOND split appears (not skipped)
        // and gets its own single cue.
        r = tracker.tick(second, traveled = 1015.0)
        assertEquals(second, r.shown, "second consecutive split follows the first")
        assertTrue(r.speak, "second split speaks once")
        r = tracker.tick(second, traveled = 1030.0)
        assertFalse(r.speak)

        // Reroute (generation change): state resets, a new split may cue again.
        val afterReroute = split(2000.0)
        r = tracker.tick(afterReroute, traveled = 1900.0, generation = 2L)
        assertEquals(afterReroute, r.shown); assertTrue(r.speak, "cue allowed again after reroute")

        // GPS evidence lost: cue retires immediately…
        r = tracker.tick(afterReroute, traveled = 1920.0, reliable = false, generation = 2L)
        assertNull(r.shown); assertFalse(r.speak)
        // …and when reliable GPS returns the split is shown again WITHOUT a second cue.
        r = tracker.tick(afterReroute, traveled = 1930.0, generation = 2L)
        assertEquals(afterReroute, r.shown); assertFalse(r.speak, "no duplicate after GPS restore")
    }

    @Test
    fun ordinaryIntersectionShowsNeutralSplitButNeverSpeaks() {
        val tracker = LaneSplitTracker()
        val ordinary = split(1000.0, lanes = listOf(lane("straight"), lane("straight"), lane("straight")))
        val r = tracker.tick(ordinary, traveled = 900.0)
        assertEquals(ordinary, r.shown, "arrows may show")
        assertFalse(r.speak, "all-valid ordinary intersection: zero voice chatter")
    }

    @Test
    fun previewAndIneligibleVoiceNeverSpeak() {
        val tracker = LaneSplitTracker()
        val s = split(1000.0)
        // Preview / quiet / alerts-only / on-call all reach the tracker as voice=false.
        var r = tracker.tick(s, traveled = 900.0, voice = false)
        assertEquals(s, r.shown); assertFalse(r.speak, "preview must stay silent")
        r = tracker.tick(s, traveled = 910.0, voice = false)
        assertFalse(r.speak)
    }

    @Test
    fun urgentTurnDefersButDoesNotLoseTheCue() {
        val tracker = LaneSplitTracker()
        val s = split(1000.0)
        var r = tracker.tick(s, traveled = 850.0, urgent = true)
        assertEquals(s, r.shown); assertFalse(r.speak, "defer to the more urgent turn")
        r = tracker.tick(s, traveled = 880.0, urgent = false)
        assertTrue(r.speak, "cue fires once the turn has passed and the split is still ahead")
        r = tracker.tick(s, traveled = 890.0)
        assertFalse(r.speak, "and only once")
    }

    @Test
    fun sameJunctionSplitNeverSpeaksSeparately() {
        val tracker = LaneSplitTracker()
        val s = split(1000.0, sameJunction = true)
        val r = tracker.tick(s, traveled = 900.0)
        assertEquals(s, r.shown)
        assertFalse(r.speak, "the turn instruction speaks for that junction")
    }

    // --- Provider-ranked evidence first (Carbon review fix 2) --------------------------------

    @Test
    fun providerActiveSubsetWinsOverIndicationMatching() {
        // All three lanes say "straight", but Valhalla flags only the first two active:
        // the provider distinction is the advice (indications alone would say "all serve").
        val lanes = listOf(
            lane("straight", active = true),
            lane("straight", active = true),
            lane("straight"),
        )
        val advice = LaneGuidance.splitAdvice(lanes, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(0, advice.first); assertEquals(1, advice.last)
        assertEquals("Use 2 left lanes", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
    }

    @Test
    fun providerRecommendedDirectionsWin() {
        val lanes = listOf(
            lane("straight"),
            lane("straight", recommended = listOf("straight")),
            lane("straight"),
        )
        val advice = LaneGuidance.splitAdvice(lanes, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(1, advice.first); assertEquals(1, advice.last)
        assertEquals("Use middle lane", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
    }

    @Test
    fun explicitlyInvalidLaneIsNeverAdvisedDespiteStraightArrows() {
        // Lane 0 draws a straight arrow but the provider marks it unusable: the cue must be
        // the two usable right lanes, never a range that includes lane 0.
        val lanes = listOf(
            lane("straight", valid = false),
            lane("straight"),
            lane("straight"),
        )
        val advice = LaneGuidance.splitAdvice(lanes, ManeuverType.STRAIGHT)
        assertNotNull(advice)
        assertEquals(1, advice.first); assertEquals(2, advice.last)
        assertEquals("Use 2 right lanes", LaneGuidance.splitText(advice, ManeuverType.STRAIGHT, czech = false))
    }

    @Test
    fun conflictingProviderEvidenceStaysSilent() {
        // Provider ranks lane 2 (right-only arrows) active while the route goes straight:
        // a contradiction — no advice, no cue, no voice. Never guess.
        val conflict = listOf(
            lane("straight"),
            lane("straight"),
            lane("right", active = true),
        )
        assertNull(LaneGuidance.splitAdvice(conflict, ManeuverType.STRAIGHT))
        assertNull(LaneGuidance.splitCue(conflict, ManeuverType.STRAIGHT))
        // Same conflict against a fork movement: still silent, NOT direction-only.
        val forkConflict = listOf(
            lane("straight", active = true),
            lane("straight"),
            lane("straight"),
        )
        assertNull(LaneGuidance.splitAdvice(forkConflict, ManeuverType.FORK_RIGHT))
        assertNull(LaneGuidance.splitCue(forkConflict, ManeuverType.FORK_RIGHT),
            "conflicting ranked evidence suppresses even the direction-only fork cue")
        val tracker = LaneSplitTracker()
        val r = tracker.tick(split(1000.0, lanes = conflict), traveled = 900.0)
        assertEquals(split(1000.0, lanes = conflict), r.shown, "neutral arrows may show")
        assertFalse(r.speak, "conflict never speaks")
    }

    @Test
    fun directionOnlyForkCueWithoutInventedLanes() {
        // Verified FORK_RIGHT movement, but every lane serves it (no subset distinction):
        // direction-only cue, highlighted set stays empty, voice still fires exactly once.
        val lanes = listOf(lane("straight", "slight right"), lane("straight", "slight right"))
        assertNull(LaneGuidance.splitAdvice(lanes, ManeuverType.FORK_RIGHT))
        val cue = LaneGuidance.splitCue(lanes, ManeuverType.FORK_RIGHT)
        assertNotNull(cue)
        assertNull(cue.advice, "no lane subset is invented")
        assertEquals(ManeuverType.FORK_RIGHT, cue.directionOnlyMovement)
        assertEquals("Keep right at the fork", LaneGuidance.directionOnlySplitText(ManeuverType.FORK_RIGHT, czech = false))
        assertEquals("Držte se vpravo na rozvětvení", LaneGuidance.directionOnlySplitText(ManeuverType.FORK_RIGHT, czech = true))
        assertNull(LaneGuidance.directionOnlySplitText(ManeuverType.STRAIGHT, czech = false),
            "straight-through has no direction-only cue")

        val tracker = LaneSplitTracker()
        val s = split(1000.0, lanes = lanes, movement = ManeuverType.FORK_RIGHT)
        var r = tracker.tick(s, traveled = 850.0)
        assertEquals(s, r.shown); assertTrue(r.speak, "direction-only fork speaks once")
        r = tracker.tick(s, traveled = 870.0)
        assertFalse(r.speak)
    }

    // --- GPS-loss retirement (Carbon review fix 1) --------------------------------------------

    @Test
    fun gpsLossRetiresShownSplitImmediatelyEvenWhileStopped() {
        val tracker = LaneSplitTracker()
        val s = split(1000.0)
        var r = tracker.tick(s, traveled = 900.0, voice = false)
        assertEquals(s, r.shown)
        // Stopped + unreliable: the stopped freeze must NOT keep a stale cue on screen.
        r = tracker.tick(s, traveled = 900.0, speed = 0.0, reliable = false, voice = false)
        assertNull(r.shown, "GPS loss retires even a stabilised stopped split")
        assertFalse(r.speak)
        // Reliable again: the split reappears (fresh evidence recomputes it in Navigator).
        r = tracker.tick(s, traveled = 880.0, voice = false)
        assertEquals(s, r.shown)
    }

    // --- Localized spoken phrases (Carbon review fix 3) ---------------------------------------

    @Test
    fun spokenPhrasesAreFullyLocalizedInEnglishAndCzech() {
        assertEquals(
            "In 250 meters, use 2 left lanes",
            LaneGuidance.splitSpokenText(twoLeft, ManeuverType.STRAIGHT, 250.0, czech = false, englishDistance = "250 meters"),
        )
        assertEquals(
            "Za 250 metrů, použijte 2 levé pruhy",
            LaneGuidance.splitSpokenText(twoLeft, ManeuverType.STRAIGHT, 250.0, czech = true, englishDistance = "250 meters"),
        )
        // Direction-only fork in Czech grammar, lowercased after "Za …".
        val forkLanes = listOf(lane("straight", "slight right"), lane("straight", "slight right"))
        assertEquals(
            "Za 250 metrů, držte se vpravo na rozvětvení",
            LaneGuidance.splitSpokenText(forkLanes, ManeuverType.FORK_RIGHT, 250.0, czech = true, englishDistance = "250 meters"),
        )
        // No honest cue -> no phrase (conflicting evidence stays silent in both languages).
        val conflict = listOf(lane("straight"), lane("straight"), lane("right", active = true))
        assertNull(LaneGuidance.splitSpokenText(conflict, ManeuverType.STRAIGHT, 250.0, czech = true, englishDistance = "250 meters"))
    }

    @Test
    fun czechSpokenDistanceForms() {
        assertEquals("250 metrů", LaneGuidance.spokenDistanceCz(250.0))
        assertEquals("50 metrů", LaneGuidance.spokenDistanceCz(50.0))
        assertEquals("1 kilometr", LaneGuidance.spokenDistanceCz(1000.0))
        assertEquals("1,2 kilometru", LaneGuidance.spokenDistanceCz(1200.0))
        assertEquals("2,4 kilometru", LaneGuidance.spokenDistanceCz(2400.0))
        assertEquals("5 kilometrů", LaneGuidance.spokenDistanceCz(5000.0))
    }

    @Test
    fun absentCandidateWhileMovingRetiresTheSplit() {
        val tracker = LaneSplitTracker()
        val s = split(1000.0)
        var r = tracker.tick(s, traveled = 900.0, voice = false)
        assertEquals(s, r.shown)
        // Moving and the candidate vanishes (passed the evidence window): cue retires.
        r = tracker.tick(null, traveled = 920.0, voice = false)
        assertNull(r.shown)
    }
}
