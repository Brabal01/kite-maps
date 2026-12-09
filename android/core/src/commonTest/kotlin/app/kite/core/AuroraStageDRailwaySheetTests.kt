package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage D: a railway crossing is route context only, and only while guidance is actually running.
 * Geometry below is public street/rail layout, never a user trace.
 */
class AuroraStageDRailwaySheetTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun signal(id: Long, kind: RoadSignalKind, at: LatLng, along: Double? = null) =
        RoadSignal("osm:node:$id", kind, at, osmNodeId = id, alongMeters = along)

    private val eastWest = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
    private val onRoute = ll(49.5900, 17.2450)

    // 1. Classification stays honest and the two renderers share the same symbols.

    @Test
    fun crossingsShareTheSaltireBadgeWhileTheRailwaySignalStaysDistinct() {
        // Both crossing kinds draw the same saltire badge at the renderer, but keep distinct
        // stable ids, labels and rules; the railway mast is never reused as a crossing.
        assertEquals("signal-level-crossing", RoadSignalKind.LEVEL_CROSSING.icon)
        assertEquals("signal-railway-crossing", RoadSignalKind.RAILWAY_CROSSING.icon)
        assertEquals("signal-railway", RoadSignalKind.RAILWAY_SIGNAL.icon)
        assertEquals(3, setOf(
            RoadSignalKind.LEVEL_CROSSING.icon,
            RoadSignalKind.RAILWAY_CROSSING.icon,
            RoadSignalKind.RAILWAY_SIGNAL.icon,
        ).size)
        assertEquals("Railway level crossing", RoadSignalKind.LEVEL_CROSSING.label)
        assertEquals("Railway pedestrian crossing", RoadSignalKind.RAILWAY_CROSSING.label)
    }

    @Test
    fun browsePlanningAndPreviewShowNoSignalOverlayUntilGuidanceStarts() {
        val all = listOf(
            signal(1, RoadSignalKind.TRAFFIC_SIGNALS, onRoute),
            signal(2, RoadSignalKind.STOP_SIGN, onRoute),
            signal(3, RoadSignalKind.LEVEL_CROSSING, onRoute),
            signal(4, RoadSignalKind.PEDESTRIAN_CROSSING, onRoute),
            signal(5, RoadSignalKind.RAILWAY_CROSSING, onRoute),
            signal(6, RoadSignalKind.RAILWAY_SIGNAL, onRoute),
        )
        // Mode policy alone keeps only a driving road light outside a route; the renderer gate
        // is stricter: browse, search, route editor and preview show no signal symbols at all.
        assertEquals(
            listOf(RoadSignalKind.TRAFFIC_SIGNALS, RoadSignalKind.STOP_SIGN),
            Signals.forMode(all, null).map { it.kind },
        )
        val preview = Signals.selection(all, emptyList(), null, 16.0)
        assertEquals(6, preview.signals.size, "the generic selection API still describes the planned line")
        val apple = Signals.guidance(false, preview.signals, emptyList(), null, 16.0)
        val maplibre = Signals.guidance(false, preview.signals, emptyList(), null, 16.0)
        assertTrue(apple.signals.isEmpty())
        assertTrue(maplibre.signals.isEmpty())
        assertEquals(0, apple.total)
        assertEquals(0L, apple.revision)
    }

    @Test
    fun aDriveKeepsTheLevelCrossingButNeverThePedestrianOne() {
        assertEquals(
            listOf(RoadSignalKind.LEVEL_CROSSING),
            Signals.forMode(
                listOf(
                    signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute),
                    signal(2, RoadSignalKind.RAILWAY_CROSSING, onRoute),
                ),
                TravelMode.DRIVE,
            ).map { it.kind },
        )
    }

    @Test
    fun aWalkingRouteKeepsItsPedestrianCrossingAndLevelCrossingButNotDrivingStops() {
        val all = listOf(
            signal(1, RoadSignalKind.PEDESTRIAN_CROSSING, onRoute),
            signal(2, RoadSignalKind.LEVEL_CROSSING, onRoute),
            signal(3, RoadSignalKind.RAILWAY_CROSSING, onRoute),
            signal(4, RoadSignalKind.STOP_SIGN, onRoute),
            signal(5, RoadSignalKind.RAILWAY_SIGNAL, onRoute),
        )
        val walking = Signals.forMode(all, TravelMode.WALK).map { it.kind }
        assertEquals(
            listOf(RoadSignalKind.PEDESTRIAN_CROSSING, RoadSignalKind.LEVEL_CROSSING,
                RoadSignalKind.RAILWAY_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            walking,
            "the pedestrian crossing and level crossing remain, while a road STOP does not",
        )
        val driving = Signals.forMode(all, TravelMode.DRIVE).map { it.kind }
        assertTrue(RoadSignalKind.PEDESTRIAN_CROSSING !in driving)
        assertTrue(RoadSignalKind.STOP_SIGN in driving)
        assertTrue(RoadSignalKind.LEVEL_CROSSING in driving)
    }

    @Test
    fun railwaySignalIsSupplementalOnlyAtACrossingRelevantToTheMode() {
        val level = signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute)
        val pedestrianRail = signal(2, RoadSignalKind.RAILWAY_CROSSING, onRoute)
        val mast = signal(3, RoadSignalKind.RAILWAY_SIGNAL, onRoute)
        // A drive shows the level crossing and its mast, never a pedestrian rail crossing or a
        // bare train-facing mast beside a parallel track.
        assertEquals(
            listOf(RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            Signals.forMode(listOf(level, mast), TravelMode.DRIVE).map { it.kind },
        )
        assertTrue(
            Signals.forMode(listOf(pedestrianRail, mast), TravelMode.DRIVE).isEmpty(),
            "a pedestrian rail crossing is not driving context, so it must not summon its mast",
        )
        // Walking keeps both crossing kinds and the mast that belongs to each.
        assertEquals(
            listOf(RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            Signals.forMode(listOf(level, pedestrianRail, mast), TravelMode.WALK).map { it.kind },
        )
        // Browse/planning has no active crossing, so it has no supplemental railway mast either.
        assertTrue(Signals.forMode(listOf(mast), null).isEmpty())
    }

    @Test
    fun guidedWalkUsesOnlyAheadRouteCrossingsAndIgnoresViewportCopies() {
        val passed = signal(10, RoadSignalKind.PEDESTRIAN_CROSSING, onRoute, along = 100.0)
        val aheadLevel = signal(11, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 600.0)
        val aheadRail = signal(12, RoadSignalKind.RAILWAY_CROSSING, onRoute, along = 700.0)
        val aheadMast = signal(13, RoadSignalKind.RAILWAY_SIGNAL, onRoute, along = 710.0)
        val viewportCopy = signal(99, RoadSignalKind.PEDESTRIAN_CROSSING, onRoute)
        val bounds = SignalBounds(49.600, 17.260, 49.580, 17.240)
        val active = Signals.guidance(
            active = true,
            route = listOf(passed, aheadLevel, aheadRail, aheadMast),
            viewport = listOf(viewportCopy),
            bounds = bounds,
            zoom = 16.0,
            traveledMeters = 300.0,
        )
        assertEquals(
            listOf("osm:node:11", "osm:node:12", "osm:node:13"),
            active.signals.map { it.id },
            "a passed crossing and an unwrapped viewport copy never return in guided walking",
        )
        assertEquals(
            listOf(RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            Signals.forMode(active.signals, TravelMode.WALK).map { it.kind },
        )
        assertTrue(Signals.guidance(false, active.signals, listOf(viewportCopy), bounds, 16.0).signals.isEmpty())
    }

    @Test
    fun walkingAndCyclingKeepBothCrossingKinds() {
        for (mode in listOf(TravelMode.WALK, TravelMode.BIKE)) {
            assertEquals(
                listOf(RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_CROSSING),
                Signals.forMode(
                    listOf(
                        signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute),
                        signal(2, RoadSignalKind.RAILWAY_CROSSING, onRoute),
                    ),
                    mode,
                ).map { it.kind },
            )
        }
    }

    // 2. A crossing belongs to the active route only when the line really passes through it.

    @Test
    fun aPassedLevelCrossingOrAParallelViewportCopyIsNotShownAhead() {
        val passed = signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 100.0)
        val viewportCopy = signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute)
        val selection = Signals.selection(
            listOf(passed), listOf(viewportCopy), SignalBounds(49.60, 17.26, 49.58, 17.24), 16.0,
            traveledMeters = 200.0,
        )
        assertTrue(selection.signals.isEmpty(), "a passed crossing cannot return from the viewport copy")
    }

    @Test
    fun aPedestrianCrossingOnTheRouteIsWalkingContextOnly() {
        val node = Overpass.SignalNode(1, onRoute, RoadSignalKind.PEDESTRIAN_CROSSING)
        val road = listOf(ll(49.5900, 17.2440), ll(49.5900, 17.2460))
        val found = Overpass.signalsOnRoute(listOf(node), eastWest, wayLines = mapOf(1L to listOf(road)))
        assertEquals(listOf("osm:node:1"), found.map { it.id })
        assertEquals(RoadSignalKind.PEDESTRIAN_CROSSING, found.single().kind)
        assertEquals(1, Signals.forMode(found, TravelMode.WALK).size)
        assertTrue(Signals.forMode(found, TravelMode.DRIVE).isEmpty())
    }

    @Test
    fun aPedestrianCrossingMustBelongToAWayAlongTheWalkingRoute() {
        val crossingNode = Overpass.SignalNode(1, onRoute, RoadSignalKind.PEDESTRIAN_CROSSING)
        val crossStreet = listOf(ll(49.5895, 17.2450), ll(49.5905, 17.2450))
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(crossingNode), eastWest,
                wayLines = mapOf(1L to listOf(crossStreet)),
            ).isEmpty(),
            "a crossing on a cross street is not a traversal of our walking route",
        )
        // An overpass/underpass crosses the route at a steep angle; it is not the footway we walk on.
        val overpass = listOf(ll(49.5892, 17.2463), ll(49.5908, 17.2477))
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(2, ll(49.5900, 17.2470), RoadSignalKind.PEDESTRIAN_CROSSING)),
                eastWest,
                wayLines = mapOf(2L to listOf(overpass)),
            ).isEmpty(),
        )
        // The footway that actually crosses the road runs along the walking route and is kept.
        val footway = listOf(ll(49.5900, 17.2440), ll(49.5900, 17.2460))
        assertEquals(
            listOf("osm:node:1"),
            Overpass.signalsOnRoute(
                listOf(crossingNode), eastWest,
                wayLines = mapOf(1L to listOf(footway)),
            ).map { it.id },
        )
    }

    @Test
    fun aCrossingOnTheRoutedRoadIsKeptWithItsKilometrage() {
        val node = Overpass.SignalNode(1, onRoute, RoadSignalKind.LEVEL_CROSSING)
        val road = listOf(ll(49.5900, 17.2440), ll(49.5900, 17.2460))
        val found = Overpass.signalsOnRoute(
            listOf(node), eastWest,
            wayLines = mapOf(1L to listOf(road)),
        )
        assertEquals(listOf("osm:node:1"), found.map { it.id })
        assertEquals(360.4, found.single().alongMeters ?: 0.0, 1.0)
    }

    @Test
    fun aPerpendicularRailwayOrSideRoadIsNotARouteTraversal() {
        val node = Overpass.SignalNode(1, onRoute, RoadSignalKind.LEVEL_CROSSING)
        val crossingRail = listOf(ll(49.5895, 17.2450), ll(49.5905, 17.2450))
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(node), eastWest,
                wayLines = mapOf(1L to listOf(crossingRail)),
            ).isEmpty(),
        )
        // A parallel road 10 m away is not our carriageway, even though the node is inside the
        // plain distance corridor.
        val parallel = listOf(ll(49.59009, 17.2440), ll(49.59009, 17.2460))
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(2, ll(49.59009, 17.2450), RoadSignalKind.LEVEL_CROSSING)),
                eastWest,
                wayLines = mapOf(2L to listOf(parallel)),
            ).isEmpty(),
        )
    }

    @Test
    fun anEquallyCloseOppositeBranchDropsTheCrossing() {
        // East, north and back west: the crossing sits between the two carriageways.
        val loop = listOf(
            ll(49.5900, 17.2400), ll(49.5900, 17.2500), ll(49.5901, 17.2500), ll(49.5901, 17.2400),
        )
        val between = Overpass.SignalNode(3, ll(49.59005, 17.2450), RoadSignalKind.LEVEL_CROSSING)
        assertTrue(Overpass.signalsOnRoute(listOf(between), loop).isEmpty())
        // On one plain carriageway the same object is a real traversal.
        assertEquals(
            listOf("osm:node:3"),
            Overpass.signalsOnRoute(listOf(between), listOf(ll(49.59005, 17.2400), ll(49.59005, 17.2500)))
                .map { it.id },
        )
    }

    @Test
    fun withoutWayTopologyTheRouteProjectionIsStillTheAvailableEvidence() {
        val node = Overpass.SignalNode(1, onRoute, RoadSignalKind.LEVEL_CROSSING)
        assertEquals(
            listOf("osm:node:1"),
            Overpass.signalsOnRoute(listOf(node), eastWest).map { it.id },
        )
    }

    // 3. Only what is still ahead in this route revision is shown.

    @Test
    fun passedAndFarAheadCrossingsLeaveTheActiveSet() {
        val route = listOf(
            signal(1, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 100.0),
            signal(2, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 1_000.0),
            signal(3, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 4_000.0),
        )
        val shown = Signals.selection(route, emptyList(), null, 16.0, traveledMeters = 500.0)
        assertEquals(listOf("osm:node:2"), shown.signals.map { it.id })
        // The boundary is a real forward window, not the whole rest of the drive.
        assertEquals(
            listOf("osm:node:1", "osm:node:2"),
            Signals.selection(route, emptyList(), null, 16.0, traveledMeters = 0.0, lookaheadMeters = 2_500.0)
                .signals.map { it.id },
        )
    }

    @Test
    fun aRerouteStartsWithOnlyTheNewRoutesCrossings() {
        val old = listOf(signal(10, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 300.0))
        val rerouted = listOf(signal(11, RoadSignalKind.LEVEL_CROSSING, onRoute, along = 80.0))
        assertEquals(
            listOf("osm:node:10"),
            Signals.selection(old, emptyList(), null, 16.0, traveledMeters = 0.0).signals.map { it.id },
        )
        assertEquals(
            listOf("osm:node:11"),
            Signals.selection(rerouted, emptyList(), null, 16.0, traveledMeters = 0.0).signals.map { it.id },
        )
    }

    // 4. Sheet policy is live-height-driven, clipped and never target-detent-driven.

    @Test
    fun previewAndSheetClearancesStayInsideTheSafeArea() {
        assertEquals("", PreviewLayout.destinationLabel("Dropped pin", previewing = true))
        assertTrue(PreviewLayout.HEADER_MAX_LINES >= 2)
        assertTrue(PreviewLayout.INSTRUCTION_MAX_LINES >= 3)
        assertTrue(PreviewLayout.MIN_TOUCH_TARGET_DP >= 44)
        assertFalse(PreviewLayout.speedBadgeVisible(following = false))
        assertFalse(PreviewLayout.sideRailVisible(following = false))
    }

    @Test
    fun sheetBandsFollowTheActualHeightAndNotTheTargetDetent() {
        val min = 96f
        val peek = 230f
        val full = 800f
        assertEquals(SheetRevealPhase.MINIMUM, SheetReveal.phase(96f, min, peek, full))
        assertEquals(SheetRevealPhase.MINIMUM, SheetReveal.phase(104f, min, peek, full))
        assertEquals(SheetRevealPhase.COMPACT, SheetReveal.phase(105f, min, peek, full))
        assertEquals(SheetRevealPhase.COMPACT, SheetReveal.phase(238f, min, peek, full))
        assertEquals(SheetRevealPhase.MEDIUM, SheetReveal.phase(239f, min, peek, full))
        assertEquals(SheetRevealPhase.MEDIUM, SheetReveal.phase(791f, min, peek, full))
        assertEquals(SheetRevealPhase.EXPANDED, SheetReveal.phase(792f, min, peek, full))
        assertFalse(SheetReveal.showsMinimumAction(SheetRevealPhase.COMPACT))
        assertTrue(SheetReveal.showsMinimumAction(SheetRevealPhase.MINIMUM))
    }

    @Test
    fun bodyRevealUsesLiveRoomAndClipsWhatDoesNotFit() {
        assertFalse(SheetReveal.showsBody(119f, 96f))
        assertTrue(SheetReveal.showsBody(120.1f, 96f))
        // A short sheet with a tall header has no body viewport, not a negative one.
        assertEquals(0f, SheetReveal.bodyViewportDp(140f, 180f))
        assertEquals(40f, SheetReveal.bodyViewportDp(180f, 140f))
        // At half height the body is already scrollable; it does not wait for FULL.
        assertEquals(64f, SheetReveal.bodyViewportDp(260f, 196f))
    }

    @Test
    fun contentFractionIsMonotonicAndBounded() {
        assertEquals(0f, SheetReveal.contentFraction(96f, 96f, 800f))
        assertEquals(0f, SheetReveal.contentFraction(40f, 96f, 800f))
        assertEquals(1f, SheetReveal.contentFraction(800f, 96f, 800f))
        assertEquals(1f, SheetReveal.contentFraction(900f, 96f, 800f))
        val a = SheetReveal.contentFraction(300f, 96f, 800f)
        val b = SheetReveal.contentFraction(500f, 96f, 800f)
        assertTrue(b > a)
    }
}
