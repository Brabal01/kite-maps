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

/** Outcome of matching a provider service to an exact departure's boarding identity. */
enum class ExactRideResolution { MATCHED, DIRECTION_MISMATCH, UNIDENTIFIED }

data class ExactRideMatch(val ride: TransitLeg?, val resolution: ExactRideResolution) {
    val matched: Boolean get() = resolution == ExactRideResolution.MATCHED && ride != null
}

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
     * Verify that [ride] really is the board's run/direction: matching direction ids when both
     * sides know them, matching headsign/terminal names when both know them, and a boarding call
     * in the ride's ordered stops that still has onward travel (and matches the boarding sequence
     * when the provider gave distinct sequences). This is what stops Oběhy (where directionId is
     * absent) from silently substituting the opposite-direction run via firstOrNull().
     */
    /** Headsign/terminus equality tolerant of shorthand ("D" vs "Stop D") but not opposites. */
    fun destinationCompatible(a: String?, b: String?): Boolean {
        val x = Place.fold(a?.trim().orEmpty())
        val y = Place.fold(b?.trim().orEmpty())
        if (x.isEmpty() || y.isEmpty()) return true
        if (x == y) return true
        return y.endsWith(" $x") || x.endsWith(" $y")
    }

    fun verifyRide(ride: TransitLeg, boarding: TransitBoarding): ExactRideResolution {
        val legLine = Place.fold(ride.line.trim())
        val boardLine = Place.fold(boarding.line.trim())
        if (legLine.isNotEmpty() && boardLine.isNotEmpty() && legLine != boardLine) {
            return ExactRideResolution.DIRECTION_MISMATCH
        }
        val legDirection = ride.directionId?.trim().orEmpty()
        val boardDirection = boarding.directionId?.trim().orEmpty()
        if (legDirection.isNotEmpty() && boardDirection.isNotEmpty() && legDirection != boardDirection) {
            return ExactRideResolution.DIRECTION_MISMATCH
        }
        val legHead = Place.fold(ride.headsign?.trim().orEmpty())
        val boardHead = Place.fold(boarding.headsign?.trim().orEmpty())
        if (legHead.isNotEmpty() && boardHead.isNotEmpty() &&
            !destinationCompatible(ride.headsign, boarding.headsign)
        ) {
            return ExactRideResolution.DIRECTION_MISMATCH
        }
        val stops = ride.stopTimes
        if (stops.isEmpty()) {
            // Without stop order, only an explicit compatible headsign can identify the run.
            return if (legDirection.isNotEmpty() || boardDirection.isNotEmpty() ||
                legHead.isNotEmpty() || boardHead.isNotEmpty()
            ) ExactRideResolution.MATCHED else ExactRideResolution.UNIDENTIFIED
        }
        val boardIndex = resolveBoardIndex(stops, boarding) ?: return ExactRideResolution.DIRECTION_MISMATCH
        if (boardIndex >= stops.lastIndex) return ExactRideResolution.DIRECTION_MISMATCH
        // Headsign vs ride terminus when only one side names the destination.
        val terminalName = stops.lastOrNull()?.name?.trim().orEmpty()
        if (terminalName.isNotEmpty()) {
            if (legHead.isEmpty() && boardHead.isNotEmpty() &&
                !destinationCompatible(boarding.headsign, terminalName)
            ) {
                return ExactRideResolution.DIRECTION_MISMATCH
            }
            if (boardHead.isEmpty() && legHead.isNotEmpty() &&
                !destinationCompatible(ride.headsign, terminalName)
            ) {
                return ExactRideResolution.DIRECTION_MISMATCH
            }
        }
        // Stop sequence direction: a loop's wrong occurrence or opposite ordering has a different
        // sequence. Only enforce when the provider actually supplied distinct sequences.
        boarding.stopSequence?.let { wanted ->
            val hasDistinctSequences = stops.any { it.sequence != stops.first().sequence }
            if (hasDistinctSequences && stops[boardIndex].sequence != wanted) {
                return ExactRideResolution.DIRECTION_MISMATCH
            }
        }
        return ExactRideResolution.MATCHED
    }

    /** Positive direction/terminus/occurrence evidence for a fallback (no matching trip id). */
    private fun hasPositiveDirectionEvidence(ride: TransitLeg, boarding: TransitBoarding): Boolean {
        val legDirection = ride.directionId?.trim().orEmpty()
        val boardDirection = boarding.directionId?.trim().orEmpty()
        if (legDirection.isNotEmpty() && boardDirection.isNotEmpty() && legDirection == boardDirection) return true
        if (!ride.headsign.isNullOrBlank() && !boarding.headsign.isNullOrBlank() &&
            destinationCompatible(ride.headsign, boarding.headsign)
        ) return true
        if (!ride.headsign.isNullOrBlank() && !boarding.headsign.isNullOrBlank() &&
            destinationCompatible(boarding.headsign, ride.stopTimes.lastOrNull()?.name)
        ) return true
        boarding.stopSequence?.let { wanted ->
            val stops = ride.stopTimes
            val resolved = resolveBoardIndex(stops, boarding)
            val distinct = stops.any { it.sequence != stops.first().sequence }
            if (resolved != null && distinct && stops[resolved].sequence == wanted) return true
        }
        if (boarding.stopId != null && ride.fromStopId == boarding.stopId) return true
        return false
    }

    /**
     * Resolve exactly which ride of [trip] belongs to [tripId]/[boarding]. A matching trip id
     * must still pass [verifyRide]; when the provider has no matching id (or omitted directionId),
     * only a unique verified candidate with positive direction/terminus/occurrence evidence is
     * accepted. Ambiguous or absent matches are unidentified, never silently substituted with
     * the first ride.
     */
    fun resolveRide(
        trip: TransitTrip?,
        boarding: TransitBoarding?,
        tripId: String? = null,
    ): ExactRideMatch {
        if (trip == null || boarding == null) return ExactRideMatch(null, ExactRideResolution.UNIDENTIFIED)
        val rides = trip.rides
        if (rides.isEmpty()) return ExactRideMatch(null, ExactRideResolution.UNIDENTIFIED)
        val wantedId = tripId?.trim().orEmpty().ifEmpty { boarding.tripId.trim() }
        val byId = if (wantedId.isNotEmpty()) rides.filter { it.tripId == wantedId } else emptyList()
        if (byId.isNotEmpty()) {
            val verified = byId.map { it to verifyRide(it, boarding) }
            val matched = verified.filter { it.second == ExactRideResolution.MATCHED }
            if (matched.size == 1) return ExactRideMatch(matched.single().first, ExactRideResolution.MATCHED)
            val mismatch = verified.firstOrNull { it.second == ExactRideResolution.DIRECTION_MISMATCH }
            return if (mismatch != null) {
                ExactRideMatch(null, ExactRideResolution.DIRECTION_MISMATCH)
            } else {
                ExactRideMatch(null, ExactRideResolution.UNIDENTIFIED)
            }
        }
        val verified = rides.map { it to verifyRide(it, boarding) }
        val matched = verified
            .filter { it.second == ExactRideResolution.MATCHED && hasPositiveDirectionEvidence(it.first, boarding) }
            .map { it.first }
        return when (matched.size) {
            1 -> ExactRideMatch(matched.single(), ExactRideResolution.MATCHED)
            0 -> {
                val mismatch = verified.any { it.second == ExactRideResolution.DIRECTION_MISMATCH }
                ExactRideMatch(null, if (mismatch) ExactRideResolution.DIRECTION_MISMATCH else ExactRideResolution.UNIDENTIFIED)
            }
            else -> ExactRideMatch(null, ExactRideResolution.UNIDENTIFIED)
        }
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
        val legHead = Place.fold(leg.headsign?.trim().orEmpty())
        val boardHead = Place.fold(boarding.headsign?.trim().orEmpty())
        if (legHead.isNotEmpty() && boardHead.isNotEmpty() &&
            !destinationCompatible(leg.headsign, boarding.headsign)
        ) return null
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
     * Viewport-aware fit zoom for an antimeridian-crossing run: uses the actual unobscured
     * width and height (after sheet/top/side padding) and Web-Mercator latitude span, not
     * longitude span alone, so both termini stay inside the visible frame. A small 0.92 fill
     * margin keeps markers off the sheet/edge.
     */
    fun fitZoom(
        bounds: ExactTripBounds,
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        leftDp: Float = 0f,
        topDp: Float = 0f,
        rightDp: Float = 0f,
        bottomDp: Float = 0f,
        tileSizeDp: Double = 256.0,
        fillMargin: Double = 0.92,
    ): Double {
        val availW = (viewportWidthDp - leftDp - rightDp).toDouble().coerceAtLeast(1.0) * fillMargin
        val availH = (viewportHeightDp - topDp - bottomDp).toDouble().coerceAtLeast(1.0) * fillMargin
        val lngSpan = bounds.lngSpan.coerceAtLeast(1e-9)
        val lngZoom = kotlin.math.log2(360.0 * availW / (tileSizeDp * lngSpan))
        fun mercatorY(lat: Double): Double {
            val clamped = lat.coerceIn(-85.05112878, 85.05112878)
            val rad = clamped * kotlin.math.PI / 180.0
            val y = kotlin.math.ln(kotlin.math.tan(rad) + 1.0 / kotlin.math.cos(rad))
            return (1.0 - y / kotlin.math.PI) / 2.0
        }
        val ySpan = kotlin.math.abs(mercatorY(bounds.north) - mercatorY(bounds.south)).coerceAtLeast(1e-9)
        val latZoom = kotlin.math.log2(availH / (tileSizeDp * ySpan))
        return kotlin.math.min(lngZoom, latZoom).coerceIn(2.0, 16.0)
    }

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
