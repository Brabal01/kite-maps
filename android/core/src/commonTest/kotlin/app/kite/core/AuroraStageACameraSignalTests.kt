package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage A regressions for the field reports:
 * - Olomouc Hodolany/Holická showed dense orange "cameras"; they were railway signals and
 *   crossings returned by the shared viewport query and classified as SPEED.
 * - signals must load anywhere from OSM, not from an Olomouc-only source;
 * - active drive must not show the opposite approach, a side street or a passed junction;
 * - lane strips must belong to the maneuver's own approach.
 *
 * Coordinates below are public street geometry / public OSM node positions, never a user trace.
 */
class AuroraStageACameraSignalTests {
    private fun b(s: String) = s.encodeToByteArray()
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private val mixed = """
    {"elements":[
      {"type":"node","id":101,"lat":49.5865,"lon":17.2735,"tags":{"highway":"speed_camera","maxspeed":"50","direction":"90"}},
      {"type":"node","id":102,"lat":49.5866,"lon":17.2736,"tags":{"surveillance:type":"ALPR","manufacturer":"Flock Safety"}},
      {"type":"node","id":103,"lat":49.5867,"lon":17.2737,"tags":{"highway":"traffic_signals"}},
      {"type":"node","id":104,"lat":49.5868,"lon":17.2738,"tags":{"railway":"signal"}},
      {"type":"node","id":105,"lat":49.5869,"lon":17.2739,"tags":{"railway":"level_crossing"}},
      {"type":"node","id":106,"lat":49.5870,"lon":17.2740,"tags":{"railway":"crossing"}},
      {"type":"node","id":107,"lat":49.5871,"lon":17.2741,"tags":{"highway":"give_way"}},
      {"type":"way","id":108,"lat":49.5872,"lon":17.2742,"tags":{"highway":"residential","maxspeed":"50"}},
      {"type":"node","id":109,"lat":49.5873,"lon":17.2743,"tags":{"man_made":"surveillance","camera:type":"traffic_enforcement_camera"}},
      {"type":"node","id":101,"lat":49.5865,"lon":17.2735,"tags":{"highway":"speed_camera","maxspeed":"50","direction":"90"}}
    ]}
    """.trimIndent()

    @Test
    fun mixedFixtureKeepsOnlyPositiveCameras() {
        val elements = Json.obj(b(mixed))?.get("elements").asMaps().orEmpty()
        // Baseline classifier: every coordinate-bearing element except a traffic light.
        val before = elements.count { e ->
            e["lat"].num() != null && e["lon"].num() != null && e.tags()["highway"] != "traffic_signals"
        }
        val cams = Overpass.parse(b(mixed)).orEmpty()
        val signals = Overpass.parseSignalNodes(b(mixed))
        assertEquals(9, before)
        assertEquals(2, cams.size)
        assertEquals(listOf(101L, 102L), cams.map { it.id })
        assertEquals(listOf(RoadCamera.Kind.SPEED, RoadCamera.Kind.PLATE), cams.map { it.kind })
        assertEquals(listOf(true, true), cams.map { it.active })
        assertEquals(listOf(90.0), cams[0].directions)
        assertEquals("Flock Safety", cams[1].operatorName)
        assertEquals(0, cams.count { it.id in setOf(103L, 104L, 105L, 106L, 107L, 108L, 109L) })
        assertEquals(4, signals.size)
        assertEquals(
            setOf(RoadSignalKind.TRAFFIC_SIGNALS, RoadSignalKind.RAILWAY_SIGNAL,
                RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_CROSSING),
            signals.map { it.kind }.toSet(),
        )
    }

    @Test
    fun noSignalOrCrossingCanProduceAVoiceWarning() {
        val cams = Overpass.parse(b(mixed)).orEmpty()
        val line = listOf(ll(49.5865, 17.2730), ll(49.5865, 17.2742))
        val placed = CameraAlerts.project(cams, line)
        val warnable = CameraAlerts.warnable(placed)
        assertEquals(setOf(101L, 102L), warnable.map { it.camera.id }.toSet())
        val due = CameraAlerts.due(warnable.map { it.along }, 0.0, 20.0, emptySet())
        assertNotNull(due)
        assertEquals(101L, warnable[due].camera.id)
        // The signal node compared with its exact position would have been the old false alert.
        assertTrue(cams.none { it.location.distanceTo(ll(49.5867, 17.2737)) < 1.0 })
    }

    @Test
    fun aSignalOrCrossingNodeNeverBecomesACameraEvenWithAnAlprTag() {
        val json = """
        {"elements":[
          {"type":"node","id":1,"lat":49.59,"lon":17.25,"tags":{"highway":"traffic_signals","surveillance:type":"ALPR"}},
          {"type":"node","id":2,"lat":49.59,"lon":17.25,"tags":{"railway":"level_crossing","surveillance:type":"ALPR"}},
          {"type":"node","id":3,"lat":49.59,"lon":17.25,"tags":{"highway":"stop","surveillance:type":"ALPR"}},
          {"type":"node","id":4,"lat":49.59,"lon":17.25,"tags":{"highway":"crossing","surveillance:type":"ALPR"}}
        ]}
        """.trimIndent()
        assertTrue(Overpass.parse(b(json)).orEmpty().isEmpty())
        assertEquals(4, Overpass.parseSignalNodes(b(json)).size)
    }

    @Test
    fun inactiveCameraStaysVisibleButOutsideGuidance() {
        val json = """
        {"elements":[
          {"type":"node","id":1,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","active":"no"}},
          {"type":"node","id":2,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","active":"yes"}},
          {"type":"node","id":3,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","disused":"yes"}},
          {"type":"node","id":4,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","maxspeed":"70 mph"}}
        ]}
        """.trimIndent()
        val cams = Overpass.parse(b(json)).orEmpty()
        assertEquals(4, cams.size)
        assertEquals(listOf(false, true, false, true), cams.map { it.active })
        val line = listOf(ll(50.9, -1.31), ll(50.9, -1.29))
        val warnable = CameraAlerts.warnable(CameraAlerts.project(cams, line))
        assertEquals(listOf(2L, 4L), warnable.map { it.camera.id })
        assertEquals(0, CameraAlerts.due(warnable.map { it.along }, 400.0, 60.0, emptySet()))
    }

    @Test
    fun duplicatesFoldByProviderIdButOppositeCamerasSurvive() {
        val json = """
        {"elements":[
          {"type":"node","id":1,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","direction":"90"}},
          {"type":"node","id":1,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","direction":"90"}},
          {"type":"node","id":2,"lat":50.9,"lon":-1.3,"tags":{"highway":"speed_camera","direction":"270"}}
        ]}
        """.trimIndent()
        val cams = Overpass.parse(b(json)).orEmpty()
        assertEquals(listOf(1L, 2L), cams.map { it.id })
        assertEquals(listOf(listOf(90.0), listOf(270.0)), cams.map { it.directions })
    }

    @Test
    fun directionTagsAreResolvedAgainstTheirOsmWay() {
        val data = """
        {"elements":[
          {"type":"node","id":1,"lat":49.5900,"lon":17.2420,
           "tags":{"highway":"traffic_signals","traffic_signals:direction":"forward"}},
          {"type":"node","id":2,"lat":49.5900,"lon":17.2430,
           "tags":{"highway":"traffic_signals","direction":"backward"}},
          {"type":"node","id":3,"lat":49.5900,"lon":17.2440,
           "tags":{"highway":"traffic_signals","traffic_signals:direction":"left"}},
          {"type":"way","id":99,"nodes":[10,1,2,3,11],
           "geometry":[{"lat":49.5900,"lon":17.2400},{"lat":49.5900,"lon":17.2420},
                       {"lat":49.5900,"lon":17.2430},{"lat":49.5900,"lon":17.2440},
                       {"lat":49.5900,"lon":17.2500}]}
        ]}
        """.trimIndent()
        val parsed = Overpass.parseSignalNodes(b(data))
        assertEquals(listOf("forward", "backward", "left"), parsed.map { it.directionTag })
        val bearings = Overpass.signalWayBearings(b(data))
        assertEquals(90.0, bearings[1L]?.firstOrNull() ?: Double.NaN, 1.0)
        assertEquals(90.0, bearings[2L]?.firstOrNull() ?: Double.NaN, 1.0)
        assertEquals(90.0, bearings[3L]?.firstOrNull() ?: Double.NaN, 1.0)
        val lines = Overpass.signalWayLines(b(data))
        assertEquals(5, lines[1L]?.firstOrNull()?.size)
        assertEquals(5, lines[2L]?.firstOrNull()?.size)
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        // Both are on a way drawn eastwards: forward is our way, backward is the opposite one,
        // and an unrecognised directional value is too ambiguous for active guidance.
        assertEquals(listOf("osm:node:1"), Overpass.signalsOnRoute(parsed, line, bearings).map { it.id })
    }

    @Test
    fun anEarlyNearTermSignalSurvivesALaterPartialRouteReply() {
        val early = RoadSignal("osm:node:1", RoadSignalKind.TRAFFIC_SIGNALS, ll(49.5900, 17.2420), alongMeters = 120.0)
        val far = RoadSignal("osm:node:9", RoadSignalKind.LEVEL_CROSSING, ll(49.5900, 17.3000), alongMeters = 9_000.0)
        assertEquals(listOf(early), Signals.mergeSignals(listOf(early), emptyList()),
            "a short route keeps its only exact signal when no wider reply exists yet")
        val partial = Signals.mergeSignals(listOf(early), listOf(far))
        assertEquals(listOf("osm:node:1", "osm:node:9"), partial.map { it.id },
            "a later partial full-route answer cannot erase the early near-term object")
        val updated = early.copy(location = ll(49.59001, 17.24201), alongMeters = 121.0)
        val replaced = Signals.mergeSignals(listOf(early, far), listOf(updated))
        assertEquals(2, replaced.size)
        assertEquals(121.0, replaced.first { it.id == early.id }.alongMeters)
        assertEquals(listOf("osm:node:9"), Signals.mergeSignals(listOf(early), listOf(far))
            .filter { it.id != early.id }.map { it.id })
    }

    @Test
    fun aSameDirectionLightOffsetFromTheLaneCentrelineStillNeedsItsOwnRoadTopology() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val ourWay = listOf(ll(49.5900, 17.2390), ll(49.5900, 17.2510))
        val sideWay = listOf(ll(49.5890, 17.2450), ll(49.5910, 17.2450))
        val parallelWay = listOf(ll(49.5902, 17.2390), ll(49.5902, 17.2510))
        // ~22 m north of the route centreline: a stop line mapped at the kerb, not a side road.
        val wide = ll(49.59020, 17.2450)
        val near = ll(49.59010, 17.2450)
        val bearing = mapOf(1L to listOf(90.0), 2L to listOf(90.0), 3L to listOf(90.0), 4L to listOf(90.0))
        assertEquals(
            listOf("osm:node:1"),
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(1, wide, directionTag = "forward")),
                line, bearing, mapOf(1L to listOf(ourWay)),
            ).map { it.id },
            "the wider band is allowed only when the signal's own parent way runs along this route",
        )
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(2, wide, directionTag = "forward")),
                line, bearing,
            ).isEmpty(),
            "without topology the strict 16 m corridor remains",
        )
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(3, wide, directionTag = "forward")),
                line, bearing, mapOf(3L to listOf(sideWay)),
            ).isEmpty(),
            "a parent side street cannot buy the wider band",
        )
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(4, wide, directionTag = "backward")),
                line, bearing, mapOf(4L to listOf(ourWay)),
            ).isEmpty(),
            "an opposite-approach light stays out even with the right parent way",
        )
        assertEquals(
            listOf("osm:node:5"),
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(5, near)), line,
            ).map { it.id },
            "an undirected light inside the strict corridor is still accepted",
        )
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(6, ll(49.59025, 17.2450))),
                line, bearing, mapOf(6L to listOf(ourWay)),
            ).isEmpty(),
            "the wider band ends before 24 m",
        )
        assertTrue(
            Overpass.signalsOnRoute(
                listOf(Overpass.SignalNode(7, wide)),
                line, emptyMap(), mapOf(7L to listOf(parallelWay)),
            ).isEmpty(),
            "a parallel carriageway at the same offset is not our road",
        )
    }

    @Test
    fun stopSignsRequirePositiveDirectionEvidenceAndHonourAnExplicitAllWayStop() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val nodes = listOf(
            Overpass.SignalNode(1, ll(49.5900, 17.2420), RoadSignalKind.STOP_SIGN, directionTag = "forward"),
            Overpass.SignalNode(2, ll(49.5900, 17.2430), RoadSignalKind.STOP_SIGN, directionTag = "backward"),
            Overpass.SignalNode(3, ll(49.5900, 17.2440), RoadSignalKind.STOP_SIGN, directionTag = "backward", stopAll = true),
            Overpass.SignalNode(4, ll(49.5900, 17.2450), RoadSignalKind.STOP_SIGN),
            Overpass.SignalNode(5, ll(49.5900, 17.2460), RoadSignalKind.STOP_SIGN, directionTag = "forward"),
            Overpass.SignalNode(6, ll(49.5900, 17.2470), RoadSignalKind.STOP_SIGN, facing = 270.0),
            Overpass.SignalNode(7, ll(49.5900, 17.2480), RoadSignalKind.STOP_SIGN, facing = 90.0),
            Overpass.SignalNode(8, ll(49.5900, 17.2490), RoadSignalKind.STOP_SIGN, directionTag = "both"),
        )
        val bearings = mapOf(
            1L to listOf(90.0), 2L to listOf(90.0), 3L to listOf(90.0), 5L to listOf(90.0),
        )
        val ourWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val sideWay = listOf(ll(49.5890, 17.2460), ll(49.5910, 17.2460))
        val wayLines = mapOf(1L to listOf(ourWay), 2L to listOf(ourWay), 3L to listOf(ourWay), 5L to listOf(sideWay))
        val found = Overpass.signalsOnRoute(nodes, line, bearings, wayLines)
        assertEquals(listOf("osm:node:1", "osm:node:3", "osm:node:6", "osm:node:8"), found.map { it.id },
            "bare, backward-only, opposite-facing or side-street STOPs are not proven to govern us; " +
                "forward, all-way, matching-facing and explicit both stay")
        assertEquals(setOf(RoadSignalKind.STOP_SIGN), found.map { it.kind }.toSet())
        // A STOP is a road-driving sign, never a pedestrian route cue.
        assertEquals(4, Signals.forMode(found, TravelMode.DRIVE).size)
        assertTrue(Signals.forMode(found, TravelMode.WALK).isEmpty())
    }

    @Test
    fun signalWaysDoNotBecomeSpeedLimitEvidenceWithoutMaxspeed() {
        val json = """
        {"elements":[
          {"type":"way","id":1,"tags":{"highway":"residential","maxspeed":"50"},
           "nodes":[10,11],"geometry":[{"lat":49.59,"lon":17.24},{"lat":49.59,"lon":17.25}]},
          {"type":"way","id":2,"tags":{"highway":"residential"},
           "nodes":[11,12],"geometry":[{"lat":49.59,"lon":17.25},{"lat":49.59,"lon":17.26}]}
        ]}
        """.trimIndent()
        assertEquals(listOf(1L), Overpass.parseWays(b(json)).map { it.id })
    }

    @Test
    fun globalQueryHasNoCityBindingAndAsksForEverySignalKind() {
        val q = Overpass.query("(49.58,17.26,49.60,17.28)", speed = true, plate = true, signals = true)
        assertTrue(q.contains("traffic_signals"))
        assertTrue(q.contains("highway\"=\"stop"))
        assertTrue(q.contains("highway\"=\"crossing"))
        assertTrue(q.contains("level_crossing"))
        assertTrue(q.contains("railway\"=\"crossing"))
        assertTrue(q.contains("railway\"=\"signal"))
        assertTrue(q.contains("speed_camera"))
        assertTrue(q.contains("surveillance:type"))
        assertFalse(q.contains("Olomouc", ignoreCase = true))
        assertFalse(q.contains("Hodolany", ignoreCase = true))
    }

    @Test
    fun signalsWorkInOlomoucSecondCzechCityAndAbroad() {
        // Public OSM nodes: Olomouc (Horní náměstí), Brno (Nové sady), Vienna (Wiedner Hauptstr.).
        val olomouc = Overpass.SignalNode(2611150358, ll(49.5917076, 17.2494348))
        val brno = Overpass.SignalNode(25308435, ll(49.1962896, 16.6037517))
        val vienna = Overpass.SignalNode(33182965, ll(48.2035914, 16.3703259))
        val all = listOf(olomouc, brno, vienna).map(Signals::fromNode)
        val views = listOf(
            SignalBounds(49.5950, 17.2550, 49.5880, 17.2450) to Signals.id(olomouc.id, olomouc.kind, olomouc.at),
            SignalBounds(49.2000, 16.6100, 49.1920, 16.6000) to Signals.id(brno.id, brno.kind, brno.at),
            SignalBounds(48.2100, 16.3800, 48.1950, 16.3550) to Signals.id(vienna.id, vienna.kind, vienna.at),
        )
        for ((bounds, id) in views) {
            val selection = Signals.selection(emptyList<RoadSignal>(), all, bounds, 16.0, center = null)
            assertEquals(listOf(id), selection.signals.map { it.id })
            assertEquals(1, selection.inViewport)
        }
        assertEquals(3, Signals.selection(emptyList<RoadSignal>(), all, null, 16.0, center = null).signals.size)
    }

    @Test
    fun zoomChangesDensityOnlyThroughAKnownCapAndRevealsMoreWhenCloser() {
        val many = (0 until 200).map { i ->
            Signals.fromNode(Overpass.SignalNode(10_000L + i, ll(49.5800 + (i % 20) * 0.0002, 17.2400 + (i / 20) * 0.0002)))
        }
        val bounds = SignalBounds(49.605, 17.265, 49.575, 17.235)
        val z14 = Signals.selection(emptyList(), many, bounds, 14.0, center = ll(49.59, 17.25))
        val z145 = Signals.selection(emptyList(), many, bounds, 14.5, center = ll(49.59, 17.25))
        val z155 = Signals.selection(emptyList(), many, bounds, 15.5, center = ll(49.59, 17.25))
        val z17 = Signals.selection(emptyList(), many, bounds, 17.0, center = ll(49.59, 17.25))
        assertEquals(60, z14.signals.size)
        assertEquals(90, z145.signals.size)
        assertEquals(120, z155.signals.size)
        assertEquals(120, z17.signals.size)
        assertEquals(140, z14.dropped)
        assertEquals(80, z155.dropped)
        assertTrue(Signals.selection(emptyList(), many, bounds, 13.99).signals.isEmpty())
        assertEquals(2, Signals.selection(emptyList(), many, bounds, 16.0, limit = 2).signals.size)
    }

    @Test
    fun panKeepsTheOldSetUntilANewValidAnswerArrives() {
        val store = SignalViewportStore()
        val olomouc = Signals.fromNode(Overpass.SignalNode(2611150358, ll(49.5917076, 17.2494348)))
        store.merge(listOf(olomouc))
        val brnoBounds = SignalBounds(49.2000, 16.6100, 49.1920, 16.6000)
        // A failed/empty refresh for a different box does not erase the previous viewport.
        store.reconcile(brnoBounds, emptyList())
        assertEquals(listOf(olomouc.id), store.all().map { it.id })
        val brno = Signals.fromNode(Overpass.SignalNode(25308435, ll(49.1962896, 16.6037517)))
        store.reconcile(brnoBounds, listOf(brno))
        assertEquals(setOf(olomouc.id, brno.id), store.all().map { it.id }.toSet())
        assertTrue(Signals.selection(emptyList(), store.all(), brnoBounds, 16.0).signals.map { it.id } == listOf(brno.id))
    }

    @Test
    fun activeDriveRejectsOppositeSideStreetAndUnprovableDirections() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val signals = listOf(
            Overpass.SignalNode(1, ll(49.5900, 17.2420)),                                   // no claim: ours
            Overpass.SignalNode(2, ll(49.5900, 17.2430), facing = 90.0),                    // faces east: controls west
            Overpass.SignalNode(3, ll(49.5900, 17.2440), facing = 270.0),                   // faces west: controls east
            Overpass.SignalNode(4, ll(49.5900, 17.2450), directionTag = "backward"),        // no way bearing
            Overpass.SignalNode(5, ll(49.5900, 17.2460), directionTag = "forward"),         // way runs east
            Overpass.SignalNode(6, ll(49.5900, 17.2470), directionTag = "forward"),         // way runs west
            Overpass.SignalNode(7, ll(49.5902, 17.2480)),                                   // side street ~22 m
            Overpass.SignalNode(8, ll(49.5900, 17.2485), RoadSignalKind.LEVEL_CROSSING),
            Overpass.SignalNode(9, ll(49.5900, 17.2490), RoadSignalKind.RAILWAY_SIGNAL),
        )
        val bearings = mapOf(5L to listOf(90.0), 6L to listOf(270.0))
        val onRoute = Overpass.signalsOnRoute(signals, line, bearings)
        assertEquals(listOf("osm:node:1", "osm:node:3", "osm:node:5", "osm:node:8", "osm:node:9"), onRoute.map { it.id })
        assertEquals(
            setOf(RoadSignalKind.TRAFFIC_SIGNALS, RoadSignalKind.LEVEL_CROSSING, RoadSignalKind.RAILWAY_SIGNAL),
            onRoute.map { it.kind }.toSet(),
        )
    }

    @Test
    fun aSideStreetOrParallelRoadSignalIsNotOnOurRoad() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val junction = Overpass.SignalNode(30, ll(49.5900, 17.2450))
        val onOurRoad = Overpass.SignalNode(31, ll(49.5900, 17.2460))
        val parallel = Overpass.SignalNode(32, ll(49.59009, 17.2470))
        val sideWay = listOf(ll(49.5890, 17.2450), ll(49.5910, 17.2450))
        val ourWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val parallelWay = listOf(ll(49.59009, 17.2400), ll(49.59009, 17.2500))
        val wayLines = mapOf(
            30L to listOf(sideWay),
            31L to listOf(ourWay),
            32L to listOf(parallelWay),
        )
        assertEquals(
            listOf("osm:node:31"),
            Overpass.signalsOnRoute(listOf(junction, onOurRoad, parallel), line, wayLines = wayLines).map { it.id },
        )
    }

    @Test
    fun aParallelBranchIsNotDecidedByDistanceAlone() {
        // Out east, 11 m north, and back west: the signal between both carriageways is ambiguous.
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500), ll(49.5901, 17.2500), ll(49.5901, 17.2400))
        val middle = Overpass.SignalNode(20, ll(49.59005, 17.2450))
        assertTrue(Overpass.signalsOnRoute(listOf(middle), line).isEmpty())
        // The same object on a single carriageway is accepted.
        val straight = listOf(ll(49.59005, 17.2400), ll(49.59005, 17.2500))
        assertEquals(listOf("osm:node:20"), Overpass.signalsOnRoute(listOf(middle), straight).map { it.id })
    }

    @Test
    fun aPassedSignalDoesNotComeBackFromTheViewportCopy() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val behind = RoadSignal("osm:node:1", RoadSignalKind.TRAFFIC_SIGNALS, ll(49.5900, 17.2420), osmNodeId = 1, alongMeters = 150.0)
        val ahead = RoadSignal("osm:node:2", RoadSignalKind.TRAFFIC_SIGNALS, ll(49.5900, 17.2480), osmNodeId = 2, alongMeters = 600.0)
        val viewportBehind = behind.copy(alongMeters = null)
        val bounds = SignalBounds(49.600, 17.260, 49.580, 17.240)
        val all = Signals.selection(listOf(behind, ahead), listOf(viewportBehind), bounds, 16.0, traveledMeters = 300.0)
        assertEquals(listOf("osm:node:2"), all.signals.map { it.id })
        // Without active drive the same viewport object is still available in free map mode.
        val free = Signals.selection(listOf(behind, ahead), listOf(viewportBehind), bounds, 16.0)
        assertEquals(setOf("osm:node:1", "osm:node:2"), free.signals.map { it.id }.toSet())
        assertTrue(Overpass.signalsOnRoute(listOf(Overpass.SignalNode(1, ll(49.59, 17.242))), line).isNotEmpty())
        assertNull(CameraAlerts.due(emptyList(), 0.0, 20.0, emptySet()))
    }

    @Test
    fun lanesBelongOnlyToTheirOwnManeuverApproach() {
        val lanes = listOf(Lane(listOf("left"), true), Lane(listOf("straight"), false))
        val approach = Maneuver(ManeuverType.TURN_LEFT, "Turn left", ll(49.59, 17.242), 120.0, 0.0, road = "A").apply {
            this.lanes = lanes
            lanesAt = 120.0
        }
        assertEquals(2, approach.usableLanes.size)
        // A later junction inherits no strip, even if a caller copied the old list by mistake.
        val later = Maneuver(ManeuverType.TURN_RIGHT, "Turn right", ll(49.59, 17.247), 380.0, 0.0, road = "B").apply {
            this.lanes = lanes
            lanesAt = 120.0
        }
        assertTrue(later.usableLanes.isEmpty())
        val roundabout = Maneuver(ManeuverType.ROUNDABOUT, "Enter the roundabout", ll(49.59, 17.249), 500.0, 0.0, exit = 2)
        assertTrue(roundabout.usableLanes.isEmpty())
    }

    @Test
    fun anUnknownLaneDirectionIsNeutralNotAnInventedArrow() {
        val step = Json.obj(
            """{"intersections":[{"lanes":[{"valid":false},{"indications":[],"valid":true}]}]}""",
        )!!
        val lanes = OSRM.lanes(step)
        assertEquals(2, lanes.size)
        assertTrue(lanes[0].indications.isEmpty())
        assertTrue(lanes[1].indications.isEmpty())
    }

    @Test
    fun twoCloseStepsCopyLanesOnlyForTheSameRealTurn() {
        val first = Maneuver(ManeuverType.TURN_LEFT, "Turn left", ll(49.59, 17.242), 120.0, 0.0, road = "A").apply {
            lanes = listOf(Lane(listOf("left"), true), Lane(listOf("straight"), false))
            lanesAt = 120.0
        }
        val sameTurn = Maneuver(ManeuverType.TURN_LEFT, "Turn left onto A", ll(49.59, 17.2421), 128.0, 0.0, road = "A")
        val secondTurn = Maneuver(ManeuverType.TURN_LEFT, "Turn left onto B", ll(49.59, 17.245), 380.0, 0.0, road = "B")
        val steps = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", ll(49.59, 17.240), 0.0, 120.0),
            first, sameTurn, secondTurn,
            Maneuver(ManeuverType.ARRIVE, "You have arrived", ll(49.59, 17.250), 500.0, 0.0),
        )
        StepMerge.tidy(steps)
        // 8 m apart, same side and road: one real turn, the lanes and their approach move with it.
        assertEquals(2, sameTurn.lanes.size)
        assertEquals(120.0, sameTurn.lanesAt)
        assertEquals(2, sameTurn.usableLanes.size)
        // 260 m later this is a different maneuver: no borrowed strip.
        assertTrue(secondTurn.lanes.isEmpty())
        assertTrue(secondTurn.usableLanes.isEmpty())
    }
}
