package app.kite.core

import kotlin.math.abs
import kotlin.math.hypot

/** Which basemap a route stroke is drawn over. Satellite imagery needs a much stronger casing. */
enum class RouteBackdrop { LIGHT, DARK, SATELLITE }

/** One route stroke's core and casing, independent of renderer. Widths are renderer points/pixels. */
data class RouteLinePaint(
    val core: Long,
    val casing: Long,
    val coreWidth: Double,
    val casingWidth: Double,
    val alpha: Double = 1.0,
)

/**
 * C3 palette and casing policy shared by MapLibre and Apple Maps.
 *
 * Selected is cyan, alternatives alternate violet / contrasting blue. Every colour is tuned for
 * its basemap and every core has a casing wider than the stroke so the line survives bright
 * satellite imagery. Transit provider colours deliberately stay in [TransitStyle].
 */
object RouteAlternativeStyle {
    const val SELECTED_LIGHT = 0x007C91L
    const val SELECTED_DARK = 0x4DE3FFL
    const val SELECTED_SATELLITE = 0x00E5FFL

    const val VIOLET_LIGHT = 0x6D28D9L
    const val VIOLET_DARK = 0xB794F6L
    const val VIOLET_SATELLITE = 0xC084FCL
    const val BLUE_LIGHT = 0x1D4ED8L
    const val BLUE_DARK = 0x60A5FAL
    const val BLUE_SATELLITE = 0x38BDF8L

    const val SELECTED_CASING_LIGHT = 0x04262EL
    const val SELECTED_CASING_DARK = 0x001318L
    const val SELECTED_CASING_SATELLITE = 0x000000L
    const val ALT_CASING_LIGHT = 0x0B1220L
    const val ALT_CASING_DARK = 0x08040DL
    const val ALT_CASING_SATELLITE = 0x000000L

    const val SELECTED_WIDTH = RouteLineScale.NAVIGATION_CORE_WIDTH
    const val ALT_WIDTH = 5.8

    /** Satellite imagery changes brightness under the line, so the casing grows with it. */
    fun casingExtra(backdrop: RouteBackdrop): Double = when (backdrop) {
        RouteBackdrop.LIGHT, RouteBackdrop.DARK -> 2.2
        RouteBackdrop.SATELLITE -> 3.4
    }

    /** Diverged stretches get a visibly thicker stroke and casing, still thinner than selected. */
    const val DIVERGED_EXTRA_WIDTH = 0.8

    fun backdrop(dark: Boolean, satellite: Boolean): RouteBackdrop = when {
        satellite -> RouteBackdrop.SATELLITE
        dark -> RouteBackdrop.DARK
        else -> RouteBackdrop.LIGHT
    }

    fun selected(backdrop: RouteBackdrop): RouteLinePaint {
        val core = when (backdrop) {
            RouteBackdrop.LIGHT -> SELECTED_LIGHT
            RouteBackdrop.DARK -> SELECTED_DARK
            RouteBackdrop.SATELLITE -> SELECTED_SATELLITE
        }
        val casing = when (backdrop) {
            RouteBackdrop.LIGHT -> SELECTED_CASING_LIGHT
            RouteBackdrop.DARK -> SELECTED_CASING_DARK
            RouteBackdrop.SATELLITE -> SELECTED_CASING_SATELLITE
        }
        return RouteLinePaint(
            core = core,
            casing = casing,
            coreWidth = SELECTED_WIDTH,
            casingWidth = SELECTED_WIDTH + casingExtra(backdrop),
        )
    }

    /** Index 0 violet, 1 contrasting blue, cycling cleanly for 3+ alternatives. */
    fun alternative(index: Int, backdrop: RouteBackdrop): RouteLinePaint {
        val violet = index % 2 == 0
        val core = when {
            violet && backdrop == RouteBackdrop.LIGHT -> VIOLET_LIGHT
            violet && backdrop == RouteBackdrop.DARK -> VIOLET_DARK
            violet -> VIOLET_SATELLITE
            backdrop == RouteBackdrop.LIGHT -> BLUE_LIGHT
            backdrop == RouteBackdrop.DARK -> BLUE_DARK
            else -> BLUE_SATELLITE
        }
        val casing = when (backdrop) {
            RouteBackdrop.LIGHT -> ALT_CASING_LIGHT
            RouteBackdrop.DARK -> ALT_CASING_DARK
            RouteBackdrop.SATELLITE -> ALT_CASING_SATELLITE
        }
        return RouteLinePaint(
            core = core,
            casing = casing,
            coreWidth = ALT_WIDTH,
            casingWidth = ALT_WIDTH + casingExtra(backdrop),
        )
    }

    /** A previewed alternative brightens its own hue; it never borrows the selected cyan. */
    fun alternativePreview(index: Int, backdrop: RouteBackdrop): Long {
        val base = alternative(index, backdrop).core
        return when (backdrop) {
            RouteBackdrop.LIGHT -> lighten(base, 0.18)
            RouteBackdrop.DARK -> lighten(base, 0.16)
            RouteBackdrop.SATELLITE -> lighten(base, 0.10)
        }
    }

    fun selectedCasing(backdrop: RouteBackdrop): Long = selected(backdrop).casing
    fun alternativeCasing(backdrop: RouteBackdrop): Long = alternative(0, backdrop).casing

    /** Width of the extra stroke drawn only on a diverged stretch. */
    fun divergedWidth(index: Int, backdrop: RouteBackdrop): Double =
        alternative(index, backdrop).coreWidth + DIVERGED_EXTRA_WIDTH

    private fun lighten(color: Long, amount: Double): Long {
        fun channel(shift: Int): Long {
            val v = (color shr shift) and 0xFF
            val lifted = v + (255 - v) * amount.coerceIn(0.0, 1.0)
            return kotlin.math.round(lifted).toLong().coerceIn(0, 255)
        }
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}

/**
 * Where an alternative genuinely leaves the selected route. Used only to draw a thicker stroke
 * on the diverged stretch; the accepted navigation line and its progress slices are untouched.
 */
object RouteDivergence {
    /** Closer than this to the selected route is the shared corridor. */
    const val SHARED_METERS = 18.0
    /** A short spur at a junction is not a meaningful divergence. */
    const val MIN_RUN_METERS = 30.0

    fun segments(
        route: List<LatLng>,
        reference: List<LatLng>,
        sharedMeters: Double = SHARED_METERS,
        minRunMeters: Double = MIN_RUN_METERS,
    ): List<List<LatLng>> {
        if (route.size < 2 || reference.size < 2) return emptyList()
        // A route can carry thousands of vertices; enough reference samples to tell a shared
        // corridor from a fork keep this O(route × 600) instead of the full product.
        val ref = thin(reference)
        val refCum = Geo.cumulative(ref)
        val cum = Geo.cumulative(route)
        val diverged = route.map { Geo.project(it, ref, refCum).offset >= sharedMeters }
        val out = mutableListOf<List<LatLng>>()
        var start = -1
        for (i in 0..route.size) {
            val isDiverged = i < route.size && diverged[i]
            if (isDiverged && start < 0) start = i
            if (!isDiverged && start >= 0) {
                val end = i - 1
                if (end > start && cum[end] - cum[start] >= minRunMeters) {
                    out.add(route.subList((start - 1).coerceAtLeast(0), (end + 2).coerceAtMost(route.size)))
                }
                start = -1
            }
        }
        return out.filter { it.size >= 2 }
    }

    /** At most [MAX_REFERENCE_SAMPLES] evenly spaced vertices, endpoints preserved. */
    private fun thin(line: List<LatLng>): List<LatLng> {
        if (line.size <= MAX_REFERENCE_SAMPLES) return line
        val step = (line.size - 1).toDouble() / (MAX_REFERENCE_SAMPLES - 1)
        val out = ArrayList<LatLng>(MAX_REFERENCE_SAMPLES)
        for (i in 0 until MAX_REFERENCE_SAMPLES) {
            val at = (i * step).toInt().coerceIn(0, line.lastIndex)
            if (out.lastOrNull() != line[at]) out.add(line[at])
        }
        return out
    }

    const val MAX_REFERENCE_SAMPLES = 600
}

/** A chosen route-time bubble. [separationMeters] is distance from every other route line. */
data class RouteLabelPick(
    val routeId: String,
    val point: LatLng,
    val alongMeters: Double,
    val separationMeters: Double,
    val screenGapPx: Double,
)

/**
 * C3 collision-aware time bubbles. Labels are placed selected-first, then each alternative, on a
 * point that is far from the other route lines (a distinct segment, not the shared corridor) and
 * far enough on screen from the labels already placed. Pure: each renderer supplies its own
 * projection; without one the geographic separation still keeps labels on distinct stretches.
 */
object RouteLabelPlanner {
    const val MIN_LABEL_GAP_PX = 64.0
    /** Without a projection, labels still keep at least this much geographic daylight. */
    const val MIN_LABEL_GAP_METERS = 120.0
    const val SAMPLES = 21
    const val START_FRACTION = 0.12
    const val END_FRACTION = 0.86

    fun plan(
        routes: List<Route>,
        selectedId: String?,
        project: ((LatLng) -> Pair<Double, Double>?)? = null,
        minGapPx: Double = MIN_LABEL_GAP_PX,
        minGapMeters: Double = MIN_LABEL_GAP_METERS,
    ): Map<String, LatLng> = picks(routes, selectedId, project, minGapPx, minGapMeters).associate { it.routeId to it.point }

    fun picks(
        routes: List<Route>,
        selectedId: String?,
        project: ((LatLng) -> Pair<Double, Double>?)? = null,
        minGapPx: Double = MIN_LABEL_GAP_PX,
        minGapMeters: Double = MIN_LABEL_GAP_METERS,
    ): List<RouteLabelPick> {
        val usable = routes.filter { it.polyline.size >= 2 }
        if (usable.isEmpty()) return emptyList()
        val ordered = buildList {
            usable.firstOrNull { it.id == selectedId }?.let { add(it) }
            usable.filter { it.id != selectedId }.forEach { add(it) }
        }
        val cumByRoute = ordered.associate { it.id to Geo.cumulative(it.polyline) }
        val chosen = mutableListOf<RouteLabelPick>()
        val chosenScreen = mutableListOf<Pair<Double, Double>>()
        for (route in ordered) {
            val cum = cumByRoute.getValue(route.id)
            val total = cum.lastOrNull() ?: continue
            if (total <= 0.0) continue
            val others = ordered.filter { it.id != route.id }.map {
                it.polyline to cumByRoute.getValue(it.id)
            }
            data class Candidate(
                val point: LatLng,
                val along: Double,
                val separation: Double,
                val gap: Double,
                val geoGap: Double,
                val score: Double,
            )
            val candidates = (0 until SAMPLES).map { i ->
                val fraction = START_FRACTION + (END_FRACTION - START_FRACTION) * i / (SAMPLES - 1).toDouble()
                val along = total * fraction
                val point = Geo.point(route.polyline, along, cum)
                val separation = others.minOfOrNull { (line, lineCum) ->
                    Geo.project(point, line, lineCum).offset
                } ?: 0.0
                val screen = project?.invoke(point)
                val gap = if (screen == null) Double.MAX_VALUE else
                    chosenScreen.minOfOrNull { (x, y) -> hypot(screen.first - x, screen.second - y) }
                        ?: Double.MAX_VALUE
                val geoGap = chosen.minOfOrNull { point.distanceTo(it.point) } ?: Double.MAX_VALUE
                // A point near the middle of the route is preferable, but never over separation
                // or over a label collision. Geographic distance also keeps labels apart when the
                // renderer has no projection yet (first frame, detached map).
                val centrality = 1.0 - abs(fraction - 0.46) / 0.46
                val gapScore = if (gap == Double.MAX_VALUE) 0.0 else gap.coerceAtMost(minGapPx)
                val geoScore = if (geoGap == Double.MAX_VALUE) 0.0 else geoGap.coerceAtMost(600.0) * 0.3
                Candidate(point, along, separation, gap, geoGap,
                    separation + centrality * 40.0 + gapScore * 1.5 + geoScore)
            }
            val collisionFree = candidates.filter { it.gap >= minGapPx && it.geoGap >= minGapMeters }
            val pool = collisionFree.ifEmpty {
                candidates.filter { it.gap >= minGapPx }.ifEmpty { candidates }
            }
            val best = pool.maxWithOrNull(
                compareBy<Candidate> { it.score }.thenBy { -it.along },
            ) ?: continue
            val pick = RouteLabelPick(
                routeId = route.id,
                point = best.point,
                alongMeters = best.along,
                separationMeters = best.separation,
                screenGapPx = if (best.gap == Double.MAX_VALUE) 0.0 else best.gap,
            )
            chosen.add(pick)
            project?.invoke(best.point)?.let { chosenScreen.add(it) }
        }
        return chosen
    }
}

/**
 * C3 unified line hit testing. On a shared corridor the selected route wins, so a buried
 * alternative can never steal the tap; a diverged alternative wins only when it is clearly the
 * nearer line (by [SHARED_BIAS_METERS]). The same rule is mirrored in `AppleMapHost.swift`.
 */
object RouteHitTesting {
    const val SHARED_BIAS_METERS = 8.0

    /** True when a tap that could mean either route belongs to the selected one. */
    fun prefersSelected(
        selectedMeters: Double,
        alternativeMeters: Double,
    ): Boolean = prefersSelected(selectedMeters, alternativeMeters, SHARED_BIAS_METERS)

    /** True when a tap that could mean either route belongs to the selected one. */
    fun prefersSelected(
        selectedMeters: Double,
        alternativeMeters: Double,
        biasMeters: Double,
    ): Boolean = selectedMeters.isFinite() &&
        (!alternativeMeters.isFinite() || selectedMeters <= alternativeMeters + biasMeters)

    /**
     * The winning index from per-route tap distances, where a non-finite value means "not hit".
     * Returns null when nothing is in reach.
     */
    fun chooseIndex(
        distances: List<Double?>,
        selectedIndex: Int,
        biasMeters: Double = SHARED_BIAS_METERS,
    ): Int? {
        fun value(i: Int): Double = distances.getOrNull(i) ?: Double.POSITIVE_INFINITY
        val nearestAlternative = distances.indices
            .filter { it != selectedIndex && value(it).isFinite() }
            .minByOrNull { value(it) }
        val selected = value(selectedIndex)
        if (selected.isFinite() && (nearestAlternative == null ||
                prefersSelected(selected, value(nearestAlternative), biasMeters))
        ) {
            return selectedIndex
        }
        return nearestAlternative
    }
}

/**
 * Coarse identity for a label placement. A 60fps pan/GPS tick must not re-run the 21-sample
 * projection across every route; placement is recomputed only when the route set/labels, a
 * meaningful zoom/rotation/tilt step, or a quarter-viewport pan bucket changes.
 */
object RouteLabelCacheKey {
    const val ZOOM_STEP = 0.5
    const val ANGLE_STEP_DEGREES = 15.0
    const val PAN_FRACTION = 0.25
    const val PROGRESS_STEP_METERS = 100.0

    fun build(
        routeIds: List<String>,
        labels: List<String>,
        selectedId: String?,
        previewIndex: Int?,
        center: LatLng?,
        zoom: Double,
        bearing: Double,
        tilt: Double,
        north: Double,
        south: Double,
        east: Double,
        west: Double,
        progressMeters: Double = 0.0,
    ): String {
        val zoomBucket = (zoom / ZOOM_STEP).toInt()
        val bearingBucket = (((bearing % 360.0) + 360.0) % 360.0 / ANGLE_STEP_DEGREES).toInt()
        val tiltBucket = (tilt.coerceAtLeast(0.0) / ANGLE_STEP_DEGREES).toInt()
        val latStep = ((north - south).coerceAtLeast(0.0)) * PAN_FRACTION
        val lngStep = ((east - west).coerceAtLeast(0.0)) * PAN_FRACTION
        val latBucket = if (center != null && latStep > 0.0) (center.lat / latStep).toInt() else 0
        val lngBucket = if (center != null && lngStep > 0.0) (center.lng / lngStep).toInt() else 0
        val progressBucket = (progressMeters / PROGRESS_STEP_METERS).toInt()
        val routePart = routeIds.zip(labels).joinToString("|") { (id, label) -> "$id:$label" }
        return "$routePart:${selectedId.orEmpty()}:${previewIndex ?: -1}:" +
            "z$zoomBucket:b$bearingBucket:t$tiltBucket:p$latBucket,$lngBucket:r$progressBucket"
    }
}
