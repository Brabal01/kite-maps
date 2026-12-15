package app.kite.core

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Stage K (owner Partyzánská report): Valhalla instructions drawn on the smooth Apple
 * basemap geometry. Fixtures mirror AuroraStageBAppleGuideTests (east/left/right/left
 * synthetic corridors, ±4 m jitter on the Valhalla side): alignment must keep 100% of
 * Valhalla words/lanes/exits while the polyline becomes Apple's, and must fail closed
 * to the untouched Valhalla route whenever the corridors differ.
 */
class StageKValhallaAppleAlignmentTests {

    private fun p(east: Int, north: Int) = LatLng(north / 110_540.0, east / 111_320.0)

    private val corners = listOf(p(0, 0), p(600, 0), p(600, 600), p(1400, 600), p(1400, 1200))
    private val corners2 = listOf(p(0, 0), p(0, 600), p(600, 600), p(600, 1200), p(1400, 1200))

    private data class Spec(val type: ManeuverType, val text: String, val corner: Int, val exit: Int? = null)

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
        mode: TravelMode = TravelMode.DRIVE,
        pts: List<LatLng> = corners,
        jitter: Boolean = false,
        seconds: Double = 300.0,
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
        maneuvers.sortBy { it.alongMeters }
        for (i in 0 until maneuvers.size - 1) {
            maneuvers[i].distanceMeters = maneuvers[i + 1].alongMeters - maneuvers[i].alongMeters
        }
        return Route(
            mode = mode,
            polyline = line,
            distanceMeters = cum.last(),
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = "Way",
            maneuvers = maneuvers,
            source = source,
        )
    }

    private fun specs1(prefix: String) = listOf(
        Spec(ManeuverType.DEPART, "Head east on $prefix", 0),
        Spec(ManeuverType.TURN_LEFT, "Turn left onto B Street", 1),
        Spec(ManeuverType.TURN_RIGHT, "Turn right onto C Street", 2),
        Spec(ManeuverType.TURN_LEFT, "Turn left onto D Street", 3),
        Spec(ManeuverType.ARRIVE, "You have arrived", 4),
    )

    private fun specs2(prefix: String) = listOf(
        Spec(ManeuverType.DEPART, "Head north on $prefix", 0),
        Spec(ManeuverType.TURN_RIGHT, "Turn right onto B Street", 1),
        Spec(ManeuverType.TURN_LEFT, "Turn left onto C Street", 2),
        Spec(ManeuverType.TURN_RIGHT, "Turn right onto D Street", 3),
        Spec(ManeuverType.ARRIVE, "You have arrived", 4),
    )

    private fun apple1() = route("apple", specs1("Apple Way"), seconds = 321.0)
    private fun valhalla1() = route("valhalla", specs1("A Street"), jitter = true, seconds = 999.0)
    private fun apple2() = route("apple", specs2("Apple Way"), pts = corners2, seconds = 322.0)
    private fun valhalla2() = route("valhalla", specs2("A Street"), pts = corners2, jitter = true, seconds = 998.0)

    @Test fun driveAlignmentKeepsValhallaWordsOnAppleGeometry() {
        val apple = apple1()
        val valhalla = valhalla1()
        val aligned = AppleValhallaGuide.alignValhallaToApple(listOf(valhalla), listOf(apple)).single()

        assertEquals(apple.polyline, aligned.polyline, "drawn line is exactly the smooth Apple road line")
        assertNotEquals(valhalla.polyline, aligned.polyline)
        assertEquals(valhalla.id, aligned.id)
        assertEquals(999.0, aligned.typicalSeconds, "Valhalla ETA basis kept, not Apple's")
        assertEquals("valhalla", aligned.guidanceSource)
        assertFalse(aligned.guidanceBundle)
        // 100% Valhalla instructions/lanes survive; positions remapped monotonically.
        assertEquals(valhalla.maneuvers.map { it.type }, aligned.maneuvers.map { it.type })
        assertEquals(valhalla.maneuvers.map { it.instruction }, aligned.maneuvers.map { it.instruction })
        val lefts = aligned.maneuvers.filter { it.type == ManeuverType.TURN_LEFT }
        assertTrue(lefts.all { it.lanes.isNotEmpty() && it.lanesAt == it.alongMeters }, "lanes kept, lanesAt remapped")
        val alongs = aligned.maneuvers.map { it.alongMeters }
        assertTrue(alongs.zipWithNext().all { (a, b) -> b >= a }, "alongMeters monotone on Apple geometry")
        assertTrue(aligned.maneuvers.all { it.distanceMeters >= 0.0 })
        val total = Geo.cumulative(apple.polyline).last()
        assertEquals(total, aligned.maneuvers.map { it.distanceMeters }.sum(), 1e-6)
    }

    @Test fun walkAlignmentKeepsValhallaWordsWhilePublicVerifyStaysDriveOnly() {
        val appleWalk = route("apple", specs1("Apple Way"), mode = TravelMode.WALK, seconds = 900.0)
        val valhallaWalk = route("valhalla", specs1("A Street"), mode = TravelMode.WALK, jitter = true, seconds = 950.0)

        // Public contract unchanged: walking candidates are UNSUPPORTED through verify().
        assertFalse(AppleValhallaGuide.verify(appleWalk, valhallaWalk).accepted)

        val aligned = AppleValhallaGuide.alignValhallaToApple(listOf(valhallaWalk), listOf(appleWalk)).single()
        assertEquals(appleWalk.polyline, aligned.polyline)
        assertEquals(950.0, aligned.typicalSeconds)
        assertEquals("valhalla", aligned.guidanceSource)
        assertEquals(valhallaWalk.maneuvers.map { it.instruction }, aligned.maneuvers.map { it.instruction })
    }

    @Test fun differentCorridorFailsClosedToUntouchedValhalla() {
        val apple = apple1()
        val shiftedPts = corners.map { LatLng(it.lat + 200.0 / 110_540.0, it.lng) }
        val otherStreet = route("valhalla", specs1("Other Street"), pts = shiftedPts, jitter = true, seconds = 999.0)
        val result = AppleValhallaGuide.alignValhallaToApple(listOf(otherStreet), listOf(apple)).single()
        assertEquals(otherStreet, result, "unproven corridor returns the original Valhalla route unchanged")
        assertEquals(otherStreet.polyline, result.polyline)

        // No Apple routes at all: also untouched.
        val solo = AppleValhallaGuide.alignValhallaToApple(listOf(otherStreet), emptyList()).single()
        assertEquals(otherStreet, solo)
    }

    @Test fun crossPairingMatchesEachValhallaToItsOwnAppleGeometry() {
        val v1 = valhalla1()
        val v2 = valhalla2()
        val a1 = apple1()
        val a2 = apple2()
        val aligned = AppleValhallaGuide.alignValhallaToApple(listOf(v1, v2), listOf(a2, a1))
        assertEquals(2, aligned.size)
        assertEquals(a1.polyline, aligned[0].polyline, "v1 aligns to a1 despite list order")
        assertEquals(a2.polyline, aligned[1].polyline, "v2 aligns to a2 despite list order")
        assertEquals(v1.id, aligned[0].id)
        assertEquals(v2.id, aligned[1].id)
    }

    @Test fun guidedRoutesPairsAppleWithSecondCandidate() {
        val apple = apple1()
        val wrong = route(
            "valhalla", specs1("Wrong Street"),
            pts = corners.map { LatLng(it.lat + 200.0 / 110_540.0, it.lng) },
            jitter = true, seconds = 555.0,
        )
        val good = valhalla1()
        val guided = AppleValhallaGuide.guidedRoutes(listOf(apple), listOf(wrong, good))
        val only = guided.single()
        assertEquals(good.maneuvers.map { it.instruction }, only.maneuvers.map { it.instruction })
        assertEquals(apple.polyline, only.polyline)
        assertEquals("valhalla", only.guidanceSource)

        // No candidate verifies: index-0 falls back to the coherent first bundle whole.
        val fallback = AppleValhallaGuide.guidedRoutes(listOf(apple), listOf(wrong)).single()
        assertEquals(wrong.polyline, fallback.polyline)
        assertTrue(fallback.guidanceBundle)
    }

    @Test fun roundaboutExitSurvivesAlignment() {
        fun roundaboutSpecs(prefix: String) = listOf(
            Spec(ManeuverType.DEPART, "Head east on $prefix", 0),
            Spec(ManeuverType.TURN_LEFT, "Turn left onto B Street", 1),
            Spec(ManeuverType.ROUNDABOUT, "At the roundabout, take exit 2", 2, exit = 2),
            Spec(ManeuverType.TURN_LEFT, "Turn left onto D Street", 3),
            Spec(ManeuverType.ARRIVE, "You have arrived", 4),
        )
        val apple = route("apple", roundaboutSpecs("Apple Way"))
        val valhalla = route("valhalla", roundaboutSpecs("A Street"), jitter = true, seconds = 999.0)
        val aligned = AppleValhallaGuide.alignValhallaToApple(listOf(valhalla), listOf(apple)).single()
        val roundabout = aligned.maneuvers.first { it.type == ManeuverType.ROUNDABOUT }
        assertEquals(2, roundabout.exit, "Valhalla roundabout exit count preserved")
        assertEquals(apple.polyline, aligned.polyline)
    }

    private class CountingApple : NativeRouteProvider {
        var calls = 0
            private set
        override fun supports(mode: TravelMode): Boolean = true
        override fun supportsAvoid(avoidHighways: Boolean, avoidTolls: Boolean): Boolean = true
        override fun supportsAvoidOptions(): Boolean = true
        override suspend fun routes(
            a: LatLng, b: LatLng, mode: TravelMode, via: List<LatLng>, alternatives: Boolean, heading: Double?,
            avoidHighways: Boolean, avoidTolls: Boolean,
        ): Directions.Result? {
            calls++
            return null
        }
    }

    @Test fun maplibreValhallaPathNeverCallsAppleProvider() = runBlocking {
        val previous = NativeRouteProviders.apple
        val fake = CountingApple()
        try {
            NativeRouteProviders.apple = fake
            // Bounded: the Valhalla HTTP attempt may fail/time out in this environment —
            // the contract under test is only that Apple is never consulted.
            withTimeoutOrNull(30_000L) {
                Directions.routes(
                    LatLng(50.0, 14.0), LatLng(50.1, 14.1), TravelMode.DRIVE,
                    router = RouterChoice.VALHALLA, allowApple = false,
                )
            }
            assertEquals(0, fake.calls, "allowApple=false (MapLibre) must never query Apple")
        } finally {
            NativeRouteProviders.apple = previous
        }
    }
}
