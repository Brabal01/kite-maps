package app.kite.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** One accepted GPS fix as the puck needs it, already matched to the active route. */
data class PuckFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Double,
    /** 0 when the phone reports no reliable speed. */
    val speedMps: Double,
    /** Compass course in degrees, or -1 when unknown. */
    val courseDeg: Double,
    /** Age of the measurement when it reached the app. */
    val ageSeconds: Double,
    /** Meters along the active route, when the fix matched it. */
    val alongMeters: Double?,
    val offRoute: Boolean,
    val offsetMeters: Double,
    val routeBearingDeg: Double,
    /** The next real turn/roundabout boundary, if the active route has one ahead. */
    val maneuverAlongMeters: Double? = null,
) {
    val coord: LatLng get() = LatLng(lat, lng)
    /** The on-route snap decision for one mode; walking gets a pavement, not a car, tolerance. */
    fun onRouteFor(mode: TravelMode): Boolean =
        NavMotion.onRoute(mode, alongMeters, offRoute, offsetMeters, accuracyMeters)

    /** Compatibility for callers that still describe a driving-style snap. */
    val onRoute: Boolean get() = onRouteFor(TravelMode.DRIVE)
}

/** What both renderers draw for one instant: one coordinate and one bearing, never two guesses. */
data class PuckFrame(
    val coord: LatLng,
    val bearing: Double,
    /** Meters along the route while snapped; null when the honest position is drawn. */
    val alongMeters: Double?,
    /** The short forward roll used for this frame, before the camera is moved. */
    val aheadMeters: Double,
)

/**
 * Deterministic puck motion shared by both renderers.
 *
 * The tracker owns the raw fix -> route snap -> displayed coordinate chain. The renderer only
 * consumes [PuckFrame.coord]; the camera uses the same value, so Apple and MapLibre cannot draw
 * two different points from one fix.
 */
class PuckMotion {
    private var line: List<LatLng> = emptyList()
    private var cum = DoubleArray(1)
    private var lineRevision = 0L

    private var fixAt = 0.0
    private var fixAlong = 0.0
    private var fixCoord = LatLng(0.0, 0.0)
    private var fixBearing = 0.0
    private var fixSpeed = 0.0
    private var fixCourse = -1.0
    private var fixAccuracy = 0.0
    private var fixAgeAtPush = 0.0
    private var fixManeuverAlong: Double? = null
    /** The last two accepted samples show a real braking trend; no constant-speed coasting. */
    private var fixDecelerating = false
    private var onRoute = false
    private var hasFix = false
    /** The newest sample came too late to be a live position: no prediction and no interpolation. */
    private var stale = false

    private var shownAlong: Double? = null
    private var shownCoord: LatLng? = null
    private var shownBearing = 0.0
    /** A confirmed stop is the accepted anchor; repeated 0-speed noise must not move it. */
    private var stationary = false

    val displayedCoord: LatLng? get() = shownCoord
    val displayedAlong: Double? get() = shownAlong
    val displayedBearing: Double get() = shownBearing

    /**
     * A fix arrived. The route can change under it (reroute, accepted alternative); then the old
     * cumulative table is never reused even when endpoints and point count happen to match.
     */
    fun push(
        polyline: List<LatLng>,
        fix: PuckFix,
        mode: TravelMode,
        nowSeconds: Double,
        jump: Boolean,
    ): PuckFrame {
        val revision = Geo.revision(polyline)
        val changed = polyline.size != line.size ||
            polyline.firstOrNull() != line.firstOrNull() ||
            polyline.lastOrNull() != line.lastOrNull() ||
            revision != lineRevision
        if (changed) {
            line = polyline
            lineRevision = revision
            cum = Geo.cumulative(polyline)
            // The old along-distance belongs to the old road. A fresh fix snaps immediately below;
            // a stale one is ignored, but must not bring the old branch back through interpolation.
            if (shownCoord != null) shownAlong = null
        }
        // A cached/old measurement can still be the first thing to show, but it must never pull an
        // already displayed puck forward: the user may be standing still while the phone catches up.
        val first = shownCoord == null
        val late = fix.ageSeconds > 1.5
        // A credible stop cancels coasting even when the phone delivered it late, and even when it
        // sits a little off the route (a wide turn pocket). Walking uses its own slower threshold,
        // so a legitimate 0.6-1.2 m/s stroll is motion, not a car-like standstill.
        val stopSpeed = NavMotion.standstillSpeed(mode)
        val credibleStop = fix.speedMps in 0.0..stopSpeed && fix.accuracyMeters <= 60.0 &&
            fix.alongMeters != null && fix.offsetMeters < 80.0
        if (late && !first && !credibleStop) {
            stale = true
            return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
        }
        // Track real deceleration between accepted samples: constant-speed extrapolation while
        // braking is the second half of the junction-overshoot bug.
        val previousSpeed = fixSpeed
        val previousFixAt = fixAt
        val speedDrop = previousSpeed - fix.speedMps
        val sincePrevious = max(0.0, nowSeconds - previousFixAt)
        val decelerating = hasFix && previousSpeed > 0.5 && speedDrop >= 2.0 &&
            (sincePrevious <= 0.0 || speedDrop / sincePrevious >= 1.0)
        fixDecelerating = decelerating
        stale = late
        fixAt = nowSeconds
        fixAlong = fix.alongMeters ?: 0.0
        fixCoord = fix.coord
        fixSpeed = if (fix.speedMps > stopSpeed) fix.speedMps else 0.0
        fixCourse = if (fix.courseDeg >= 0 && NavMotion.singleFixCourseReliable(mode, fix.speedMps)) fix.courseDeg else -1.0
        fixAccuracy = fix.accuracyMeters
        fixAgeAtPush = fix.ageSeconds
        fixManeuverAlong = fix.maneuverAlongMeters
        onRoute = fix.onRouteFor(mode) && line.size >= 2
        hasFix = true
        fixBearing = if (fixCourse >= 0) fixCourse else if (onRoute) fix.routeBearingDeg else shownBearing
        if (jump || changed || shownCoord == null) {
            stationary = false
            shownAlong = if (onRoute) fixAlong else null
            shownCoord = if (onRoute) Geo.point(line, fixAlong, cum) else fixCoord
            shownBearing = fixBearing
            return advance(nowSeconds, 0.0, mode)
        }
        if (credibleStop) {
            // Stop exactly on the first confirmed sample when it is on-route. Once that anchor is
            // accepted, repeated 0-speed fixes may move by GPS noise but must not drag the arrow,
            // camera or route bearing; only a movement outside the confirmed noise radius re-anchors
            // the stop. An off-route stop still freezes the previous coast instead of continuing
            // along the route at an old speed.
            fixSpeed = 0.0
            val holdMeters = NavMotion.standstillHoldMeters(mode, fix.accuracyMeters)
            if (onRoute) {
                val anchorAlong = shownAlong
                val held = stationary && anchorAlong != null &&
                    abs(fixAlong - anchorAlong) <= holdMeters
                if (!held) {
                    shownAlong = fixAlong
                    shownCoord = Geo.point(line, fixAlong, cum)
                    shownBearing = fixBearing
                }
            } else {
                val current = shownCoord
                val held = stationary && current != null &&
                    current.distanceTo(fixCoord) <= max(holdMeters, fixAccuracy * 2.0)
                if (!held) {
                    shownAlong = null
                    shownCoord = fixCoord
                    shownBearing = fixBearing
                }
            }
            stationary = true
            return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
        }
        // A poorer-accuracy 0-speed fix at an already accepted stop is still noise, not a reason to
        // start dragging the arrow/camera. Off-route evidence falls through to the honest path.
        val weakStop = stationary && fix.speedMps in 0.0..stopSpeed && onRoute &&
            shownAlong != null && abs(fixAlong - shownAlong!!) <=
            NavMotion.standstillHoldMeters(mode, fix.accuracyMeters)
        if (weakStop) {
            fixSpeed = 0.0
            return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
        }
        stationary = false
        // A normal fix only updates the target; the next frame eases onto it, exactly as NavGlide does.
        return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
    }

    /** Advance the displayed puck by [dtSeconds] without a new fix. */
    fun advance(nowSeconds: Double, dtSeconds: Double, mode: TravelMode): PuckFrame {
        if (!hasFix || shownCoord == null) {
            return PuckFrame(shownCoord ?: LatLng(0.0, 0.0), shownBearing, shownAlong, 0.0)
        }
        if (stale) {
            // The newest sample is older than the prediction window: keep the last honest point.
            return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
        }
        if (stationary && fixSpeed <= NavMotion.standstillSpeed(mode)) {
            // The accepted stop anchor owns the screen between fixes: no GPS/heading noise, no
            // route-bearing easing and no overlay/camera movement until a genuine moving fix.
            return PuckFrame(shownCoord!!, shownBearing, shownAlong, 0.0)
        }
        val fixAge = fixAgeAtPush + max(0.0, nowSeconds - fixAt)
        val predictable = fixAge <= 1.5 && fixAccuracy <= 35.0 &&
            (fixCourse >= 0 || mode != TravelMode.WALK || fixSpeed > NavMotion.standstillSpeed(mode))
        var ahead = if (predictable) fixSpeed * min(1.2, max(0.0, nowSeconds - fixAt)) else 0.0
        // A confirmed braking trend (12 -> 5 m/s, or at least 1 m/s²) cancels the constant-speed
        // coast between samples. The arrow may still ease onto the last confirmed point, never past it.
        if (fixDecelerating) ahead = 0.0
        // Never extrapolate through the next real turn before a confirmed fix reaches it. This is
        // the second line of defence for a braking car whose next sample is delayed.
        val boundary = fixManeuverAlong
        if (onRoute && boundary != null && boundary.isFinite() && fixAlong < boundary) {
            ahead = min(ahead, max(0.0, boundary - fixAlong - 1.0))
        }
        val k = if (dtSeconds == 0.0) 1.0 else 1 - exp(-dtSeconds / 0.35)

        val coordNow: LatLng
        var bearingTarget = fixBearing
        if (onRoute && line.size >= 2) {
            val want = min(fixAlong + ahead, cum.last())
            var along = shownAlong ?: want
            if (abs(want - along) > 150) along = want
            // A walker standing at a light has GPS jitter of a few metres. Do not creep along the
            // road for it: the puck may only slide when the displacement is larger than the noise.
            val stopSpeed = NavMotion.standstillSpeed(mode)
            val holdStill = fixSpeed <= stopSpeed && abs(want - along) <= max(2.0, fixAccuracy * 0.5)
            val next = if (holdStill) along else along + (want - along) * k
            along = if (next < along && along - want < 15) along else next
            // A confirmed stop before a turn must never be drawn across the intersection. The cap is
            // released as soon as a new accepted fix reports progress beyond the boundary.
            if (boundary != null && boundary.isFinite() && fixAlong < boundary) {
                along = min(along, max(fixAlong, boundary - 1.0))
            }
            shownAlong = along
            coordNow = Geo.point(line, along, cum)
            bearingTarget = roadBearing(along)
        } else {
            shownAlong = null
            var want = fixCoord
            if (fixCourse >= 0) want = Geo.destination(fixCoord, fixCourse, ahead)
            val from = shownCoord ?: want
            coordNow = when {
                from.distanceTo(want) > 200 -> want
                fixSpeed <= NavMotion.standstillSpeed(mode) && from.distanceTo(want) <= max(2.0, fixAccuracy * 0.5) -> from
                else -> LatLng(from.lat + (want.lat - from.lat) * k, from.lng + (want.lng - from.lng) * k)
            }
        }
        shownCoord = coordNow
        val turn = Geo.signedGap(shownBearing, bearingTarget)
        shownBearing = Geo.norm(shownBearing + turn * (if (dtSeconds == 0.0) 1.0 else 1 - exp(-dtSeconds / 0.4)))
        return PuckFrame(coordNow, shownBearing, if (onRoute) shownAlong else null, ahead)
    }

    fun clear() {
        line = emptyList()
        cum = DoubleArray(1)
        lineRevision = 0L
        hasFix = false
        onRoute = false
        shownAlong = null
        shownCoord = null
        shownBearing = 0.0
        stationary = false
        fixBearing = 0.0
        fixCourse = -1.0
        fixSpeed = 0.0
        fixAccuracy = 0.0
        fixAgeAtPush = 0.0
        fixManeuverAlong = null
        fixDecelerating = false
        stale = false
    }

    private fun roadBearing(along: Double): Double {
        if (line.size < 2) return shownBearing
        val a = Geo.point(line, max(0.0, along - 5.0), cum)
        val b = Geo.point(line, along + 15.0, cum)
        return if (a == b) shownBearing else Geo.bearing(a, b)
    }
}
