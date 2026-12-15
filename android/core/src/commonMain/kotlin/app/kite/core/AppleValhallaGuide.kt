package app.kite.core

import kotlin.math.abs

/** Why Valhalla instructions were not installed on an Apple route (fail-closed reasons). */
enum class AppleGuideRejection {
    /** No candidate came back (network, timeout or unsupported request). */
    NO_CANDIDATE,
    /** The candidate was fetched for a different/replaced Apple route object. */
    STALE,
    /** Preconditions for this deliberate mode do not hold (mode/source/completeness/shape). */
    UNSUPPORTED,
    /** A user via point is missing, out of order, or sits at a different place in the trip. */
    WAYPOINT_ORDER,
    /** The two geometries are not the same road corridor (parallel/ramp/detour evidence). */
    CORRIDOR_OFFSET,
    /** Total lengths disagree beyond router simplification tolerance. */
    LENGTH,
    /** A candidate maneuver has no strong local match on the Apple geometry. */
    MANEUVER_UNMATCHED,
    /** The routes turn differently at a junction, or an Apple turn has no candidate answer. */
    MANEUVER_BRANCH,
    /** Roundabout exit counts disagree, or an exit is unproven on one side. */
    ROUNDABOUT_EXIT,
}

/** Outcome of [AppleValhallaGuide.verify]: a merged route, or the reason Apple steps stay. */
data class AppleGuideVerdict(
    val accepted: Boolean,
    val reason: AppleGuideRejection? = null,
    /** Apple geometry/identity with Valhalla instructions remapped onto it; null when rejected. */
    val route: Route? = null,
)

/**
 * Stage B: Valhalla instructions on a proven common path with an Apple route.
 *
 * Apple stays the source for the drawn shape, route identity, progress geometry, ETA and
 * waypoint legs. The Valhalla candidate is requested independently from the same
 * user-supplied origin/destination/via ordering and supported constraints; no Apple
 * geometry, maneuver or MapKit response is ever sent to it (see the call site in
 * `Directions.routes`). Instructions are installed only as one complete, atomically
 * verified set: whole-corridor agreement in both directions, ordered via sequence,
 * strong approach/departure bearing evidence at every candidate maneuver, roundabout
 * exit agreement, and Apple-side turn coverage. Any doubt fails closed *for the
 * mixed set*: the primary route then falls back to the valid Valhalla candidate as
 * one complete bundle ([bundle]/[guidedRoutes]) — coherent same-provider geometry
 * and instructions on the Apple basemap — and only with no valid candidate does it
 * keep the complete Apple instruction set ([Route.guidanceFallbackReason] set so
 * the fallback stays visible). Adoption is synchronous before a route is returned, so a
 * route only ever starts or is adopted by a Navigator with its final instruction set:
 * no mid-maneuver swap, and progress/voice identity is the merged set from meter zero.
 * Stale/late answers are additionally fenced by the callers' existing request
 * generations (planning and reroute tokens); [expectedAppleRouteId] is the pure-core
 * form of that fence.
 *
 * Explicit Valhalla routes (provider = Valhalla) never pass through here and keep their
 * unmodified same-provider geometry and steps.
 */
object AppleValhallaGuide {
    /** Bounded wait for the independent candidate; on timeout the Apple steps stay. */
    const val CANDIDATE_TIMEOUT_MS = 8_000L

    /** A candidate maneuver must sit this close to the Apple line. */
    const val MAX_MANEUVER_OFFSET = 25.0
    /** Corridor agreement over ordered samples (see [corridorCheck]). */
    const val MAX_MEDIAN_OFFSET = 12.0
    const val MAX_SAMPLE_OFFSET = 60.0
    const val MIN_FRACTION_WITHIN_30M = 0.99
    /** Travel-bearing agreement away from bends; bends are judged by progress/offset. */
    const val MAX_TANGENT_DIFF = 50.0
    /** Endpoints and via points may snap to different nearby roads; beyond this they diverge. */
    const val MAX_ENDPOINT_OFFSET = 150.0
    const val MAX_LENGTH_DIFF_FRACTION = 0.08
    const val MAX_VIA_FRACTION_DIFF = 0.08
    /** Approach/departure bearing agreement at a maneuver (degrees). */
    const val MAX_BEARING_DIFF = 30.0
    const val MAX_ROUNDABOUT_BEARING_DIFF = 45.0
    /** Apple turns need a candidate answer within this distance along the route. */
    const val APPLE_TURN_COVERAGE_METERS = 150.0

    private val TURN_TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.UTURN, ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT,
        ManeuverType.ROUNDABOUT,
    )
    private val LEFT_TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT,
        ManeuverType.RAMP_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.FORK_LEFT,
    )
    private val RIGHT_TYPES = setOf(
        ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT,
        ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.FORK_RIGHT,
    )

    fun verify(
        apple: Route,
        candidate: Route?,
        via: List<LatLng> = emptyList(),
        expectedAppleRouteId: String? = null,
    ): AppleGuideVerdict = verifyMode(apple, candidate, via, expectedAppleRouteId, TravelMode.DRIVE)

    /**
     * Shared strict same-corridor verification for one deliberate mode. [verify] is the
     * public DRIVE entry (contract unchanged); the WALK alignment path in
     * [alignValhallaToApple] uses this helper directly so walking alignment can never be
     * smuggled through the DRIVE-only public verdict.
     */
    private fun verifyMode(
        apple: Route,
        candidate: Route?,
        via: List<LatLng>,
        expectedAppleRouteId: String?,
        requiredMode: TravelMode,
    ): AppleGuideVerdict {
        fun reject(reason: AppleGuideRejection) = AppleGuideVerdict(false, reason, null)

        if (expectedAppleRouteId != null && apple.id != expectedAppleRouteId) {
            return reject(AppleGuideRejection.STALE)
        }
        if (candidate == null) return reject(AppleGuideRejection.NO_CANDIDATE)
        if (apple.source != "apple" || candidate.source != "valhalla" ||
            apple.mode != requiredMode || candidate.mode != requiredMode ||
            !apple.stepsComplete || apple.polyline.size < 2 || candidate.polyline.size < 2 ||
            apple.maneuvers.isEmpty() || candidate.maneuvers.isEmpty() ||
            candidate.maneuvers.first().type != ManeuverType.DEPART ||
            candidate.maneuvers.last().type != ManeuverType.ARRIVE
        ) {
            return reject(AppleGuideRejection.UNSUPPORTED)
        }

        val line = apple.polyline
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val candLine = candidate.polyline
        val candCum = Geo.cumulative(candLine)
        val candTotal = candCum.last()
        if (total <= 0.0 || candTotal <= 0.0) return reject(AppleGuideRejection.UNSUPPORTED)
        if (abs(candTotal - total) / total > MAX_LENGTH_DIFF_FRACTION) {
            return reject(AppleGuideRejection.LENGTH)
        }
        if (candLine.first().distanceTo(line.first()) > MAX_ENDPOINT_OFFSET ||
            candLine.last().distanceTo(line.last()) > MAX_ENDPOINT_OFFSET
        ) {
            return reject(AppleGuideRejection.CORRIDOR_OFFSET)
        }
        corridorCheck(
            candLine, candCum, line, cum,
            branchAlong = candidate.maneuvers.map { it.alongMeters },
        )?.let { return reject(it) }
        corridorCheck(
            line, cum, candLine, candCum,
            branchAlong = apple.maneuvers.map { it.alongMeters },
        )?.let { return reject(it) }

        // Same legs, same order: every user via sits on both lines, in strictly
        // increasing order, at (within tolerance) the same fraction of the trip.
        var prevApple = 0.0
        var prevCand = 0.0
        for (point in via) {
            val a = Geo.project(point, line, cum)
            val c = Geo.project(point, candLine, candCum)
            if (a.offset > MAX_ENDPOINT_OFFSET || c.offset > MAX_ENDPOINT_OFFSET ||
                a.along <= prevApple + 5.0 || c.along <= prevCand + 5.0 ||
                abs(a.along / total - c.along / candTotal) > MAX_VIA_FRACTION_DIFF
            ) {
                return reject(AppleGuideRejection.WAYPOINT_ORDER)
            }
            prevApple = a.along
            prevCand = c.along
        }

        // Every candidate maneuver needs strong local evidence on the Apple line:
        // close projection, monotonic order, and agreeing approach/departure bearings.
        val mapped = mutableListOf<Pair<Maneuver, Double>>()
        var prevAlong = 0.0
        for ((index, m) in candidate.maneuvers.withIndex()) {
            if (m.type == ManeuverType.DEPART && index == 0) {
                mapped += m to 0.0
                continue
            }
            if (m.type == ManeuverType.ARRIVE && index == candidate.maneuvers.lastIndex) {
                mapped += m to total
                continue
            }
            if (m.type == ManeuverType.DEPART || m.type == ManeuverType.ARRIVE) {
                // An intermediate leg seam (a via break): Valhalla restarts DEPART per leg
                // and Apple's join drops these. It is evidence, not an instruction: it
                // must sit on the Apple line in order, then it is dropped from the set.
                val p = Geo.project(m.location, line, cum)
                if (p.offset > MAX_MANEUVER_OFFSET || p.along < prevAlong - 5.0) {
                    return reject(AppleGuideRejection.MANEUVER_UNMATCHED)
                }
                prevAlong = maxOf(prevAlong, p.along)
                continue
            }
            if (m.silent) {
                // A road-name-only step rides along only if it too sits on the line.
                val p = Geo.project(m.location, line, cum)
                if (p.offset > MAX_MANEUVER_OFFSET || p.along < prevAlong - 5.0) {
                    return reject(AppleGuideRejection.MANEUVER_UNMATCHED)
                }
                prevAlong = maxOf(prevAlong, p.along)
                mapped += m to p.along
                continue
            }
            val p = Geo.project(m.location, line, cum)
            if (p.offset > MAX_MANEUVER_OFFSET || p.along < prevAlong - 5.0) {
                return reject(AppleGuideRejection.MANEUVER_UNMATCHED)
            }
            val roundabout = m.type == ManeuverType.ROUNDABOUT
            val bearingLimit = if (roundabout) MAX_ROUNDABOUT_BEARING_DIFF else MAX_BEARING_DIFF
            val appleBefore = bearingAt(line, cum, p.along, before = true)
            val candBefore = bearingAt(candLine, candCum, m.alongMeters, before = true)
            // (B-correction) Actionable guidance needs both bearings on both routes:
            // a maneuver whose local approach/departure evidence is unavailable or
            // degenerate is unverifiable here and fails closed to Apple steps.
            if (appleBefore == null || candBefore == null) {
                return reject(AppleGuideRejection.MANEUVER_UNMATCHED)
            }
            if (Geo.diff(appleBefore, candBefore) > bearingLimit) {
                return reject(AppleGuideRejection.MANEUVER_BRANCH)
            }
            val appleAfter = bearingAt(line, cum, p.along, before = false)
            val candAfter = bearingAt(candLine, candCum, m.alongMeters, before = false)
            if (appleAfter == null || candAfter == null) {
                return reject(AppleGuideRejection.MANEUVER_UNMATCHED)
            }
            if (Geo.diff(appleAfter, candAfter) > bearingLimit) {
                return reject(AppleGuideRejection.MANEUVER_BRANCH)
            }
            // Same side of the road: a left instruction on right-bending Apple geometry
            // (or the mirror) is a different branch, however close the points sit.
            val appleTurn = AppleStepInstruction.signedTurn(appleBefore, appleAfter)
            if (appleTurn != null && abs(appleTurn) >= 45.0 && m.type == ManeuverType.STRAIGHT) {
                return reject(AppleGuideRejection.MANEUVER_BRANCH)
            }
            if (appleTurn != null && abs(appleTurn) < 20.0 &&
                m.type in setOf(
                    ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT,
                    ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
                    ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
                    ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT,
                )
            ) {
                return reject(AppleGuideRejection.MANEUVER_BRANCH)
            }
            if (appleTurn != null && abs(appleTurn) >= 30.0) {
                if (m.type in LEFT_TYPES && appleTurn > 30.0) {
                    return reject(AppleGuideRejection.MANEUVER_BRANCH)
                }
                if (m.type in RIGHT_TYPES && appleTurn < -30.0) {
                    return reject(AppleGuideRejection.MANEUVER_BRANCH)
                }
                if (m.type == ManeuverType.UTURN && abs(appleTurn) < 120.0) {
                    return reject(AppleGuideRejection.MANEUVER_BRANCH)
                }
            }
            if (roundabout) {
                val nearby = apple.maneuvers.filter {
                    it.type == ManeuverType.ROUNDABOUT &&
                        abs(it.alongMeters - p.along) <= APPLE_TURN_COVERAGE_METERS
                }.minByOrNull { abs(it.alongMeters - p.along) }
                    ?: return reject(AppleGuideRejection.MANEUVER_BRANCH)
                if ((nearby.exit != null && m.exit == null) ||
                    (nearby.exit != null && m.exit != null && nearby.exit != m.exit)
                ) {
                    return reject(AppleGuideRejection.ROUNDABOUT_EXIT)
                }
            }
            prevAlong = maxOf(prevAlong, p.along)
            mapped += m to p.along
        }

        // The mirror rule: every Apple turn needs a candidate answer nearby, so a
        // candidate that simply drives straight through Apple's junction fails too.
        val candAlongs = mapped.map { it.second }
        for (a in apple.maneuvers) {
            if (a.type !in TURN_TYPES) continue
            if (candAlongs.none { abs(it - a.alongMeters) <= APPLE_TURN_COVERAGE_METERS }) {
                return reject(AppleGuideRejection.MANEUVER_BRANCH)
            }
            if (a.type == ManeuverType.ROUNDABOUT && a.exit != null) {
                val near = candidate.maneuvers.filter {
                    it.type == ManeuverType.ROUNDABOUT &&
                        mappedByIdentity(mapped, it)?.let { along -> abs(along - a.alongMeters) <= APPLE_TURN_COVERAGE_METERS } == true
                }
                near.firstOrNull { it.exit == a.exit } ?: return reject(
                    if (near.isEmpty()) AppleGuideRejection.MANEUVER_BRANCH else AppleGuideRejection.ROUNDABOUT_EXIT,
                )
            }
        }

        // Atomic install: Apple shape/identity/ETA/summary, Valhalla words, distances
        // recalculated from the Apple geometry and monotonic by construction.
        val merged = mutableListOf<Maneuver>()
        var last = 0.0
        for ((m, along) in mapped) {
            val at = when (m.type) {
                ManeuverType.DEPART -> 0.0
                ManeuverType.ARRIVE -> total
                else -> along.coerceIn(last, total)
            }
            last = maxOf(last, at)
            merged += m.copy(
                location = RouteGeometry.pointAt(line, at),
                alongMeters = at,
                distanceMeters = 0.0,
                lanesAt = if (m.lanes.isNotEmpty()) at else m.lanesAt?.let { at },
            )
        }
        for (i in 0 until merged.size - 1) {
            merged[i].distanceMeters = (merged[i + 1].alongMeters - merged[i].alongMeters).coerceAtLeast(0.0)
        }
        merged.last().distanceMeters = 0.0
        val route = apple.copy(
            maneuvers = merged,
            guidanceSource = "valhalla",
            guidanceFallbackReason = null,
        )
        return AppleGuideVerdict(true, null, route)
    }

    /**
     * The coherent fallback bundle: a valid independent Valhalla route taken whole —
     * its own geometry, maneuver list (legs and lanes included), distances and ETA —
     * so preview/Start/progress all speak about one provider's route. Null unless the
     * candidate is a sane complete DRIVE route (DEPART…ARRIVE, monotone kilometrage).
     * The candidate must have been fetched independently for the same user-supplied
     * origin/destination/via ordering; Apple content is never part of it.
     */
    fun bundle(candidate: Route?): Route? {
        val c = candidate ?: return null
        if (c.source != "valhalla" || c.mode != TravelMode.DRIVE ||
            c.polyline.size < 2 || c.maneuvers.isEmpty() ||
            c.maneuvers.first().type != ManeuverType.DEPART ||
            c.maneuvers.last().type != ManeuverType.ARRIVE
        ) {
            return null
        }
        if (Geo.cumulative(c.polyline).last() <= 0.0) return null
        if (c.maneuvers.zipWithNext().any { (a, b) -> b.alongMeters < a.alongMeters - 0.001 }) return null
        return c.copy(
            guidanceSource = "valhalla",
            guidanceFallbackReason = null,
            guidanceBundle = true,
        )
    }

    /**
     * Stage B decision for one explicit-Apple request, per Apple route in order:
     * verified same-corridor routes keep Apple's shape with Valhalla words; a primary
     * route that cannot be proven gets the valid Valhalla bundle instead of silently
     * reverting to Apple words (the owner's primary requirement); alternatives keep
     * their complete Apple steps with the visible fallback reason rather than
     * duplicating the one bundle. With no Apple route at all, a valid candidate
     * still yields the bundle; with neither, the list is empty for the caller's
     * existing provider-choice error disclosure.
     */
    fun guidedRoutes(
        apples: List<Route>,
        candidate: Route?,
        via: List<LatLng> = emptyList(),
    ): List<Route> {
        if (apples.isEmpty()) return listOfNotNull(bundle(candidate))
        return apples.mapIndexed { index, r ->
            val verdict = verify(r, candidate, via)
            verdict.route
                ?: if (index == 0) {
                    bundle(candidate) ?: r.copy(guidanceFallbackReason = verdict.reason?.name)
                } else {
                    r.copy(guidanceFallbackReason = verdict.reason?.name)
                }
        }
    }

    /**
     * J (owner Partyzánská report): multi-candidate pairing for one explicit-Apple
     * request. Each Apple route takes the FIRST Valhalla candidate that verifies against
     * it; the index-0 fallback keeps the existing bundle semantics (first candidate
     * whole, else Apple steps with the visible reason).
     */
    fun guidedRoutes(
        apples: List<Route>,
        candidates: List<Route>,
        via: List<LatLng> = emptyList(),
    ): List<Route> {
        if (apples.isEmpty()) return listOfNotNull(bundle(candidates.firstOrNull()))
        return apples.mapIndexed { index, r ->
            val verdicts = candidates.map { verify(r, it, via) }
            val accepted = verdicts.firstOrNull { it.accepted }
            accepted?.route
                ?: if (index == 0) {
                    bundle(candidates.firstOrNull())
                        ?: r.copy(
                            guidanceFallbackReason = (verdicts.firstOrNull()?.reason
                                ?: AppleGuideRejection.NO_CANDIDATE).name,
                        )
                } else {
                    r.copy(
                        guidanceFallbackReason = (verdicts.firstOrNull()?.reason
                            ?: AppleGuideRejection.NO_CANDIDATE).name,
                    )
                }
        }
    }

    /**
     * J (owner Partyzánská report): keep Valhalla instructions, draw Apple geometry.
     * For each Valhalla route (DRIVE or WALK), find the first same-mode Apple route that
     * passes the strict bidirectional same-corridor verification, then return that route
     * drawn on the smooth Apple polyline (exactly the basemap road) with 100% of the
     * Valhalla instruction set — maneuvers, lanes, roundabout exits — and Valhalla's own
     * typicalSeconds; only locations/alongMeters/distanceMeters/lanesAt are remapped onto
     * the Apple line by the verifier. Any doubt (different street, failed verification,
     * no Apple route) returns the untouched Valhalla route: streets are never mixed and
     * instructions never lost. Both providers were queried independently from the same
     * user endpoints; no geometry crosses between them before this proof.
     */
    fun alignValhallaToApple(
        valhallas: List<Route>,
        apples: List<Route>,
        via: List<LatLng> = emptyList(),
    ): List<Route> = valhallas.map { valhalla ->
        val aligned = apples.filter { it.mode == valhalla.mode }
            .firstNotNullOfOrNull { apple ->
                val verdict = when (valhalla.mode) {
                    TravelMode.DRIVE -> verify(apple, valhalla, via)
                    TravelMode.WALK -> verifyMode(apple, valhalla, via, null, TravelMode.WALK)
                    else -> null
                }
                verdict?.route?.copy(
                    id = valhalla.id,
                    typicalSeconds = valhalla.typicalSeconds,
                    guidanceSource = "valhalla",
                    guidanceFallbackReason = null,
                    guidanceBundle = false,
                )
            }
        aligned ?: valhalla
    }

    private fun mappedByIdentity(mapped: List<Pair<Maneuver, Double>>, target: Maneuver): Double? =
        mapped.firstOrNull { it.first === target }?.second

    /**
     * Bidirectional ordered corridor sampling (B-correction). Samples run from just after
     * the endpoint snap zone through just before the destination — short routes included —
     * at the route's vertices and maneuver branch points plus a bounded uniform stride.
     * Each sample must satisfy three things, not unsigned distance alone: proximity
     * (median/max/fraction stats as before), **ordered progress** (projected along-route
     * position never runs backwards beyond projection jitter, so a reversed traversal of
     * a shared segment or a loop rejoining out of order fails), and **tangent agreement**
     * where both lines are locally straight (a nearby parallel carriageway travelled in
     * the opposite direction, or an off-route departure leaving at an angle, fails even
     * while its distance stats still look plausible). Near bends the tangent test stands
     * down and progress/proximity carry the verdict. No length is exempt.
     */
    private fun corridorCheck(
        route: List<LatLng>, routeCum: DoubleArray, line: List<LatLng>, lineCum: DoubleArray,
        branchAlong: List<Double> = emptyList(),
    ): AppleGuideRejection? {
        val total = routeCum.last()
        if (total <= 0.0) return AppleGuideRejection.CORRIDOR_OFFSET
        val edge = minOf(10.0, total * 0.1)
        val step = maxOf(5.0, minOf(25.0, total / 240.0))
        val raw = mutableListOf<Double>()
        var at = edge
        while (at <= total - edge) {
            raw += at
            at += step
        }
        raw += total - edge
        // Vertices (bounded stride) and maneuver branch points are sampled explicitly:
        // a divergence that only exists between uniform samples still has to show here.
        val stride = maxOf(1, routeCum.size / 900)
        var vi = 0
        while (vi < routeCum.size) {
            val vertexAt = routeCum[vi]
            if (vertexAt in edge..(total - edge)) raw += vertexAt
            vi += stride
        }
        for (b in branchAlong) if (b in edge..(total - edge)) raw += b
        val positions = mutableListOf<Double>()
        for (v in raw.sorted()) {
            if (positions.isEmpty() || v - positions.last() > 1.0) positions += v
        }
        if (positions.isEmpty()) return AppleGuideRejection.CORRIDOR_OFFSET

        val backTol = maxOf(10.0, step * 0.75)
        val offsets = mutableListOf<Double>()
        var prevAlong = 0.0
        for (sampleAt in positions) {
            val p = Geo.project(Geo.point(route, sampleAt, routeCum), line, lineCum)
            offsets += p.offset
            if (p.along < prevAlong - backTol) return AppleGuideRejection.CORRIDOR_OFFSET
            prevAlong = maxOf(prevAlong, p.along)
            val routeBearing = localBearing(route, routeCum, sampleAt)
            val lineBearing = localBearing(line, lineCum, p.along)
            if (routeBearing != null && lineBearing != null &&
                !bendNear(route, routeCum, sampleAt) && !bendNear(line, lineCum, p.along) &&
                Geo.diff(routeBearing, lineBearing) > MAX_TANGENT_DIFF
            ) {
                return AppleGuideRejection.CORRIDOR_OFFSET
            }
        }
        val sorted = offsets.sorted()
        val median = sorted[sorted.size / 2]
        val within = offsets.count { it <= 30.0 }.toDouble() / offsets.size
        return if (median > MAX_MEDIAN_OFFSET || sorted.last() > MAX_SAMPLE_OFFSET ||
            within < MIN_FRACTION_WITHIN_30M
        ) {
            AppleGuideRejection.CORRIDOR_OFFSET
        } else null
    }

    /** Travel bearing in a ±15 m window around [along]; null when degenerate. */
    private fun localBearing(line: List<LatLng>, cum: DoubleArray, along: Double): Double? {
        val total = cum.last()
        val a = maxOf(0.0, along - 15.0)
        val b = minOf(total, along + 15.0)
        if (b - a < 5.0) return null
        val p = Geo.point(line, a, cum)
        val q = Geo.point(line, b, cum)
        if (p.distanceTo(q) < 3.0) return null
        return Geo.bearing(p, q)
    }

    /** True when travel direction changes materially within ±50 m of [along]. */
    private fun bendNear(line: List<LatLng>, cum: DoubleArray, along: Double): Boolean {
        val before = bearingAt(line, cum, along, before = true) ?: return false
        val after = bearingAt(line, cum, along, before = false) ?: return false
        return Geo.diff(before, after) > 25.0
    }

    /** Bearing of travel just before/after [along]: a 50 m window, null when unusable. */
    private fun bearingAt(line: List<LatLng>, cum: DoubleArray, along: Double, before: Boolean): Double? {
        val total = cum.last()
        val a = if (before) maxOf(0.0, along - 50.0) else along
        val b = if (before) along else minOf(total, along + 50.0)
        if (b - a < 5.0) return null
        val p = Geo.point(line, a, cum)
        val q = Geo.point(line, b, cum)
        if (p.distanceTo(q) < 3.0) return null
        return Geo.bearing(p, q)
    }
}
