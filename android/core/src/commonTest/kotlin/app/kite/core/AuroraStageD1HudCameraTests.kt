package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage D-1 (D1/D3/D4/D5). Deterministic replays for HUD priority and puck clearance,
 * camera-owner/heading behaviour, the unified return flight, and traveled/upcoming
 * route stability across stopped/creeping/bend/roundabout/reroute sequences.
 * D2 lane-split behaviour is exercised only as a coexistence check — untouched.
 */
class AuroraStageD1HudCameraTests {
    private fun sig(
        lat: Double, lng: Double, zoom: Double = 15.0, bearing: Double = 90.0,
        tilt: Double = 50.0, top: Float = 100f, bottom: Float = 170f,
    ) = ReturnFlight.Sig(LatLng(lat, lng), zoom, bearing, tilt, top, bottom)

    private fun laneManeuver(): Maneuver {
        val lanes = listOf(
            Lane(listOf("left"), valid = true),
            Lane(listOf("straight"), valid = true, active = true),
            Lane(listOf("straight", "right"), valid = true),
        )
        return Maneuver(
            ManeuverType.TURN_LEFT, "Turn left", LatLng(51.5, -0.12), 100.0, 50.0,
            lanes = lanes, lanesAt = 100.0,
        )
    }

    // ---- D1 HUD priority ----

    @Test
    fun urgentLanesAndGpsSurviveTightViewWhileEverySecondarySheds() {
        val tight = NavHudPriority.notices(
            heightDp = 568f, fontScale = 1f,
            hasLanes = true, hasUrgentAlert = true, hasGpsNotice = true,
            hasRisk = true, hasJam = true, hasAlsoAhead = true,
            hasRerouting = true, hasVoiceMissing = true,
        )
        assertTrue(HudNotice.MANEUVER in tight)
        assertTrue(HudNotice.LANES in tight)
        assertTrue(HudNotice.URGENT_ALERT in tight)
        assertTrue(HudNotice.GPS_NOTICE in tight)
        for (secondary in listOf(
            HudNotice.THEN, HudNotice.RISK, HudNotice.JAM,
            HudNotice.ALSO_AHEAD, HudNotice.REROUTING, HudNotice.VOICE_MISSING,
        )) {
            assertFalse(secondary in tight, "$secondary must shed on a tight view")
        }
        assertFalse(NavHudPriority.secondaryVisible(568f, 1f))
        assertTrue(NavHudPriority.secondaryVisible(844f, 1f))
        assertFalse(NavHudPriority.secondaryVisible(844f, 1.5f), "large text is tight too")
    }

    @Test
    fun everyNoticeSurvivesWhenThereIsRoom() {
        val roomy = NavHudPriority.notices(
            heightDp = 844f, fontScale = 1f,
            hasLanes = true, hasUrgentAlert = false, hasGpsNotice = true,
            hasRisk = true, hasJam = true, hasAlsoAhead = true,
            hasRerouting = true, hasVoiceMissing = true, hasOffline = true,
        )
        assertEquals(HudNotice.entries.toSet() - HudNotice.URGENT_ALERT, roomy)
        // Absent evidence never invents a notice, even with room.
        val bare = NavHudPriority.notices(
            heightDp = 844f, fontScale = 1f,
            hasLanes = false, hasUrgentAlert = false, hasGpsNotice = false,
        )
        assertEquals(setOf(HudNotice.MANEUVER, HudNotice.THEN), bare)
    }

    @Test
    fun iPhone14UrgentAlertShedsLowestSecondariesEvenWhenRoomy() {
        // 844pt is not tight, but an active camera/hazard alert must dominate: the
        // voice-missing row, risk chip and congestion line yield even here, while
        // Then / also-ahead / rerouting survive a roomy view.
        val n = NavHudPriority.notices(
            heightDp = 844f, fontScale = 1f,
            hasLanes = true, hasUrgentAlert = true, hasGpsNotice = true,
            hasRisk = true, hasJam = true, hasAlsoAhead = true,
            hasRerouting = true, hasVoiceMissing = true,
        )
        assertTrue(HudNotice.MANEUVER in n)
        assertTrue(HudNotice.LANES in n)
        assertTrue(HudNotice.URGENT_ALERT in n)
        assertTrue(HudNotice.GPS_NOTICE in n)
        assertTrue(HudNotice.THEN in n, "Then survives a roomy urgent-alert view")
        assertTrue(HudNotice.ALSO_AHEAD in n)
        assertTrue(HudNotice.REROUTING in n)
        assertFalse(HudNotice.VOICE_MISSING in n, "voice-missing yields to the urgent alert")
        assertFalse(HudNotice.RISK in n, "risk chip yields to the urgent alert")
        assertFalse(HudNotice.JAM in n, "congestion line yields to the urgent alert")
    }

    @Test
    fun approvedD2LaneStripCoexistsWithShedThenRow() {
        val maneuver = laneManeuver()
        val strip = LaneGuidance.hudStrip(maneuver, 100.0, TravelMode.DRIVE)
        assertNotNull(strip, "verified provider lanes must still produce the D2 strip")
        val tight = NavHudPriority.notices(
            heightDp = 600f, fontScale = 1f,
            hasLanes = strip != null, hasUrgentAlert = false, hasGpsNotice = false,
        )
        assertTrue(HudNotice.LANES in tight, "lane strip survives a tight view")
        assertFalse(HudNotice.THEN in tight, "Then row sheds first")
        // D2 split advice on the same evidence is unchanged.
        assertNotNull(LaneGuidance.splitAdvice(strip, ManeuverType.STRAIGHT))
    }

    @Test
    fun puckClearsHeaderAndPanelAcrossPortraitAndLandscapeSizes() {
        // Widths 320–430pt portrait and their landscape swaps (height = the other axis).
        val sizes = listOf(
            320f to 568f, 375f to 667f, 390f to 844f, 393f to 852f, 430f to 932f,
            568f to 320f, 667f to 375f, 844f to 390f, 852f to 393f, 932f to 430f,
        )
        val headers = listOf(0f, 120f, 180f, 240f, 300f)
        val panels = listOf(111f, 170f)
        for ((_, h) in sizes) for (header in headers) for (panel in panels) {
            val anchor = NavHudLayout.anchor(h, panel, headerHeightDp = header)
            val puckTop = anchor.centerY - NavHudLayout.PUCK_HALF_DP
            val puckBottom = anchor.centerY + NavHudLayout.PUCK_HALF_DP
            val freeBottom = h - panel
            val feasible = header + panel + 2f * (NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP) <= h
            if (feasible) {
                assertTrue(
                    puckTop >= header + NavHudLayout.PANEL_CLEARANCE_DP - 0.01f,
                    "puck top $puckTop must clear header $header at h=$h panel=$panel",
                )
            }
            // The panel clearance is never traded away, feasible or not.
            assertTrue(
                puckBottom <= freeBottom - NavHudLayout.PANEL_CLEARANCE_DP + 0.01f,
                "puck bottom $puckBottom must clear panel at h=$h panel=$panel header=$header",
            )
            assertTrue(anchor.topPadding >= 0f && anchor.bottomPadding == panel)
        }
        // The realistic mandatory stack (banner + lanes + urgent alert, secondaries shed)
        // fits with both clearances on the smallest portrait phones.
        for ((_, h) in listOf(320f to 568f, 375f to 667f)) {
            val anchor = NavHudLayout.anchor(h, 111f, headerHeightDp = 248f)
            assertTrue(anchor.centerY - NavHudLayout.PUCK_HALF_DP >= 248f + NavHudLayout.PANEL_CLEARANCE_DP - 0.01f)
            assertTrue(anchor.centerY + NavHudLayout.PUCK_HALF_DP <= h - 111f - NavHudLayout.PANEL_CLEARANCE_DP + 0.01f)
        }
    }

    // ---- D3 camera owner + heading ----

    @Test
    fun manualPanOwnsTheCameraUntilAnExplicitNewIntent() {
        val gate = CameraIntentGate()
        val follow = gate.request(CameraOwner.FOLLOW)
        assertTrue(gate.isCurrent(follow))
        // Manual pan takes ownership; the follow ticket is dead forever.
        val manual = gate.request(CameraOwner.MANUAL)
        assertEquals(CameraOwner.MANUAL, gate.owner)
        assertFalse(gate.isCurrent(follow))
        assertTrue(gate.isCurrent(manual))
        // A renderer/layout invalidation voids deferred commands but keeps ownership:
        // a stale follow command must not resurrect and snap the manual view.
        gate.invalidate()
        assertEquals(CameraOwner.MANUAL, gate.owner)
        assertFalse(gate.isCurrent(manual))
        assertFalse(gate.isCurrent(follow))
        // Only an explicit new follow request (recenter) reclaims the camera.
        val refollow = gate.request(CameraOwner.FOLLOW)
        assertTrue(gate.isCurrent(refollow))
        assertFalse(gate.isCurrent(manual))
    }

    @Test
    fun drivePolicyCloseViewScalesWithSpeedAndApproachStaysMonotonic() {
        val stopped = DriveCameraPolicy().view("k", speed = 0.0, toNextAction = 50.0, nextType = ManeuverType.TURN_LEFT)
        val urban = DriveCameraPolicy().view("k", speed = 13.4, toNextAction = 50.0, nextType = ManeuverType.TURN_LEFT)
        val motorway = DriveCameraPolicy().view("k", speed = 27.8, toNextAction = 50.0, nextType = ManeuverType.TURN_LEFT)
        assertTrue(motorway.across > urban.across, "faster approach keeps more look-ahead room: ${motorway.across} vs ${urban.across}")
        assertTrue(urban.across >= stopped.across - 0.01)
        for (v in listOf(stopped, urban, motorway)) {
            assertTrue(v.across in DriveCameraPolicy.MIN_ACROSS..DriveCameraPolicy.MAX_ACROSS)
            assertTrue(v.pitch in 0.0..55.0)
        }
        // Full approach at motorway speed: never widens, bounded steps (glide owns easing).
        val policy = DriveCameraPolicy()
        var last = Double.MAX_VALUE
        var d = 4000.0
        while (d >= 0.0) {
            val v = policy.view("k2", speed = 27.8, toNextAction = d, nextType = ManeuverType.TURN_LEFT)
            assertTrue(v.across <= last + 0.01, "widened at d=$d: ${v.across} > $last")
            last = v.across
            d -= 25.0
        }
        assertTrue(last <= 460.0, "motorway close view at the junction: $last")
    }

    @Test
    fun puckHeadingAndPositionHoldWhenStoppedAndCreeping() {
        val line = (0..100).map { LatLng(0.0, it * 0.0001) } // eastbound, ~11.1 m steps, ~1.1 km
        fun fix(along: Double, speed: Double, course: Double, accuracy: Double = 20.0) = PuckFix(
            lat = 0.0, lng = 0.0, accuracyMeters = accuracy, speedMps = speed,
            courseDeg = course, ageSeconds = 0.0, alongMeters = along,
            offRoute = false, offsetMeters = 5.0, routeBearingDeg = 90.0,
        )
        // Stopped at a light: alternating nonsense courses and ±3 m jitter must not move
        // the displayed puck or its bearing once the stop anchor is accepted.
        val stopped = PuckMotion()
        stopped.push(line, fix(500.0, 0.0, 180.0), TravelMode.DRIVE, nowSeconds = 0.0, jump = true)
        stopped.push(line, fix(503.0, 0.0, 0.0), TravelMode.DRIVE, nowSeconds = 1.0, jump = false)
        val heldCoord = stopped.displayedCoord
        val heldBearing = stopped.displayedBearing
        assertEquals(90.0, heldBearing, 0.01)
        for ((i, along) in listOf(498.0, 502.0, 499.0, 501.0).withIndex()) {
            stopped.push(line, fix(along, 0.0, if (i % 2 == 0) 270.0 else 45.0), TravelMode.DRIVE, nowSeconds = 2.0 + i, jump = false)
            val frame = stopped.advance(2.0 + i, 0.5, TravelMode.DRIVE)
            assertEquals(heldBearing, frame.bearing, 0.01, "stopped heading must not chase GPS course noise")
            assertEquals(heldCoord, frame.coord)
        }
        // Creeping in traffic (1 m/s): progress advances monotonically along the route
        // tangent; the noisy single-fix course never reaches the displayed bearing.
        val creep = PuckMotion()
        var lastAlong = -1.0
        var t = 0.0
        for (along in listOf(500.0, 503.0, 506.0, 509.0, 512.0)) {
            creep.push(line, fix(along, 1.0, if ((t.toInt() % 2) == 0) 0.0 else 180.0), TravelMode.DRIVE, nowSeconds = t, jump = t == 0.0)
            val frame = creep.advance(t + 0.5, 0.5, TravelMode.DRIVE)
            val shown = frame.alongMeters ?: -1.0
            assertTrue(shown >= lastAlong - 0.01, "creeping along must not go backwards: $shown after $lastAlong")
            assertEquals(90.0, frame.bearing, 1.0, "on-route bearing follows the road tangent")
            lastAlong = shown
            t += 3.0
        }
        assertTrue(lastAlong > 505.0, "creep makes real progress: $lastAlong")
    }

    // ---- D4 return flight ----

    @Test
    fun returnFlightWaitsThenChasesFromDisplayedAndSettlesExactly() {
        val from = sig(0.0, 0.0, zoom = 12.0, bearing = 0.0, tilt = 0.0, top = 0f, bottom = 0f)
        val target = sig(0.0, 0.01, zoom = 16.0, bearing = 90.0, tilt = 50.0, top = 120f, bottom = 190f)
        val flight = ReturnFlight()
        assertNull(flight.step(target, 1.0 / 60.0), "idle flight never writes the camera")
        flight.begin(reduceMotion = false, from = from)
        assertEquals(ReturnFlight.State.WAITING, flight.state)
        assertNull(flight.step(target, 1.0 / 60.0), "waiting holds the manual/overview view")
        assertEquals(from, flight.displayed())
        flight.freshFix()
        assertEquals(ReturnFlight.State.CHASING, flight.state)
        val totalMeters = from.coord.distanceTo(target.coord)
        var prev = from
        var last: ReturnFlight.Sig? = null
        var lastZoom = from.zoom
        var maxStep = 0.0
        repeat(300) {
            val s = flight.step(target, 1.0 / 60.0) ?: return@repeat
            maxStep = maxOf(maxStep, prev.coord.distanceTo(s.coord))
            assertTrue(s.zoom >= lastZoom - 0.001, "zoom eases monotonically toward the follow zoom")
            lastZoom = s.zoom
            prev = s
            last = s
        }
        assertEquals(ReturnFlight.State.IDLE, flight.state)
        assertEquals(target, last)
        assertTrue(maxStep < totalMeters * 0.15 + 1.0, "no single-frame jump: maxStep=$maxStep of $totalMeters")
        assertNull(flight.step(target, 1.0 / 60.0), "settled flight writes nothing more")
    }

    @Test
    fun returnFlightAbsorbsMidFlightFixAndRerouteWithNoSecondSnap() {
        val flight = ReturnFlight()
        val from = sig(0.0, 0.0, zoom = 13.0, bearing = 10.0)
        flight.begin(reduceMotion = false, from = from)
        flight.freshFix()
        val targetA = sig(0.0, 0.004, zoom = 15.0, bearing = 80.0)
        var shown = from
        repeat(10) { shown = flight.step(targetA, 1.0 / 60.0)!! }
        // Fresh fix mid-flight: the target moves on. The next applied frame must be a
        // plain chase step toward the new target, not a teleport to it.
        val targetB = sig(0.001, 0.009, zoom = 15.5, bearing = 95.0)
        val distBefore = shown.coord.distanceTo(targetB.coord)
        val next = flight.step(targetB, 1.0 / 60.0)!!
        val jump = shown.coord.distanceTo(next.coord)
        assertTrue(jump < distBefore * 0.25 + 1.0, "mid-flight fix jump=$jump must stay a chase step (was $distBefore away)")
        assertEquals(ReturnFlight.State.CHASING, flight.state)
        // Reroute mid-flight: same displayed anchor, chase continues to the new route.
        shown = next
        flight.onRouteChanged()
        assertEquals(ReturnFlight.State.CHASING, flight.state)
        assertEquals(shown, flight.displayed())
        var last = shown
        repeat(300) { flight.step(targetB, 1.0 / 60.0)?.let { last = it } }
        assertEquals(targetB, last)
        assertEquals(ReturnFlight.State.IDLE, flight.state)
    }

    @Test
    fun returnFlightReduceMotionSettlesOnceAndTouchCancelsInPlace() {
        val from = sig(0.0, 0.0, zoom = 11.0, bearing = 0.0)
        val target = sig(0.0, 0.01, zoom = 16.0, bearing = 90.0)
        val rm = ReturnFlight()
        rm.begin(reduceMotion = true, from = from)
        assertNull(rm.step(target, 1.0 / 60.0), "still waiting for the fresh fix")
        rm.freshFix()
        assertEquals(target, rm.step(target, 1.0 / 60.0), "Reduce Motion: one settle step, no travel")
        assertEquals(ReturnFlight.State.IDLE, rm.state)

        val touch = ReturnFlight()
        touch.begin(reduceMotion = false, from = from)
        touch.onRouteChanged()
        assertEquals(ReturnFlight.State.WAITING, touch.state, "route change while waiting still waits")
        touch.freshFix()
        var shown: ReturnFlight.Sig? = null
        repeat(5) { shown = touch.step(target, 1.0 / 60.0) }
        assertNotNull(shown)
        assertTrue(shown != from && shown != target, "mid-flight displayed camera")
        touch.cancel()
        assertEquals(ReturnFlight.State.IDLE, touch.state)
        assertNull(touch.step(target, 1.0 / 60.0), "cancelled flight never snaps the camera back")
    }

    @Test
    fun returnFlightFrom100KmPreviewSettlesWithinBoundWithoutASnap() {
        val from = sig(0.0, 0.0, zoom = 11.0, bearing = 0.0, tilt = 0.0, top = 0f, bottom = 0f)
        val target = sig(0.0, 0.9, zoom = 16.0, bearing = 90.0, tilt = 50.0, top = 120f, bottom = 190f)
        val totalMeters = from.coord.distanceTo(target.coord)
        assertTrue(totalMeters > 90_000.0, "fixture must be a ~100 km preview return, was $totalMeters")
        val flight = ReturnFlight()
        flight.begin(reduceMotion = false, from = from)
        flight.freshFix()
        var prev = from
        var prevMove = Double.MAX_VALUE
        var steps = 0
        var last: ReturnFlight.Sig? = null
        while (flight.state == ReturnFlight.State.CHASING && steps < 600) {
            val s = flight.step(target, 1.0 / 60.0)!!
            val move = prev.coord.distanceTo(s.coord)
            assertTrue(
                move <= prevMove * 1.05 + 1.0,
                "step $steps move=$move must not spike after $prevMove (smooth tail, no settle snap)",
            )
            prevMove = move
            prev = s
            last = s
            steps++
        }
        val elapsed = steps / 60.0
        assertEquals(ReturnFlight.State.IDLE, flight.state)
        assertEquals(target, last)
        assertTrue(elapsed <= 0.8, "100 km return must settle within 0.8s, took ${elapsed}s ($steps steps)")
        assertTrue(elapsed >= 0.3, "settle must still travel smoothly, not teleport: ${elapsed}s")
    }

    @Test
    fun returnFlightSettlesOnPaddingConvergenceAlone() {
        val target = sig(10.0, 20.0, zoom = 15.0, bearing = 90.0, tilt = 50.0, top = 300f, bottom = 400f)
        // Padding-only gap: everything else already equals the target.
        val from = target.copy(topPadding = 0f, bottomPadding = 0f)
        val flight = ReturnFlight()
        flight.begin(reduceMotion = false, from = from)
        flight.freshFix()
        var prevTop = from.topPadding
        var prevBottom = from.bottomPadding
        var steps = 0
        var last: ReturnFlight.Sig? = null
        while (flight.state == ReturnFlight.State.CHASING && steps < 600) {
            val s = flight.step(target, 1.0 / 60.0)!!
            assertTrue(s.topPadding >= prevTop && s.bottomPadding >= prevBottom, "padding eases monotonically")
            if (steps == 0) {
                assertTrue(s != target, "a 300dp padding gap must not settle in one frame")
            }
            prevTop = s.topPadding
            prevBottom = s.bottomPadding
            last = s
            steps++
        }
        assertEquals(ReturnFlight.State.IDLE, flight.state)
        assertEquals(target, last)
        assertTrue(steps / 60.0 <= 0.8, "padding-only return settles within the flight bound: $steps steps")
        // Already within settle tolerance on padding: the very next frame settles,
        // judged on the *next* signature (not the stale starting one).
        val near = ReturnFlight()
        val nearFrom = target.copy(topPadding = target.topPadding - 0.4f, bottomPadding = target.bottomPadding - 0.4f)
        near.begin(reduceMotion = false, from = nearFrom)
        near.freshFix()
        assertEquals(target, near.step(target, 1.0 / 60.0))
        assertEquals(ReturnFlight.State.IDLE, near.state)
    }

    // ---- D5 traveled/upcoming replay ----

    private fun replayRoute(): List<LatLng> {
        val pts = mutableListOf<LatLng>()
        // Eastbound approach.
        for (i in 0..10) pts += LatLng(51.5000, -0.1200 + i * 0.001)
        // Sharp bend north.
        val bendStart = pts.last()
        for (i in 1..10) pts += LatLng(bendStart.lat + i * 0.001, bendStart.lng)
        // Roundabout arc (semicircle) heading back south-east.
        val center = LatLng(pts.last().lat + 0.001, pts.last().lng + 0.001)
        for (i in 1..8) {
            val a = Math.PI / 2 - i * (Math.PI / 8)
            pts += LatLng(center.lat + 0.001 * kotlin.math.sin(a), center.lng + 0.001 * kotlin.math.cos(a))
        }
        // Exit east.
        val exit = pts.last()
        for (i in 1..10) pts += LatLng(exit.lat, exit.lng + i * 0.001)
        return pts
    }

    @Test
    fun traveledCutReplayIsMonotonicQuantizedAndSeamlessAcrossBendAndRoundabout() {
        val line = replayRoute()
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val bend = line[10]
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val key = "route-A:${Geo.revision(line)}"
        // Stopped plateau, creep with jitter, steady drive, small backtracks.
        val raws = mutableListOf<Double>()
        raws += listOf(0.0, 0.0, 2.0, 1.0, 3.0)
        var raw = 3.0
        repeat(60) { i ->
            raw += 9.0
            raws += raw + listOf(-2.0, 1.0, 0.0, 2.0)[i % 4]
        }
        repeat(5) { raws += raws.last() } // stopped at the end of the replay window
        val cuts = raws.map { hold.update(key, it, total) }
        assertTrue(
            cuts.zipWithNext().all { (a, b) -> b >= a - 1e-9 },
            "rendered cut must never move backwards within one route revision",
        )
        assertTrue(
            cuts.all { abs(it / 5.0 - kotlin.math.round(it / 5.0)) < 1e-9 },
            "every rendered cut sits on the shared 5 m quantum grid",
        )
        assertTrue(
            cuts.distinct().size <= (total / 5.0).toInt() + 2,
            "distinct cuts ${cuts.distinct().size} must stay at quantum scale, not per-fix",
        )
        // Seam: driven and upcoming slices share the exact cut coordinate (zero gap),
        // and every interior vertex of the bend/arc is preserved in its slice (no chord).
        for (cut in cuts.filter { it > 5.0 && it < total - 5.0 }.take(40)) {
            val driven = Geo.slice(line, 0.0, cut, cum)
            val ahead = Geo.slice(line, cut, total, cum)
            assertTrue(driven.size >= 2 && ahead.size >= 2)
            assertEquals(driven.last(), ahead.first(), "zero gap at cut=$cut")
            val expectedDriven = 1 + line.indices.count { cum[it] > 0.0 && cum[it] < cut } + 1
            assertEquals(expectedDriven, driven.size, "driven slice keeps every interior vertex at cut=$cut")
        }
        // A cut just before the bend: the bend vertex is in the upcoming slice whole.
        val bendAt = cum[10]
        val beforeBend = Geo.slice(line, bendAt - 20.0, total, cum)
        assertTrue(beforeBend.contains(bend), "upcoming slice must keep the sharp-bend vertex, not chord it")
        val drivenToBend = Geo.slice(line, 0.0, bendAt + 20.0, cum)
        assertTrue(drivenToBend.contains(bend))
        // Roundabout arc vertices survive a slice that spans the arc.
        val arcStart = cum[20]
        val arcEnd = cum[28]
        val arcSlice = Geo.slice(line, arcStart - 10.0, arcEnd + 10.0, cum)
        assertTrue(arcSlice.containsAll(line.subList(20, 29)), "arc slice keeps every arc vertex")
    }

    @Test
    fun overlayRevisionSwapIsAtomicSingleActiveAndOrderStable() {
        val lineA = replayRoute()
        val lineB = lineA.map { LatLng(it.lat + 0.0002, it.lng) } // rerouted parallel geometry
        val cumB = Geo.cumulative(lineB)
        val rendered = listOf(
            MapOverlayRendered("casing:route-done", 11L, 12),
            MapOverlayRendered("route-done", 11L, 12),
            MapOverlayRendered("casing:route-main-A", 11L, 30),
            MapOverlayRendered("route-main-A", 11L, 30),
        )
        // Same-tick snapshot still carrying the stale line next to the fresh revision:
        // normalization keeps exactly one active route, the highest revision.
        val incoming = listOf(
            MapOverlayLine("route-done", MapOverlayRole.DRIVEN, Geo.sliceRevision(Geo.revision(lineB), 0.0, 100.0), 12),
            MapOverlayLine("route-main-A", MapOverlayRole.ACTIVE_ROUTE, Geo.revision(lineA), 30),
            MapOverlayLine("route-main-B", MapOverlayRole.ACTIVE_ROUTE, Geo.revision(lineB), 30),
            MapOverlayLine("casing:route-main-B", MapOverlayRole.ACTIVE_ROUTE_CASING, Geo.revision(lineB), 30),
        )
        val plan = MapOverlayPlanner.plan(rendered, incoming)
        assertEquals(1, plan.ordered.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
        assertEquals("route-main-B", plan.ordered.first { it.role == MapOverlayRole.ACTIVE_ROUTE }.id)
        assertTrue("route-main-A" in plan.removed)
        assertTrue("route-main-B" in plan.added)
        assertFalse(plan.ordered.any { it.id == "route-main-A" })
        assertTrue(MapOverlayPlanner.hasValidOrder(plan.ordered))

        // Progress-only ticks after the swap: same ids, new cut revisions only — the
        // replacement stays in-place with no adds/removes and no order churn.
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val keyB = "route-B:${Geo.revision(lineB)}"
        val cut1 = hold.update(keyB, 100.0, cumB.last())
        val renderedB = plan.ordered.map { MapOverlayRendered(it.id, it.revision, it.pointCount) }
        val next = plan.ordered.map { line ->
            when (line.id) {
                "route-done" -> line.copy(revision = Geo.sliceRevision(Geo.revision(lineB), 0.0, cut1))
                "route-main-B" -> line.copy(revision = Geo.sliceRevision(Geo.revision(lineB), cut1, cumB.last()))
                else -> line
            }
        }
        val plan2 = MapOverlayPlanner.plan(renderedB, next)
        assertTrue(plan2.added.isEmpty() && plan2.removed.isEmpty(), "progress tick must not add/remove overlays")
        assertFalse(plan2.orderChanged, "progress tick must not reorder overlays")

        // Hold rebases atomically on the new key: no stale cut from route A survives.
        val rebased = hold.update(keyB, 42.0, cumB.last())
        assertEquals(40.0, rebased, 1e-9)
        assertEquals(40.0, hold.update("route-C:${Geo.revision(lineA)}", 42.0, cumB.last()), 1e-9)
    }

    @Test
    fun tiltedCameraDoesNotChangeTheTravelledCut() {
        // The cut is a function of progress + geometry only; pitch/zoom policy in the
        // same replay cannot move the seam between the two renderers.
        val line = replayRoute()
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val raws = (0..60).map { it * 37.0 }
        val flat = RouteProgressHold(quantumMeters = 5.0)
        val tilted = RouteProgressHold(quantumMeters = 5.0)
        val policy = DriveCameraPolicy()
        val flatCuts = raws.map { flat.update("k", it, total) }
        val tiltedCuts = raws.mapIndexed { i, r ->
            policy.view("tilt-$i", speed = 13.4, toNextAction = maxOf(0.0, total - r), nextType = ManeuverType.TURN_LEFT)
            tilted.update("k", r, total)
        }
        assertEquals(flatCuts, tiltedCuts)
    }
}
