package app.kite.core

/** One ordered row of the live trip card: an intermediate stop or the final destination. */
data class ItineraryEntry(
    val place: Place,
    /** 1-based pending stop number; null for the final destination. */
    val stopNumber: Int?,
    /** The first row the driver reaches next. */
    val next: Boolean,
) {
    val isDestination: Boolean get() = stopNumber == null
}

/**
 * Stage D's editable itinerary. It copies only the remaining stops; a passed stop has already gone
 * from the live trip. Nothing here touches the accepted route until an explicit apply succeeds.
 */
data class ItineraryDraft(
    val stops: List<Place>,
    val destination: Place,
    val baseStops: List<Place>,
    val routeGeneration: Long,
    val requestId: Int,
    /** Per-stop dwell minutes by place id; 0 when untouched. */
    val dwells: Map<String, Int> = emptyMap(),
    val baseDwells: Map<String, Int> = emptyMap(),
    /** A previewed stop order; never applied to [stops] until the user confirms it. */
    val optimization: StopOptimization? = null,
) {
    val changed: Boolean get() = stops != baseStops || dwells != baseDwells

    val rows: List<ItineraryEntry>
        get() = stops.mapIndexed { i, place ->
            ItineraryEntry(place, i + 1, next = i == 0)
        } + ItineraryEntry(destination, stopNumber = null, next = stops.isEmpty())

    fun move(from: Int, to: Int): ItineraryDraft? =
        NavItinerary.move(stops, from, to)?.let { copy(stops = it, optimization = null) }

    fun remove(index: Int): ItineraryDraft? =
        NavItinerary.remove(stops, index)?.let {
            val gone = stops.getOrNull(index)?.id
            copy(stops = it, dwells = if (gone == null) dwells else dwells - gone, optimization = null)
        }

    /** Set one stop's dwell time; a preview derived from the old timing is discarded. */
    fun setDwell(index: Int, minutes: Int): ItineraryDraft? {
        val place = stops.getOrNull(index) ?: return null
        val clean = minutes.coerceIn(0, 24 * 60)
        val nextDwells = if (clean == 0) dwells - place.id else dwells + (place.id to clean)
        return copy(dwells = nextDwells, optimization = null)
    }

    /** Adopt a previewed order into the draft only; a route request still needs its own apply. */
    fun adoptOptimization(): ItineraryDraft? {
        val preview = optimization ?: return null
        if (!preview.improved) return null
        return copy(stops = preview.proposed, optimization = null)
    }

    fun dwell(index: Int): Int = stops.getOrNull(index)?.let { dwells[it.id] ?: 0 } ?: 0

    fun timing(
        from: LatLng?,
        nowMillis: Long,
        totalSeconds: Double,
        legSeconds: List<Double>? = null,
    ): ItineraryTiming = StopItineraryPlanner.timing(
        stops = stops,
        destination = destination,
        dwells = dwells,
        from = from,
        nowMillis = nowMillis,
        totalSeconds = totalSeconds,
        legSeconds = legSeconds,
    )

    /** A late answer may only apply to the same draft, generation and still-untouched live trip. */
    fun isCurrent(
        currentRequestId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
    ): Boolean = !stopped && !arrived && currentRequestId == requestId &&
        currentGeneration == routeGeneration && currentStops == baseStops
}

/** One stop's estimated timing after dwell and every preceding leg. */
data class StopTiming(
    val place: Place,
    val dwellMinutes: Int,
    val arrivalAtMillis: Long,
    val departureAtMillis: Long,
)

data class ItineraryTiming(
    val stops: List<StopTiming>,
    val destinationArrivalAtMillis: Long,
    /** Travel + dwell from now to the final destination. */
    val totalSeconds: Double,
)

/** Current order vs a proposed order, with the estimated distance saving. Never auto-applied. */
data class StopOptimization(
    val current: List<Place>,
    val proposed: List<Place>,
    val currentCostMeters: Double,
    val proposedCostMeters: Double,
) {
    val improved: Boolean get() = proposedCostMeters < currentCostMeters - 1.0
    val savedMeters: Double get() = (currentCostMeters - proposedCostMeters).coerceAtLeast(0.0)
    val reordered: Boolean get() = current.map { it.id } != proposed.map { it.id }
}

/**
 * C6 multi-stop planner: fixed start/destination reordering, exact optimal order for up to eight
 * intermediate stops, and dwell-aware arrival/departure estimates. Pure and provider-free.
 */
object StopItineraryPlanner {
    const val MAX_OPTIMIZE_STOPS = 8
    val DWELL_CHOICES = listOf(0, 5, 10, 15, 30, 60)

    /**
     * Exact Held-Karp order for [stops] with the start and destination fixed. Returns a preview;
     * an order within 1 m of the current cost is kept unchanged so an optimal plan never churns.
     */
    fun optimize(
        stops: List<Place>,
        from: LatLng?,
        destination: Place,
        /** The first leg's cost. Must be in the same unit as [cost] (meters by default). */
        startCost: (LatLng, Place) -> Double = { a, b -> a.distanceTo(b.location) },
        cost: (Place, Place) -> Double = { a, b -> a.location.distanceTo(b.location) },
    ): StopOptimization {
        if (stops.size <= 1 || stops.size > MAX_OPTIMIZE_STOPS) {
            val current = currentCost(stops, from, destination, cost, startCost)
            return StopOptimization(stops, stops, current, current)
        }
        val n = stops.size
        val full = (1 shl n) - 1
        val inf = Double.POSITIVE_INFINITY
        val dp = Array(1 shl n) { DoubleArray(n) { inf } }
        val prev = Array(1 shl n) { IntArray(n) { -1 } }
        for (i in 0 until n) {
            dp[1 shl i][i] = if (from != null) startCost(from, stops[i]) else 0.0
        }
        for (mask in 1..full) {
            for (last in 0 until n) {
                if (mask and (1 shl last) == 0 || dp[mask][last] == inf) continue
                for (next in 0 until n) {
                    if (mask and (1 shl next) != 0) continue
                    val nextMask = mask or (1 shl next)
                    val candidate = dp[mask][last] + cost(stops[last], stops[next])
                    if (candidate < dp[nextMask][next] - 1e-9) {
                        dp[nextMask][next] = candidate
                        prev[nextMask][next] = last
                    }
                }
            }
        }
        var bestLast = -1
        var bestTotal = inf
        for (last in 0 until n) {
            val total = dp[full][last] + cost(stops[last], destination)
            if (total < bestTotal - 1e-9) {
                bestTotal = total
                bestLast = last
            }
        }
        if (bestLast < 0) {
            val current = currentCost(stops, from, destination, cost, startCost)
            return StopOptimization(stops, stops, current, current)
        }
        val order = MutableList(n) { 0 }
        var mask = full
        var at = bestLast
        var slot = n - 1
        while (at >= 0 && mask != 0) {
            order[slot--] = at
            val p = prev[mask][at]
            mask = mask and (1 shl at).inv()
            at = p
        }
        val proposed = order.map { stops[it] }
        val currentCost = currentCost(stops, from, destination, cost, startCost)
        // Keep the current order when the optimum is not a real improvement (ties included).
        if (bestTotal >= currentCost - 1.0) {
            return StopOptimization(stops, stops, currentCost, currentCost)
        }
        return StopOptimization(
            current = stops,
            proposed = proposed,
            currentCostMeters = currentCost,
            proposedCostMeters = bestTotal,
        )
    }

    private fun currentCost(
        stops: List<Place>,
        from: LatLng?,
        destination: Place,
        cost: (Place, Place) -> Double,
        startCost: (LatLng, Place) -> Double,
    ): Double {
        var total = 0.0
        var previous: Place? = null
        for (stop in stops) {
            if (previous != null) total += cost(previous, stop)
            else if (from != null) total += startCost(from, stop)
            previous = stop
        }
        previous?.let { total += cost(it, destination) }
        return total
    }

    /**
     * Arrival/departure per stop with dwell propagating to the final ETA. Actual [legSeconds]
     * (stops + 1 entries) are used when supplied; otherwise the remaining travel time is split
     * proportionally by straight-line leg distance, clearly an estimate until the route applies.
     */
    fun timing(
        stops: List<Place>,
        destination: Place,
        dwells: Map<String, Int>,
        from: LatLng?,
        nowMillis: Long,
        totalSeconds: Double,
        legSeconds: List<Double>? = null,
    ): ItineraryTiming {
        val count = stops.size + 1
        val validActual = legSeconds?.takeIf { it.size == count && it.all { s -> s.isFinite() && s >= 0.0 } }
        val legs = validActual ?: proportionalLegs(stops, destination, from, totalSeconds)
        var at = nowMillis
        val rows = mutableListOf<StopTiming>()
        for ((i, stop) in stops.withIndex()) {
            val dwell = (dwells[stop.id] ?: 0).coerceIn(0, 24 * 60)
            val arrival = at + (legs.getOrNull(i) ?: 0.0).times(1000.0).toLong()
            val departure = arrival + dwell * 60_000L
            rows += StopTiming(stop, dwell, arrival, departure)
            at = departure
        }
        val destinationArrival = at + (legs.getOrNull(count - 1) ?: 0.0).times(1000.0).toLong()
        val travelSeconds = legs.sum()
        val dwellSeconds = rows.sumOf { it.dwellMinutes.toDouble() * 60.0 }
        return ItineraryTiming(rows, destinationArrival, travelSeconds + dwellSeconds)
    }

    private fun proportionalLegs(
        stops: List<Place>,
        destination: Place,
        from: LatLng?,
        totalSeconds: Double,
    ): List<Double> {
        val points = listOfNotNull(from) + stops.map { it.location } + destination.location
        val distances = if (from != null) {
            (0 until points.size - 1).map { points[it].distanceTo(points[it + 1]) }
        } else {
            // The start leg is unknown; use the average of the known legs so every stop still
            // gets a share and the count always matches stops + 1.
            val routePoints = stops.map { it.location } + destination.location
            val rest = (0 until routePoints.size - 1).map { routePoints[it].distanceTo(routePoints[it + 1]) }
            val average = if (rest.isEmpty()) 0.0 else rest.average()
            listOf(average) + rest
        }
        val total = distances.sum()
        val seconds = totalSeconds.coerceAtLeast(0.0)
        val count = stops.size + 1
        if (count <= 0) return emptyList()
        if (total <= 0.001) return List(count) { seconds / count }
        return distances.map { seconds * it / total }
    }
}

object NavItinerary {
    /** Move one pending stop; the final destination is not in this list and can never move. */
    fun move(stops: List<Place>, from: Int, to: Int): List<Place>? {
        if (from !in stops.indices || to !in stops.indices || from == to) return null
        val out = stops.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    fun moveUp(stops: List<Place>, index: Int): List<Place>? = move(stops, index, index - 1)

    fun moveDown(stops: List<Place>, index: Int): List<Place>? = move(stops, index, index + 1)

    /** Remove one pending stop. The destination stays a separate, immutable part of the trip. */
    fun remove(stops: List<Place>, index: Int): List<Place>? {
        if (index !in stops.indices) return null
        return stops.filterIndexed { i, _ -> i != index }
    }

    /**
     * The one provider route an itinerary edit may adopt. A first answer that still touches an
     * avoided road is only usable when the explicit avoiding retry returned a genuinely clear line;
     * otherwise the edit is rejected and the accepted navigation stays authoritative.
     */
    fun routeFor(routes: List<Route>, avoid: List<LatLng>, avoided: Route?): Route? {
        val first = routes.firstOrNull() ?: return null
        if (avoid.isEmpty() || !Directions.touches(first.polyline, avoid)) return first
        return avoided?.takeIf { !Directions.touches(it.polyline, avoid) }
    }
}
