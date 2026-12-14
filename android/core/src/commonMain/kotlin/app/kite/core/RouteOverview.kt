package app.kite.core

import kotlinx.coroutines.CancellationException

/** Why a maneuver deserves a junction preview, from its own provider type/lanes only. */
enum class JunctionKind { ROUNDABOUT, RAMP, FORK, KEEP, MERGE, LANE_GUIDED, UTURN }

/**
 * One row of the scrollable planner overview. [originalIndex] is the maneuver's index in
 * [Route.maneuvers] (silent name-change steps are folded into the previous row exactly like
 * the existing steps list, so the row still opens the right maneuver).
 */
data class OverviewStep(
    val originalIndex: Int,
    val type: ManeuverType,
    val instruction: String,
    val road: String?,
    val alongMeters: Double,
    val distanceMeters: Double,
    val complexKind: JunctionKind?,
    /** True only when [LaneGuide.strip] accepts this maneuver's own usable lanes. */
    val hasVerifiedLanes: Boolean,
)

/**
 * Restriction evidence for one route. Every field here is copied from real evidence:
 * provider toll evidence (never inferred), the built-in charge/clean-air shapes the route
 * actually enters, roads the user tapped to avoid, and avoid options actually requested.
 * Ferry/stairs/unpaved flags require those very words in the route's own maneuver text —
 * absence of evidence is reported as absence, never as a restriction.
 */
data class RouteRestrictions(
    val tollEvidence: TollEvidence,
    val tollNames: List<String>,
    val cleanAirZoneNames: List<String>,
    val chargeNames: List<String>,
    val avoidedRoadNames: List<String>,
    val requestedAvoidOptions: Set<RouteOption>,
    val ferryEvidence: Boolean,
    val stairsEvidence: Boolean,
    val unpavedEvidence: Boolean,
) {
    val hasAnyEvidence: Boolean get() =
        tollNames.isNotEmpty() || cleanAirZoneNames.isNotEmpty() || chargeNames.isNotEmpty() ||
            avoidedRoadNames.isNotEmpty() || ferryEvidence || stairsEvidence || unpavedEvidence
}

/**
 * Walking/cycling elevation from real samples only. A summary exists only when at least
 * two finite samples were really fetched; missing data yields null upstream, never zeros
 * dressed up as a flat route.
 */
data class ElevationSummary(
    val ascentMeters: Double,
    val descentMeters: Double,
    val minMeters: Double,
    val maxMeters: Double,
    val samples: Int,
)

object ElevationSupport {
    /**
     * Summarize ordered height samples. Null (honest "unavailable") when there are fewer
     * than two samples or any sample is non-finite/out of physical range — never fabricated.
     */
    fun summarize(heights: List<Double>): ElevationSummary? {
        if (heights.size < 2) return null
        if (heights.any { !it.isFinite() || it < -500.0 || it > 9_000.0 }) return null
        var ascent = 0.0
        var descent = 0.0
        for (i in 1 until heights.size) {
            val d = heights[i] - heights[i - 1]
            if (d > 0) ascent += d else descent -= d
        }
        return ElevationSummary(ascent, descent, heights.min(), heights.max(), heights.size)
    }

    /**
     * Parse Valhalla `/height` `range_height` pairs (`[distanceKm, heightMeters]`, in travel
     * order) or a plain height list / maps carrying `height`/`elevation`. Anything else —
     * including an answer with no usable heights — is null, never invented numbers.
     */
    fun parseHeightResponse(root: Map<String, Any?>?): ElevationSummary? {
        if (root == null) return null
        (root["range_height"] as? List<*>)?.let { pairs ->
            val heights = pairs.mapNotNull { item ->
                (item as? List<*>)?.getOrNull(1)?.num()
            }
            summarize(heights)?.let { return it }
        }
        (root["height"] as? List<*>)?.let { list ->
            val heights = list.mapNotNull { item ->
                when (item) {
                    is Number -> item.toDouble()
                    is Map<*, *> -> (item["height"] as? Number)?.toDouble()
                        ?: (item["elevation"] as? Number)?.toDouble()
                    else -> null
                }
            }
            summarize(heights)?.let { return it }
        }
        return null
    }
}

/** Real Valhalla `/height` samples for a walk/bike line, with honest failure as null. */
object ValhallaHeight {
    private val client by lazy { Http.client(10) }

    fun endpoint(): String {
        val base = ValhallaRouting.endpoint
        return if (base.endsWith("/route")) base.removeSuffix("/route") + "/height" else "$base/height"
    }

    /** Bounded, evenly spaced shape: the height endpoint needs the route, not every vertex. */
    internal fun sampleShape(line: List<LatLng>, maxPoints: Int = 100): List<LatLng> {
        if (line.size <= maxPoints) return line
        val cum = Geo.cumulative(line)
        val total = cum.last()
        if (total <= 0) return listOf(line.first(), line.last())
        return (0..maxPoints).map { Geo.point(line, total * it / maxPoints, cum) }
    }

    /**
     * `/height` takes only `shape` + `range` here: `costing` is not a height parameter, and
     * a fixed `resample_distance` would explode a long route into thousands of points
     * (40 km at 25 m = 1,600+). [sampleShape] already bounds the shape to ~100 evenly
     * spaced points; `range=true` is what makes the answer carry `range_height`.
     */
    internal fun requestBody(line: List<LatLng>): Map<String, Any?> = mapOf(
        "shape" to sampleShape(line).map { mapOf("lat" to it.lat, "lon" to it.lng) },
        "range" to true,
    )

    /**
     * Fetch elevation for [line]. Cancellation always propagates (the caller owns the
     * timeout); every other failure — offline, bad answer, no heights — is null so the UI
     * can say "unavailable" instead of inventing a profile.
     */
    suspend fun fetch(line: List<LatLng>): ElevationSummary? {
        if (line.size < 2) return null
        val response = try {
            Http.post(
                endpoint(),
                Json.write(requestBody(line)).encodeToByteArray(),
                "application/json",
                headers = mapOf("User-Agent" to "KiteMaps/0.8.2"),
                client = client,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (!response.ok) return null
        return ElevationSupport.parseHeightResponse(Json.obj(response.text))
    }
}

/**
 * Small bounded cache of real elevation summaries, keyed by route identity + geometry
 * revision, so a replan with different roads can never reuse the old route's numbers.
 */
class ElevationCache(private val capacity: Int = 16) {
    private val entries = LinkedHashMap<String, ElevationSummary>()

    fun key(routeId: String, line: List<LatLng>): String = "$routeId:${Geo.revision(line)}"

    fun get(key: String): ElevationSummary? = entries[key]

    fun put(key: String, summary: ElevationSummary) {
        entries[key] = summary
        while (entries.size > capacity.coerceAtLeast(1)) {
            entries.remove(entries.keys.first())
        }
    }

    fun clear() = entries.clear()
}

/** C8 planner overview: ordered steps, evidenced restrictions, junction preview framing. */
object RouteOverview {
    /** Provider maneuver types that are junctions worth previewing on their own. */
    fun complexKind(maneuver: Maneuver): JunctionKind? = when (maneuver.type) {
        ManeuverType.ROUNDABOUT -> JunctionKind.ROUNDABOUT
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT -> JunctionKind.RAMP
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT -> JunctionKind.FORK
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT -> JunctionKind.KEEP
        ManeuverType.MERGE -> JunctionKind.MERGE
        ManeuverType.UTURN -> JunctionKind.UTURN
        else -> if (hasVerifiedLanes(maneuver)) JunctionKind.LANE_GUIDED else null
    }

    fun isComplex(maneuver: Maneuver): Boolean = complexKind(maneuver) != null

    /**
     * Verified lanes only: [LaneGuide.strip] already rejects synthetic merge geometry,
     * single lanes and lanes without indications, so a junction is never called
     * lane-guided from road width or a lane count.
     */
    fun hasVerifiedLanes(maneuver: Maneuver): Boolean = LaneGuide.strip(maneuver) != null

    /**
     * The ordered scrollable overview. Silent steps fold their distance into the previous
     * row (the same rule as the existing steps list); every row keeps the original
     * maneuver index it opens.
     */
    fun steps(route: Route, from: Int = 0): List<OverviewStep> {
        val out = mutableListOf<OverviewStep>()
        val start = from.coerceIn(0, route.maneuvers.size)
        for (i in start until route.maneuvers.size) {
            val m = route.maneuvers[i]
            if (m.silent && out.isNotEmpty()) {
                val last = out.last()
                out[out.lastIndex] = last.copy(distanceMeters = last.distanceMeters + m.distanceMeters)
            } else if (!m.silent) {
                out += OverviewStep(
                    originalIndex = i,
                    type = m.type,
                    instruction = m.instruction,
                    road = m.road,
                    alongMeters = m.alongMeters,
                    distanceMeters = m.distanceMeters,
                    complexKind = complexKind(m),
                    hasVerifiedLanes = hasVerifiedLanes(m),
                )
            }
        }
        return out
    }

    fun complexSteps(route: Route): List<OverviewStep> = steps(route).filter { it.complexKind != null }

    /**
     * The evidenced restriction summary for [route]:
     * - tolls come only from [RouteTollInfo] (UNKNOWN stays unknown — no "no tolls" claim);
     * - clean-air zones and road charges are the built-in shapes this polyline really enters
     *   (driving only — a walked-through zone is not a car charge);
     * - avoided roads are exactly the names the user tapped to avoid ([avoidNames]);
     * - requested avoidances are the active [RouteOptions] for the mode, labelled as
     *   requests, never as features found on the route;
     * - ferry/stairs/unpaved require those words in the route's own maneuver text.
     */
    fun restrictions(
        route: Route,
        tollInfo: RouteTollInfo = RouteTollInfo(),
        cleanCar: Boolean = false,
        avoidNames: List<String> = emptyList(),
        options: RouteOptions? = null,
    ): RouteRestrictions {
        val drive = route.mode == TravelMode.DRIVE
        val texts = route.maneuvers.map { ("${it.instruction} ${it.road.orEmpty()}").lowercase() }
        fun evidenced(vararg words: String): Boolean = texts.any { t -> words.any { it in t } }
        val requested = options?.active(route.mode).orEmpty()
        return RouteRestrictions(
            tollEvidence = tollInfo.evidence,
            tollNames = if (tollInfo.evidence == TollEvidence.HAS_TOLLS) tollInfo.names.filter { it.isNotBlank() }.distinct() else emptyList(),
            cleanAirZoneNames = if (drive) CleanAirZones.on(route.polyline, cleanCar).map { it.name }.distinct() else emptyList(),
            chargeNames = if (drive) RoadCharges.on(route.polyline).map { it.name }.distinct() else emptyList(),
            avoidedRoadNames = avoidNames.filter { it.isNotBlank() }.distinct(),
            requestedAvoidOptions = requested,
            ferryEvidence = evidenced("ferry"),
            stairsEvidence = evidenced("stair"),
            unpavedEvidence = evidenced("unpaved", "gravel", "dirt road", "dirt track"),
        )
    }

    /**
     * Junction preview framing reusing [PreviewCamera] math (the navigation preview's own
     * geometry): the piece runs from 90 m before the maneuver to just past it — or past the
     * roundabout exit when this maneuver enters a roundabout — and the arrival bearing
     * points up-screen. Null when the maneuver index or geometry is unusable.
     */
    fun previewFrame(
        route: Route,
        maneuverIndex: Int,
        freeWidthDp: Float,
        freeHeightDp: Float,
    ): PreviewFrame? {
        val maneuver = route.maneuvers.getOrNull(maneuverIndex) ?: return null
        val line = route.polyline
        if (line.size < 2) return null
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val projected = Geo.projectNear(maneuver.location, line, cum, maneuver.alongMeters, 90.0)
        val anchorAlong = (if (projected.offset <= 35.0) projected.along else maneuver.alongMeters)
            .coerceIn(0.0, total)
        val anchor = Geo.point(line, anchorAlong, cum)
        val exit = if (maneuver.type == ManeuverType.ROUNDABOUT && !maneuver.leavesRoundabout) {
            route.maneuvers.drop(maneuverIndex + 1)
                .firstOrNull { it.leavesRoundabout && it.alongMeters > anchorAlong }
        } else null
        val after = when {
            exit != null -> minOf(total, exit.alongMeters + 45.0)
            maneuver.type == ManeuverType.ARRIVE -> minOf(total, anchorAlong + 120.0)
            else -> minOf(total, anchorAlong + 150.0)
        }
        val piece = Geo.slice(line, maxOf(0.0, anchorAlong - 90.0), after, cum)
        if (piece.size < 2) return null
        val bearing = PreviewCamera.arrivalBearing(line, anchorAlong, maneuver.bearingBefore) ?: 0.0
        return PreviewCamera.frame(piece, anchor, bearing, freeWidthDp, freeHeightDp)
    }
}

/** A camera position frozen in core terms (the shared `CameraPosition` maps 1:1 onto this). */
data class CameraSnapshot(
    val target: LatLng,
    val zoom: Double,
    val bearing: Double,
    val tilt: Double,
    val padding: List<Double> = listOf(0.0, 0.0, 0.0, 0.0),
)

/**
 * What planner junction preview must restore: the selected route index, the sheet detent
 * (by name — the shared layer owns the enum) and the exact camera when preview opened.
 */
data class PlannerPreviewSnapshot(
    val selectedRouteIndex: Int,
    val detentName: String,
    val camera: CameraSnapshot?,
)

/**
 * C8 state/camera restore contract as a pure state machine.
 *
 * Entering preview snapshots once — a second enter while active never overwrites the
 * original (prev/next moves only change [maneuverIndex]). Dismissing returns the exact
 * original snapshot and clears the session, so Close/Back can restore selection, detent
 * and camera, and a route change can end the preview without leaving stale pins. After a
 * dismiss a fresh preview snapshots afresh. Pure: no map, no navigation state is touched
 * here, so active guidance can never be corrupted by planner preview bookkeeping.
 */
class PlannerPreviewSession {
    var snapshot: PlannerPreviewSnapshot? = null
        private set
    var routeId: String? = null
        private set
    var maneuverIndex: Int? = null
        private set

    val active: Boolean get() = snapshot != null

    /** Snapshot the planner state and open on [maneuverIndex]. False when already previewing. */
    fun enter(snapshot: PlannerPreviewSnapshot, routeId: String, maneuverIndex: Int): Boolean {
        if (active || maneuverIndex < 0) return false
        this.snapshot = snapshot
        this.routeId = routeId
        this.maneuverIndex = maneuverIndex
        return true
    }

    /** Prev/next inside the preview: only the maneuver moves, the snapshot never does. */
    fun moveTo(maneuverIndex: Int): Boolean {
        if (!active || maneuverIndex < 0) return false
        this.maneuverIndex = maneuverIndex
        return true
    }

    /**
     * End the preview, returning the original snapshot for the caller to restore
     * (selection + detent + camera). Null when no preview was active.
     */
    fun dismiss(): PlannerPreviewSnapshot? {
        val taken = snapshot
        snapshot = null
        routeId = null
        maneuverIndex = null
        return taken
    }

    /**
     * A route change ends any preview exactly like a dismiss: the caller gets the snapshot
     * back (detent/camera restore) and applies its own new selection afterwards — the
     * preview itself never invents a selection or keeps pointing at the old route.
     */
    fun onRouteChanged(): PlannerPreviewSnapshot? = dismiss()

    /** Discard without restoring (the planner itself isClosing); same cleanup as [dismiss]. */
    fun clear() {
        dismiss()
    }
}
