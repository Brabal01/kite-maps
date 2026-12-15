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

/** Stage F: one pending visit with a stable identity — duplicates stay distinct visits. */
data class ItineraryVisit(
    val visitId: String,
    val place: Place,
    val dwellMinutes: Int = 0,
)

/**
 * Stage D/F editable itinerary. It copies only the remaining stops; a passed stop has
 * already gone from the live trip. Nothing here touches the accepted route until an
 * explicit apply succeeds. The final destination is fully editable like any pending stop:
 * it can be replaced, removed (promoting the last stop), or swapped with a stop.
 */
data class ItineraryDraft(
    val stops: List<Place>,
    val destination: Place,
    val baseStops: List<Place>,
    val routeGeneration: Long,
    val requestId: Int,
    /** Per-visit dwell minutes keyed by visitId (legacy place-id keys still read as fallback). */
    val dwells: Map<String, Int> = emptyMap(),
    val baseDwells: Map<String, Int> = emptyMap(),
    /** A previewed stop order; never applied to [stops] until the user confirms it. */
    val optimization: StopOptimization? = null,
    /** Stage F: the destination this draft started from — destination-only edits are changes. */
    val baseDestination: Place = destination,
    /** Stable per-visit identities parallel to [stops]; duplicates keep distinct ids/dwells. */
    val visitIds: List<String> = stops.mapIndexed { i, p -> "visit-$i-${p.id}" },
    /** Whether optimization must keep the current final destination fixed. */
    val lockFinalDestination: Boolean = true,
) {
    val changed: Boolean
        get() = stops != baseStops || destination != baseDestination || dwells != baseDwells || visitIds.size != stops.size

    /** The pending visits with identity and dwell, in current draft order. */
    val visits: List<ItineraryVisit>
        get() = stops.mapIndexed { i, place ->
            ItineraryVisit(
                visitId = visitIds.getOrElse(i) { "visit-$i-${place.id}" },
                place = place,
                dwellMinutes = dwell(i),
            )
        }

    val rows: List<ItineraryEntry>
        get() = stops.mapIndexed { i, place ->
            ItineraryEntry(place, i + 1, next = i == 0)
        } + ItineraryEntry(destination, stopNumber = null, next = stops.isEmpty())

    fun move(from: Int, to: Int): ItineraryDraft? {
        val newStops = NavItinerary.move(stops, from, to) ?: return null
        val newIds = visitIds.toMutableList().apply { add(to, removeAt(from)) }
        return copy(stops = newStops, visitIds = newIds, optimization = null)
    }

    fun remove(index: Int): ItineraryDraft? {
        val newStops = NavItinerary.remove(stops, index) ?: return null
        val goneId = visitIds.getOrNull(index)
        return copy(
            stops = newStops,
            visitIds = visitIds.filterIndexed { i, _ -> i != index },
            dwells = if (goneId == null) dwells else dwells - goneId,
            optimization = null,
        )
    }

    /** Set one visit's dwell time; a preview derived from the old timing is discarded. */
    fun setDwell(index: Int, minutes: Int): ItineraryDraft? {
        val place = stops.getOrNull(index) ?: return null
        val visitId = visitIds.getOrElse(index) { "visit-$index-${place.id}" }
        val clean = minutes.coerceIn(0, 24 * 60)
        val nextDwells = (dwells - place.id) +
            if (clean == 0) emptyMap() else mapOf(visitId to clean)
        return copy(dwells = nextDwells, optimization = null)
    }

    fun dwell(index: Int): Int {
        val place = stops.getOrNull(index) ?: return 0
        val visitId = visitIds.getOrNull(index)
        return (visitId?.let { dwells[it] } ?: dwells[place.id]) ?: 0
    }

    /** Append a new pending visit (distinct identity even for a duplicate place). */
    fun addVisit(place: Place): ItineraryDraft {
        val newId = "visit-${visitIds.size}-${place.id}"
        return copy(stops = stops + place, visitIds = visitIds + newId, optimization = null)
    }

    /** Replace a pending stop's place; the visit (and its dwell) stays the same visit. */
    fun replaceStop(index: Int, place: Place): ItineraryDraft? {
        if (index !in stops.indices) return null
        return copy(stops = stops.toMutableList().apply { this[index] = place }, optimization = null)
    }

    /** Replace the final destination directly (map-first search commits here, draft only). */
    fun replaceDestination(place: Place): ItineraryDraft =
        copy(destination = place, optimization = null)

    /**
     * Remove the final destination: the last pending stop is promoted to final. With no
     * pending stop left there is no honest target — returns null (caller must require a
     * replacement or an explicit trip cancellation; never an empty destination).
     */
    fun removeDestination(): ItineraryDraft? {
        val last = stops.lastOrNull() ?: return null
        val lastId = visitIds.getOrNull(stops.lastIndex)
        return copy(
            stops = stops.dropLast(1),
            destination = last,
            visitIds = visitIds.dropLast(1),
            dwells = if (lastId == null) dwells else dwells - lastId,
            optimization = null,
        )
    }

    /** Swap a pending stop with the final destination (old final becomes an intermediate stop). */
    fun promoteToDestination(index: Int): ItineraryDraft? {
        val promoted = stops.getOrNull(index) ?: return null
        val newVisitId = "visit-dest-${visitIds.size}-${destination.id}"
        val newStops = stops.filterIndexed { i, _ -> i != index } + destination
        val newIds = visitIds.filterIndexed { i, _ -> i != index } + newVisitId
        val promotedId = visitIds.getOrNull(index)
        return copy(
            stops = newStops,
            visitIds = newIds,
            destination = promoted,
            dwells = if (promotedId == null) dwells else dwells - promotedId,
            optimization = null,
        )
    }

    fun withLockFinalDestination(lock: Boolean): ItineraryDraft =
        copy(lockFinalDestination = lock, optimization = null)

    /** Adopt a previewed order (and flexible final destination) into the draft only. */
    fun adoptOptimization(): ItineraryDraft? {
        val preview = optimization ?: return null
        if (!preview.improved) return null
        return copy(
            stops = preview.proposed,
            destination = preview.proposedDestination ?: destination,
            optimization = null,
        )
    }

    fun timing(
        from: LatLng?,
        nowMillis: Long,
        totalSeconds: Double,
        legSeconds: List<Double>? = null,
    ): ItineraryTiming = StopItineraryPlanner.timingByIndex(
        stops = stops,
        destination = destination,
        dwellsByIndex = visits.map { it.dwellMinutes },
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
        currentDestination: Place? = null,
    ): Boolean = !stopped && !arrived && currentRequestId == requestId &&
        currentGeneration == routeGeneration && currentStops == baseStops &&
        (currentDestination == null || currentDestination == baseDestination)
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

/**
 * Current order vs a proposed order. Costs are meters for the legacy straight-line planner
 * and seconds when [travelTimeBased] (field names kept for compatibility). Never auto-applied.
 */
data class StopOptimization(
    val current: List<Place>,
    val proposed: List<Place>,
    val currentCostMeters: Double,
    val proposedCostMeters: Double,
    /** True when the order is a proven optimum for the supplied costs (Held-Karp). */
    val exact: Boolean = true,
    /** True when costs are provider travel times (never straight-line distance). */
    val travelTimeBased: Boolean = false,
    /** True when travel-time costs were unavailable/incomplete — no order was optimized. */
    val missingCostData: Boolean = false,
    val currentDestination: Place? = null,
    val proposedDestination: Place? = null,
) {
    val improved: Boolean get() = !missingCostData && proposedCostMeters < currentCostMeters - 1.0
    val savedMeters: Double get() = (currentCostMeters - proposedCostMeters).coerceAtLeast(0.0)
    val savedSeconds: Double? get() = if (travelTimeBased && !missingCostData) savedMeters else null
    val reordered: Boolean get() = current.map { it.id } != proposed.map { it.id }
    val destinationChanged: Boolean
        get() = proposedDestination != null && currentDestination != null &&
            proposedDestination.id != currentDestination.id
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

    /**
     * Stage F travel-time optimization over a complete provider matrix ([matrix] rows/cols are
     * `[from] + stops + [destination]`, seconds; null/incomplete = honestly missing, never
     * straight-line). Exact Held-Karp for the ordering pool ≤ 8 (dwell of intermediate visits
     * included, final dwell excluded); bounded nearest-neighbour + swap improvement above
     * that, labeled heuristic. [lockFinal] keeps [destination] as the terminal node; otherwise
     * the destination itself is part of the ordering pool and may end elsewhere.
     */
    fun optimizeTravelTime(
        stops: List<Place>,
        destination: Place,
        lockFinal: Boolean,
        from: LatLng?,
        dwellsByIndex: List<Int> = stops.map { 0 },
        matrix: List<List<Double?>>?,
    ): StopOptimization {
        fun missing() = StopOptimization(
            current = stops, proposed = stops,
            currentCostMeters = 0.0, proposedCostMeters = 0.0,
            exact = false, travelTimeBased = true, missingCostData = true,
            currentDestination = destination, proposedDestination = destination,
        )
        if (from == null) return missing()
        // Universe: stops (0..s-1) + destination (s). Matrix node i+1 corresponds to universe i.
        val universe = stops + destination
        val s = stops.size
        val destNode = s
        if (matrix == null || matrix.size != universe.size + 1 ||
            matrix.any { it.size != universe.size + 1 }
        ) return missing()
        fun leg(i: Int, j: Int): Double? = matrix[i][j]?.takeIf { it.isFinite() && it >= 0.0 }
        for (i in 0..universe.size) for (j in 0..universe.size) {
            if (i != j && leg(i, j) == null) return missing()
        }
        fun dwellOf(node: Int): Double =
            if (node == destNode) 0.0 else (dwellsByIndex.getOrNull(node) ?: 0) * 60.0

        // Ordering pool: stops only when locked (destination is the terminal leg), else universe.
        val pool: List<Int> = if (lockFinal) (0 until s).toList() else (0..s).toList()
        fun orderCost(order: List<Int>): Double {
            var total = 0.0
            var prev = 0
            for ((pos, node) in order.withIndex()) {
                total += leg(prev, node + 1) ?: return Double.POSITIVE_INFINITY
                if (pos < order.lastIndex) total += dwellOf(node)
                prev = node + 1
            }
            if (lockFinal) total += leg(prev, destNode + 1) ?: return Double.POSITIVE_INFINITY
            return total
        }
        val currentOrder = pool
        val currentTotal = orderCost(currentOrder)
        if (pool.isEmpty()) {
            return StopOptimization(
                current = stops, proposed = stops,
                currentCostMeters = currentTotal, proposedCostMeters = currentTotal,
                exact = true, travelTimeBased = true,
                currentDestination = destination, proposedDestination = destination,
            )
        }
        val exact = pool.size <= MAX_OPTIMIZE_STOPS
        val bestOrder = if (exact) {
            exactOrder(pool, lockFinal, destNode, leg = { i, j -> leg(i, j)!! }, dwellOf = { dwellOf(it) })
        } else {
            heuristicOrder(pool, lockFinal, destNode, leg = { i, j -> leg(i, j)!! }, dwellOf = { dwellOf(it) })
        }
        val proposedTotal = orderCost(bestOrder)
        val improved = proposedTotal < currentTotal - 1.0
        val proposedUniverse = bestOrder.map { universe[it] }
        val proposedStops = if (lockFinal) proposedUniverse else proposedUniverse.dropLast(1)
        val proposedDestination = if (lockFinal) destination else proposedUniverse.last()
        return StopOptimization(
            current = stops,
            proposed = if (improved) proposedStops else stops,
            currentCostMeters = currentTotal,
            proposedCostMeters = if (improved) proposedTotal else currentTotal,
            exact = exact,
            travelTimeBased = true,
            currentDestination = destination,
            proposedDestination = if (improved) proposedDestination else destination,
        )
    }

    /** Held-Karp over [pool] (universe indices); matrix indices are node+1, 0 = start. */
    private fun exactOrder(
        pool: List<Int>,
        lockFinal: Boolean,
        destNode: Int,
        leg: (Int, Int) -> Double,
        dwellOf: (Int) -> Double,
    ): List<Int> {
        val n = pool.size
        if (n == 0) return emptyList()
        val full = (1 shl n) - 1
        val inf = Double.POSITIVE_INFINITY
        val dp = Array(1 shl n) { DoubleArray(n) { inf } }
        val prev = Array(1 shl n) { IntArray(n) { -1 } }
        for (i in 0 until n) dp[1 shl i][i] = leg(0, pool[i] + 1)
        for (mask in 1..full) {
            for (last in 0 until n) {
                if (mask and (1 shl last) == 0 || dp[mask][last] == inf) continue
                for (next in 0 until n) {
                    if (mask and (1 shl next) != 0) continue
                    val candidate = dp[mask][last] + dwellOf(pool[last]) + leg(pool[last] + 1, pool[next] + 1)
                    if (candidate < dp[mask or (1 shl next)][next] - 1e-9) {
                        dp[mask or (1 shl next)][next] = candidate
                        prev[mask or (1 shl next)][next] = last
                    }
                }
            }
        }
        var bestLast = -1
        var bestTotal = inf
        for (last in 0 until n) {
            var total = dp[full][last]
            if (lockFinal) total += leg(pool[last] + 1, destNode + 1)
            if (total < bestTotal - 1e-9) { bestTotal = total; bestLast = last }
        }
        if (bestLast < 0) return pool
        val order = MutableList(n) { 0 }
        var mask = full
        var at = bestLast
        var slot = n - 1
        while (at >= 0 && mask != 0) {
            order[slot--] = pool[at]
            val p = prev[mask][at]
            mask = mask and (1 shl at).inv()
            at = p
        }
        return order
    }

    /** Bounded nearest-neighbour + pairwise-swap improvement; always labeled heuristic. */
    private fun heuristicOrder(
        pool: List<Int>,
        lockFinal: Boolean,
        destNode: Int,
        leg: (Int, Int) -> Double,
        dwellOf: (Int) -> Double,
    ): List<Int> {
        val remaining = pool.toMutableList()
        val order = mutableListOf<Int>()
        var prevNode = -1
        while (remaining.isNotEmpty()) {
            val next = remaining.minByOrNull { leg(prevNode + 1, it + 1) + dwellOf(it) } ?: break
            order += next
            remaining.remove(next)
            prevNode = next
        }
        fun total(o: List<Int>): Double {
            var sum = 0.0
            var p = 0
            for ((pos, node) in o.withIndex()) {
                sum += leg(p, node + 1)
                if (pos < o.lastIndex) sum += dwellOf(node)
                p = node + 1
            }
            if (lockFinal && o.isNotEmpty()) sum += leg(o.last() + 1, destNode + 1)
            return sum
        }
        var best = total(order)
        var improved = true
        var passes = 0
        while (improved && passes < 100) {
            improved = false
            passes++
            for (i in order.indices) {
                for (j in i + 1 until order.size) {
                    val swapped = order.toMutableList().apply {
                        val tmp = this[i]; this[i] = this[j]; this[j] = tmp
                    }
                    val cost = total(swapped)
                    if (cost < best - 1e-9) {
                        order.clear(); order.addAll(swapped); best = cost; improved = true
                    }
                }
            }
        }
        return order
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
    ): ItineraryTiming = timingByIndex(
        stops = stops,
        destination = destination,
        dwellsByIndex = stops.map { dwells[it.id] ?: 0 },
        from = from,
        nowMillis = nowMillis,
        totalSeconds = totalSeconds,
        legSeconds = legSeconds,
    )

    /** Stage F: timing with per-visit dwells aligned by index (duplicates stay independent). */
    fun timingByIndex(
        stops: List<Place>,
        destination: Place,
        dwellsByIndex: List<Int>,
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
            val dwell = (dwellsByIndex.getOrNull(i) ?: 0).coerceIn(0, 24 * 60)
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
