package app.kite.core

import kotlin.math.abs

/** Monotonic exact-trip request guard: a late reply can never repaint a newer tap. */
object TransitExactTripRequests {
    fun next(current: Long): Long = current + 1L

    fun accepts(requestedId: Long, currentId: Long): Boolean =
        requestedId > 0L && requestedId == currentId
}

/** Where an ordered stop sits relative to the verified boarding occurrence. */
enum class ExactStopRole { BEFORE_BOARDING, BOARDING, ONWARD, TERMINAL }

/**
 * The exact selected run split at the boarding stop: quiet context before boarding and the
 * emphasized onward path after it. When the provider sent no usable geometry,
 * [geometryAvailable] is false and no segment is invented — the verified ordered stops
 * (in [fitPoints]) are the honest fallback.
 */
data class ExactTripSplit(
    val boardIndex: Int,
    val boardingStop: TransitStop,
    val terminalStop: TransitStop,
    val beforePath: List<LatLng>,
    val onwardPath: List<LatLng>,
    val geometryAvailable: Boolean,
    val fitPoints: List<LatLng>,
    /** The run's full ordered stop list, in travel order (immutable constructor state). */
    val orderedStops: List<TransitStop> = emptyList(),
) {
    /** Stops from the boarding occurrence onward, in travel order. */
    val onwardStops: List<TransitStop> get() = stopsFrom(boardIndex)

    fun stopsFrom(index: Int): List<TransitStop> =
        if (orderedStops.size > index) orderedStops.drop(index.coerceAtLeast(0)) else emptyList()

    fun role(index: Int, stopCount: Int): ExactStopRole = when {
        index < boardIndex -> ExactStopRole.BEFORE_BOARDING
        index == boardIndex -> ExactStopRole.BOARDING
        index == stopCount - 1 -> ExactStopRole.TERMINAL
        else -> ExactStopRole.ONWARD
    }

    /** Pre-boarding stops are context only; they can never be chosen as the alighting stop. */
    fun isSelectableAlighting(index: Int): Boolean = index > boardIndex
}

/**
 * F2 pure exact-trip rules: resolve the one boarding occurrence inside the selected run
 * (by stop id/name, then stop sequence, platform and departure-time proximity — loop
 * visits, branches and opposite directions stay distinct), split its geometry there, and
 * build antimeridian-safe framing bounds from that run alone.
 */
object TransitExactTripPolicy {

    fun roleOf(index: Int, boardIndex: Int, stopCount: Int): ExactStopRole = when {
        index < boardIndex -> ExactStopRole.BEFORE_BOARDING
        index == boardIndex -> ExactStopRole.BOARDING
        index == stopCount - 1 -> ExactStopRole.TERMINAL
        else -> ExactStopRole.ONWARD
    }

    fun isSelectableAlighting(index: Int, boardIndex: Int): Boolean = index > boardIndex

    /**
     * The index of the exact boarding occurrence, or null when no stop can be verified.
     * Identity facts are applied strongest-first so a loop's second visit, a branch stop
     * or the opposite direction's like-named stop is never substituted by line number.
     */
    fun resolveBoardIndex(stops: List<TransitStop>, boarding: TransitBoarding): Int? {
        if (stops.isEmpty()) return null
        var candidates = stops.indices.filter { index ->
            val stop = stops[index]
            val sameId = boarding.stopId != null && stop.id == boarding.stopId
            val sameName = Place.fold(stop.name.trim()) == Place.fold(boarding.stopName.trim())
            if (boarding.stopId != null && stops.any { it.id == boarding.stopId }) sameId else sameName
        }
        if (candidates.isEmpty()) return null

        boarding.stopSequence?.let { sequence ->
            val bySequence = candidates.filter { stops[it].sequence == sequence }
            if (bySequence.isNotEmpty()) candidates = bySequence
        }
        val platform = boarding.platform?.trim().orEmpty()
        if (platform.isNotEmpty()) {
            val byPlatform = candidates.filter { stops[it].platform?.trim().equals(platform, ignoreCase = true) == true }
            if (byPlatform.isNotEmpty()) candidates = byPlatform
        }
        val depart = boarding.depart
        if (depart != null) {
            fun distance(index: Int): Long {
                val at = stops[index].at ?: stops[index].scheduled ?: return Long.MAX_VALUE
                return abs(at - depart)
            }
            val best = candidates.minByOrNull { distance(it) } ?: return candidates.first()
            if (distance(best) != Long.MAX_VALUE) return best
        }
        return candidates.first()
    }

    /**
     * Split [leg]'s geometry at the verified boarding occurrence. A direction mismatch
     * (when both sides know their direction) refuses the split entirely — another run is
     * never substituted. Without provider geometry the split still reports the stops and
     * marks [ExactTripSplit.geometryAvailable] false.
     */
    fun split(leg: TransitLeg, boarding: TransitBoarding): ExactTripSplit? {
        val legDirection = leg.directionId?.trim().orEmpty()
        val boardingDirection = boarding.directionId?.trim().orEmpty()
        if (legDirection.isNotEmpty() && boardingDirection.isNotEmpty() && legDirection != boardingDirection) {
            return null
        }
        val stops = leg.stopTimes
        if (stops.size < 2) return null
        val boardIndex = resolveBoardIndex(stops, boarding) ?: return null
        val path = TransitGeometry.mapPath(leg)
        val boardingPoint = pointOf(stops[boardIndex])
        val terminalStop = stops.last()
        if (path == null || path.size < 2) {
            val points = stops.mapNotNull(::pointOf)
            return ExactTripSplit(
                boardIndex = boardIndex,
                boardingStop = stops[boardIndex],
                terminalStop = terminalStop,
                beforePath = emptyList(),
                onwardPath = emptyList(),
                geometryAvailable = false,
                fitPoints = points,
                orderedStops = stops,
            )
        }
        val vertices = stopVertexIndices(path, stops)
        val boardVertex = vertices.getOrElse(boardIndex) { 0 }
        val before = path.subList(0, (boardVertex + 1).coerceAtMost(path.size)).toMutableList()
        if (boardingPoint != null && before.isNotEmpty()) before[before.lastIndex] = boardingPoint
        val onward = path.drop(boardVertex.coerceAtMost(path.lastIndex)).toMutableList()
        if (boardingPoint != null && onward.isNotEmpty()) onward[0] = boardingPoint
        val fit = path.toMutableList()
        boardingPoint?.let { fit.add(it) }
        pointOf(terminalStop)?.let { fit.add(it) }
        return ExactTripSplit(
            boardIndex = boardIndex,
            boardingStop = stops[boardIndex],
            terminalStop = terminalStop,
            beforePath = before,
            onwardPath = onward,
            geometryAvailable = true,
            fitPoints = fit.distinct(),
            orderedStops = stops,
        )
    }

    private fun pointOf(stop: TransitStop): LatLng? =
        stop.lat?.let { lat -> stop.lng?.let { lng -> LatLng(lat, lng) } }

    /** Nearest path vertex per stop, scanned monotonically so loop revisits stay in order. */
    private fun stopVertexIndices(path: List<LatLng>, stops: List<TransitStop>): List<Int> {
        var from = 0
        return stops.map { stop ->
            val point = pointOf(stop)
            if (point == null) {
                from
            } else {
                var best = from
                var bestDistance = Double.POSITIVE_INFINITY
                for (index in from until path.size) {
                    val d = path[index].distanceTo(point)
                    if (d < bestDistance) {
                        bestDistance = d
                        best = index
                    }
                }
                from = best
                best
            }
        }
    }
}

/**
 * Antimeridian-safe bounds built strictly from the selected run's points (its geometry
 * plus boarding/terminal markers) — never user GPS, other vehicles or the network.
 * Longitude spans wrap through ±180° when that is the shorter way around.
 */
data class ExactTripBounds(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
) {
    val crossesDateLine: Boolean get() = east - west > 180.0 || west < -180.0 || east > 180.0
    val latSpan: Double get() = (north - south).coerceAtLeast(0.0)
    val lngSpan: Double get() = (east - west).coerceAtLeast(0.0)

    fun centerLatLng(): LatLng {
        val lng = normalizeLng(west + lngSpan / 2.0)
        return LatLng((south + north) / 2.0, lng)
    }

    fun contains(point: LatLng): Boolean {
        if (point.lat < south || point.lat > north) return false
        val relative = relativeLng(point.lng)
        return relative <= lngSpan + 1e-9
    }

    /** Longitude of [lng] measured eastward from [west], in `[0, 360)`. */
    fun relativeLng(lng: Double): Double {
        var relative = (lng - west) % 360.0
        if (relative < 0.0) relative += 360.0
        return relative
    }

    companion object {
        fun normalizeLng(lng: Double): Double {
            var value = lng % 360.0
            if (value > 180.0) value -= 360.0
            if (value < -180.0) value += 360.0
            return value
        }
    }
}

object ExactTripFramePolicy {

    fun bounds(points: List<LatLng>): ExactTripBounds? {
        val usable = points.filter { it.lat.isFinite() && it.lng.isFinite() }
        if (usable.isEmpty()) return null
        val south = usable.minOf { it.lat }
        val north = usable.maxOf { it.lat }
        val lngs = usable.map { ExactTripBounds.normalizeLng(it.lng) }.distinct().sorted()
        if (lngs.size == 1) {
            val only = lngs.single()
            return ExactTripBounds(south, only, north, only)
        }
        // The covered arc is everything except the largest empty gap (circular).
        var largestGap = -1.0
        var west = lngs.first()
        for (index in lngs.indices) {
            val current = lngs[index]
            val next = lngs[(index + 1) % lngs.size]
            val gap = if (index == lngs.lastIndex) next + 360.0 - current else next - current
            if (gap > largestGap) {
                largestGap = gap
                west = next
            }
        }
        val east = west + (360.0 - largestGap)
        return ExactTripBounds(south, west, north, east)
    }

    /** Fit points for the selected run only; [fromBoardingOnly] trims to the onward path. */
    fun fitPoints(split: ExactTripSplit, fromBoardingOnly: Boolean): List<LatLng> {
        if (!fromBoardingOnly) return split.fitPoints
        if (split.geometryAvailable && split.onwardPath.size >= 2) return split.onwardPath
        return split.stopsFrom(split.boardIndex).mapNotNull { stop ->
            stop.lat?.let { lat -> stop.lng?.let { lng -> LatLng(lat, lng) } }
        }
    }

    fun runBounds(split: ExactTripSplit, fromBoardingOnly: Boolean): ExactTripBounds? =
        bounds(fitPoints(split, fromBoardingOnly))

    /**
     * True when the run already fills the visible (unobscured) rectangle closely: fully
     * inside it and occupying a tight-but-not-edge-to-edge share of it. The camera then
     * stays put instead of animating a needless refit.
     */
    fun alreadyFitsClosely(
        run: ExactTripBounds,
        visibleSouth: Double,
        visibleWest: Double,
        visibleNorth: Double,
        visibleEast: Double,
        minFill: Double = 0.65,
        maxFill: Double = 0.94,
    ): Boolean {
        val visibleLatSpan = (visibleNorth - visibleSouth).coerceAtLeast(0.0)
        var visibleLngSpan = visibleEast - visibleWest
        if (visibleLngSpan < 0.0) visibleLngSpan += 360.0
        if (visibleLatSpan <= 0.0 || visibleLngSpan <= 0.0) return false
        if (run.south < visibleSouth || run.north > visibleNorth) return false
        val westRelative = positiveMod(run.west - visibleWest)
        val eastRelative = westRelative + run.lngSpan
        if (eastRelative > visibleLngSpan + 1e-9) return false
        val fillLat = run.latSpan / visibleLatSpan
        val fillLng = run.lngSpan / visibleLngSpan
        val fill = maxOf(fillLat, fillLng)
        return fill in minFill..maxFill
    }

    private fun positiveMod(value: Double): Double {
        var result = value % 360.0
        if (result < 0.0) result += 360.0
        return result
    }
}
