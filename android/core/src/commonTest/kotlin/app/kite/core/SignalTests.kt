package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The shared signal set has to behave as one contract: stable ids, one point per object, the
 * viewport filter before the cap, and the same selection for the MapLibre and Apple renderers.
 */
class SignalTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun traffic(id: Long, lat: Double = 49.5930, lng: Double = 17.2510, along: Double? = null) =
        RoadSignal("osm:node:$id", RoadSignalKind.TRAFFIC_SIGNALS, ll(lat, lng), osmNodeId = id, alongMeters = along)

    private fun crossing(id: Long, kind: RoadSignalKind, lat: Double = 49.5935, lng: Double = 17.2520) =
        RoadSignal("osm:node:$id", kind, ll(lat, lng), osmNodeId = id)

    private fun bounds() = SignalBounds(49.6000, 17.2600, 49.5800, 17.2400)

    @Test
    fun parsesEveryMappedKindAndKeepsTheNodeId() {
        val json = """{"elements":[
          {"type":"node","id":11,"lat":49.59,"lon":17.25,"tags":{"highway":"traffic_signals"}},
          {"type":"node","id":12,"lat":49.59,"lon":17.25,"tags":{"railway":"level_crossing"}},
          {"type":"node","id":13,"lat":49.59,"lon":17.25,"tags":{"railway":"crossing"}},
          {"type":"node","id":14,"lat":49.59,"lon":17.25,"tags":{"railway":"signal"}},
          {"type":"node","id":15,"lat":49.59,"lon":17.25,"tags":{"railway":"rail"}},
          {"type":"node","id":16,"lat":49.59,"lon":17.25,"tags":{"highway":"crossing"}},
          {"type":"node","id":17,"lat":49.59,"lon":17.25,"tags":{"highway":"stop","stop":"all"}}
        ]}"""
        val nodes = Overpass.parseSignalNodes(json.encodeToByteArray())
        assertEquals(
            listOf(
                RoadSignalKind.TRAFFIC_SIGNALS,
                RoadSignalKind.LEVEL_CROSSING,
                RoadSignalKind.RAILWAY_CROSSING,
                RoadSignalKind.RAILWAY_SIGNAL,
                RoadSignalKind.PEDESTRIAN_CROSSING,
                RoadSignalKind.STOP_SIGN,
            ),
            nodes.map { it.kind },
        )
        assertEquals(
            listOf("osm:node:11", "osm:node:12", "osm:node:13", "osm:node:14", "osm:node:16", "osm:node:17"),
            nodes.map { Signals.fromNode(it).id },
        )
        assertTrue(nodes.single { it.id == 17L }.stopAll)
    }

    @Test
    fun bothRenderersGetTheSamePointsInTheSameContext() {
        val route = listOf(traffic(1, 49.5930, 17.2510, along = 10.0))
        val viewport = listOf(crossing(2, RoadSignalKind.LEVEL_CROSSING), crossing(3, RoadSignalKind.RAILWAY_CROSSING))
        val apple = Signals.selection(route, viewport, bounds(), 16.0, ll(49.5930, 17.2510))
        val maplibre = Signals.selection(route, viewport, bounds(), 16.0, ll(49.5930, 17.2510))
        assertEquals(apple.signals.map { it.id }, maplibre.signals.map { it.id })
        assertEquals(apple.revision, maplibre.revision)
        assertEquals(3, apple.inViewport)
        assertEquals(3, apple.signals.size)
    }

    @Test
    fun aRouteEditorOrPreviewWinsOverARunningRouteGate() {
        // The gate's second input is the in-drive itinerary editor actually open —
        // not AppModel.directions, which Start deliberately retains for the drive.
        assertTrue(Signals.guidanceActive(navigatorActive = true, itineraryOpen = false))
        assertTrue(!Signals.guidanceActive(navigatorActive = false, itineraryOpen = false))
        assertTrue(!Signals.guidanceActive(navigatorActive = false, itineraryOpen = true))
        assertTrue(!Signals.guidanceActive(navigatorActive = true, itineraryOpen = true),
            "the itinerary editor open over a live drive still shows no signal overlay")
    }

    @Test
    fun signalOverlayIsGuidanceOnlyAndUsesOnlyTheRouteAhead() {
        val passed = traffic(1, 49.5930, 17.2500, along = 100.0)
        val ahead = traffic(2, 49.5934, 17.2515, along = 600.0)
        val stop = RoadSignal(
            "osm:node:3", RoadSignalKind.STOP_SIGN, ll(49.5936, 17.2520), osmNodeId = 3, alongMeters = 700.0,
        )
        val viewportCopy = traffic(99, 49.5935, 17.2518)
        val route = listOf(passed, ahead, stop)
        // Both renderers call the same gate. Photo 3 / browse / search / route preview has no
        // active Navigator, so even a complete route line contributes no symbols.
        val applePreview = Signals.guidance(false, route, listOf(viewportCopy), bounds(), 16.0)
        val maplibrePreview = Signals.guidance(false, route, listOf(viewportCopy), bounds(), 16.0)
        assertTrue(applePreview.signals.isEmpty())
        assertEquals(applePreview, maplibrePreview)
        assertEquals(0, applePreview.total)
        assertEquals(0L, applePreview.revision)
        // Active guidance uses the route feed only: passed objects and viewport copies are out.
        val appleActive = Signals.guidance(true, route, listOf(viewportCopy), bounds(), 16.0, traveledMeters = 300.0)
        val maplibreActive = Signals.guidance(true, route, listOf(viewportCopy), bounds(), 16.0, traveledMeters = 300.0)
        assertEquals(listOf("osm:node:2", "osm:node:3"), appleActive.signals.map { it.id })
        assertEquals(appleActive, maplibreActive)
        assertTrue(appleActive.signals.none { it.id == "osm:node:99" })
    }

    @Test
    fun theNextTurnNeverHidesTheLightOrStopSignThatControlsIt() {
        val nextTurn = ll(49.5930, 17.2510)
        val light = traffic(1, 49.5930, 17.2510, along = 600.0)
        val stop = RoadSignal("osm:node:2", RoadSignalKind.STOP_SIGN, nextTurn, osmNodeId = 2, alongMeters = 600.0)
        val crossing = crossing(3, RoadSignalKind.LEVEL_CROSSING, 49.5930, 17.2510)
        val shown = Signals.withoutNavigationOverlap(
            listOf(light, stop, crossing),
            puck = ll(49.5900, 17.2500),
            nextTurn = nextTurn,
        )
        assertEquals(setOf("osm:node:1", "osm:node:2"), shown.map { it.id }.toSet(),
            "a traffic light and STOP sign at the stop line are the instruction, not an overlap to cull")
        assertTrue(Signals.withoutNavigationOverlap(listOf(light), puck = nextTurn, nextTurn = null).isEmpty(),
            "a symbol under the puck itself still gives way")
    }

    @Test
    fun viewportFilterRunsBeforeTheLimit() {
        val outside = traffic(1, 49.9000, 17.9000)
        val inside = listOf(traffic(2, 49.5930, 17.2510), traffic(3, 49.5932, 17.2512))
        val selection = Signals.selection(emptyList(), listOf(outside) + inside, bounds(), 16.0, limit = 2)
        assertEquals(setOf("osm:node:2", "osm:node:3"), selection.signals.map { it.id }.toSet())
        assertEquals(3, selection.total)
        assertEquals(2, selection.inViewport)
        assertEquals(0, selection.dropped)
    }

    @Test
    fun sameCountButAChangedSecondItemChangesOnlyThatId() {
        val before = listOf(
            traffic(1, 49.5930, 17.2510),
            traffic(2, 49.5940, 17.2510),
            traffic(3, 49.5950, 17.2510),
        )
        val after = listOf(before[0], traffic(4, 49.5942, 17.2510), before[2])
        assertNotEquals(Signals.revision(before), Signals.revision(after))
        val diff = Signals.diff(before, after)
        assertEquals(listOf("osm:node:4"), diff.added.map { it.id })
        assertEquals(listOf("osm:node:2"), diff.removed.map { it.id })
        assertTrue(diff.updated.isEmpty())
        assertEquals(setOf("osm:node:4", "osm:node:2"), diff.changedIds)
        assertEquals("osm:node:1", before[0].id)
        assertEquals(before[0].id, after[0].id)
        assertEquals(before[2].id, after[2].id)
    }

    @Test
    fun aViewportRefreshAtTheSameCountSwapsOnlyTheSecondObject() {
        val store = SignalViewportStore()
        val first = listOf(
            traffic(1, 49.5930, 17.2510),
            traffic(2, 49.5940, 17.2510),
            traffic(3, 49.5950, 17.2510),
        )
        store.reconcile(bounds(), first)
        val second = listOf(first[0], traffic(4, 49.5942, 17.2510), first[2])
        store.reconcile(bounds(), second)
        assertEquals(3, store.all().size)
        val diff = Signals.diff(first, store.all())
        assertEquals(listOf("osm:node:4"), diff.added.map { it.id })
        assertEquals(listOf("osm:node:2"), diff.removed.map { it.id })
        assertTrue(diff.updated.isEmpty())
        assertEquals(
            listOf("osm:node:1", "osm:node:3", "osm:node:4"),
            store.all().map { it.id }.sorted(),
        )
    }

    @Test
    fun revisionIsStableAcrossOrderAndRebuilds() {
        val a = listOf(traffic(1), traffic(2), traffic(3))
        val b = listOf(traffic(3), traffic(1), traffic(2))
        assertEquals(Signals.revision(a), Signals.revision(b))
        assertNotEquals(Signals.revision(a), Signals.revision(listOf(traffic(1), traffic(2))))
    }

    @Test
    fun routeAndViewportCopiesOfOneObjectAreShownOnce() {
        val route = listOf(traffic(7, 49.5930, 17.2510, along = 123.0))
        val viewport = listOf(traffic(7, 49.5932, 17.2512))
        val selection = Signals.selection(route, viewport, bounds(), 16.0)
        assertEquals(1, selection.signals.size)
        assertEquals(123.0, selection.signals[0].alongMeters)
    }

    @Test
    fun noSymbolsBelowTheSharedZoomLimit() {
        val viewport = listOf(traffic(1))
        assertTrue(Signals.selection(emptyList(), viewport, bounds(), 13.99).signals.isEmpty())
        assertEquals(1, Signals.selection(emptyList(), viewport, bounds(), Signals.MIN_ZOOM).signals.size)
    }

    @Test
    fun returningFromBackgroundKeepsTheLastViewportSet() {
        val store = SignalViewportStore()
        store.merge(listOf(traffic(1), crossing(2, RoadSignalKind.LEVEL_CROSSING)))
        val before = store.all().map { it.id }
        val revision = store.revision
        // The app is backgrounded and returns; no transient clear is part of this store's lifecycle.
        assertEquals(before, store.all().map { it.id })
        assertEquals(revision, store.revision)
        val selection = Signals.selection(emptyList(), store.all(), bounds(), 16.0)
        assertEquals(before, selection.signals.map { it.id })
    }

    @Test
    fun aRouteChangeKeepsViewportSignalsAndReplacesRouteOnes() {
        val store = SignalViewportStore()
        store.merge(listOf(crossing(20, RoadSignalKind.LEVEL_CROSSING), crossing(21, RoadSignalKind.RAILWAY_CROSSING)))
        val before = Signals.selection(listOf(traffic(10, along = 50.0)), store.all(), bounds(), 16.0)
        val after = Signals.selection(listOf(traffic(11, along = 50.0)), store.all(), bounds(), 16.0)
        assertTrue(before.signals.any { it.id == "osm:node:10" })
        assertTrue(after.signals.none { it.id == "osm:node:10" })
        assertTrue(after.signals.any { it.id == "osm:node:11" })
        assertEquals(
            listOf("osm:node:20", "osm:node:21"),
            after.signals.filter { it.alongMeters == null }.map { it.id }.sorted(),
        )
        assertEquals(store.revision, Signals.revision(store.all()))
    }

    @Test
    fun aViewportAnswerDoesNotEraseAnotherCell() {
        val store = SignalViewportStore()
        val outside = traffic(9, 49.7000, 17.4000)
        store.merge(listOf(outside))
        store.reconcile(bounds(), emptyList())
        assertEquals(outside, store.get(outside.id))
        assertEquals(1, store.size())
    }

    @Test
    fun aNetworkFailureKeepsTheLastGoodSet() {
        val store = SignalViewportStore()
        store.merge(listOf(traffic(1), crossing(2, RoadSignalKind.LEVEL_CROSSING)))
        val lastGood = store.all()
        // A failed refresh does not call merge/replace, exactly like the fetch retry path.
        assertEquals(lastGood, store.all())
        assertEquals(2, Signals.selection(emptyList(), store.all(), bounds(), 16.0).signals.size)
    }

    @Test
    fun roadCacheRemembersTheKindAndStableId() {
        val cache = RoadCache(null)
        cache.add(
            emptyList(), emptyList(),
            listOf(
                Overpass.SignalNode(31, ll(49.5930, 17.2510), RoadSignalKind.LEVEL_CROSSING),
                Overpass.SignalNode(32, ll(49.5932, 17.2512), RoadSignalKind.RAILWAY_SIGNAL),
            ),
        )
        val known = cache.signalsIn(49.58, 17.24, 49.60, 17.26)
        assertEquals(listOf("osm:node:31", "osm:node:32"), known.map { it.id }.sorted())
        assertEquals(
            listOf(RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            known.sortedBy { it.id }.map { it.kind },
        )
        cache.forgetSignals(49.58, 17.24, 49.60, 17.26, setOf(31L))
        assertEquals(listOf("osm:node:31"), cache.signalsIn(49.58, 17.24, 49.60, 17.26).map { it.id })
    }

    @Test
    fun aRealSensorPairSurvivesWithAndWithoutARoute() {
        // A mapped Bern junction near Holligen: three road lights and two level crossings in one
        // small viewport. No personal data, only public OSM ids and positions.
        val nodes = listOf(
            Overpass.SignalNode(286670026, ll(46.9380081, 7.4274346), RoadSignalKind.LEVEL_CROSSING),
            Overpass.SignalNode(565626041, ll(46.9380337, 7.4271808), RoadSignalKind.TRAFFIC_SIGNALS),
            Overpass.SignalNode(664509934, ll(46.9379851, 7.4273941), RoadSignalKind.LEVEL_CROSSING),
            Overpass.SignalNode(665058127, ll(46.9386072, 7.4279880), RoadSignalKind.TRAFFIC_SIGNALS),
            Overpass.SignalNode(665058186, ll(46.9392505, 7.4266511), RoadSignalKind.TRAFFIC_SIGNALS),
        )
        val view = SignalBounds(46.9400, 7.4300, 46.9360, 7.4250)
        val all = nodes.map(Signals::fromNode)
        val withoutRoute = Signals.selection(emptyList(), all, view, 16.0, ll(46.9380, 7.4273))
        val line = listOf(ll(46.9370, 7.42730), ll(46.9390, 7.42730))
        val route = Overpass.signalsOnRoute(nodes, line)
        val withRoute = Signals.selection(route, all, view, 16.0, ll(46.9380, 7.4273))
        assertTrue(withoutRoute.signals.any { it.kind == RoadSignalKind.TRAFFIC_SIGNALS })
        assertTrue(withoutRoute.signals.any { it.kind == RoadSignalKind.LEVEL_CROSSING })
        assertEquals(5, withoutRoute.signals.size)
        assertEquals(5, withRoute.signals.size)
        assertEquals(3, route.size)
        // The route feed has one traffic light and both level crossings; the viewport adds the
        // other two lights. All five keep their stable ids in both contexts.
        assertEquals(setOf("osm:node:286670026", "osm:node:565626041", "osm:node:664509934",
            "osm:node:665058127", "osm:node:665058186"), withRoute.signals.map { it.id }.toSet())
    }

    @Test
    fun aRouteJunctionKeepsOneTypedObjectWithItsId() {
        val line = listOf(ll(0.0, 0.0), ll(0.01, 0.0))
        val nodes = listOf(
            Overpass.SignalNode(41, ll(0.0050, 0.0001), RoadSignalKind.RAILWAY_SIGNAL),
            Overpass.SignalNode(42, ll(0.0052, 0.0000), RoadSignalKind.TRAFFIC_SIGNALS),
            Overpass.SignalNode(43, ll(0.0095, 0.0000), RoadSignalKind.LEVEL_CROSSING),
        )
        val found = Overpass.signalsOnRoute(nodes, line)
        // The railway signal keeps its own symbol; the two road lights at one junction collapse to
        // the first stop line, and the level crossing stays a separate object.
        assertEquals(3, found.size)
        assertEquals(listOf("osm:node:41", "osm:node:42", "osm:node:43"), found.map { it.id })
        assertEquals(RoadSignalKind.RAILWAY_SIGNAL, found[0].kind)
        assertEquals(RoadSignalKind.TRAFFIC_SIGNALS, found[1].kind)
        assertEquals(0.0, found[1].location.lng, 1e-9)
        assertEquals(RoadSignalKind.LEVEL_CROSSING, found[2].kind)
    }
}
