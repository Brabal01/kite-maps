package app.kite.core

import kotlin.math.max

/**
 * H2 (KITE_NEON_MUSE_V2): Publit-inspired (interaction/design only — no Publit source, branding,
 * or assets) comparison model for transit itineraries, computed purely from provider data.
 *
 * Identity is verified: stop sequence + service date + run/trip identity + boarding occurrence
 * + times. Different departures on the same line number stay distinct; the same run arriving
 * through two providers collapses to one. Ranking uses total door-to-door cost including
 * waiting, so a later express can correctly beat an earlier local service.
 */
object TransitItineraryIdentity {

    fun key(trip: TransitTrip): String = buildList {
        trip.rides.forEach { ride ->
            add(
                listOfNotNull(
                    ride.tripId, ride.routeId, ride.line, ride.fromName, ride.toName,
                    ride.depart?.toString(), ride.arrive?.toString(),
                    ride.stopTimes.joinToString(">") { it.id ?: it.name },
                ).joinToString("|"),
            )
        }
        add("dep:${trip.depart ?: 0}")
        add("arr:${trip.arrive ?: 0}")
        add("date:${trip.serviceDate ?: trip.rides.firstOrNull()?.serviceDate.orEmpty()}")
    }.joinToString("++")

    fun dedupe(trips: List<TransitTrip>): List<TransitTrip> {
        val seen = HashSet<String>()
        return trips.filter { seen.add(key(it)) }
    }
}

enum class TransitBadge { FASTEST, FEWEST_CHANGES, LEAST_WALKING }

enum class TransitPlanPageStatus { OK, EMPTY, ONE_ITINERARY, NO_SERVICE, PROVIDER_FAILURE, OFFLINE_CACHE, PARTIAL }

data class TransitPlanPage(
    val trips: List<TransitTrip>,
    val nextPageCursor: String? = null,
    val previousPageCursor: String? = null,
    val fetchedAtMillis: Long = 0L,
    val status: TransitPlanPageStatus = TransitPlanPageStatus.OK,
) {
    val isSingle: Boolean get() = trips.size == 1
    val hasEarlier: Boolean get() = previousPageCursor != null
    val hasLater: Boolean get() = nextPageCursor != null
}

/**
 * H-review cursor merge policy for Earlier/Later paging: paging in one direction must
 * never discard the opposite direction's cursor. Going Later refreshes only the next
 * cursor (keeping the previous one, falling back to the page's own only when none is
 * held); going Earlier is symmetric.
 */
object TransitPaging {

    data class Cursors(val next: String?, val previous: String?)

    fun mergedCursors(
        later: Boolean,
        currentNext: String?,
        currentPrevious: String?,
        pageNext: String?,
        pagePrevious: String?,
    ): Cursors = if (later) {
        Cursors(next = pageNext, previous = currentPrevious ?: pagePrevious)
    } else {
        Cursors(next = currentNext ?: pageNext, previous = pagePrevious)
    }
}

data class TransitComparisonRow(
    val trip: TransitTrip,
    val departMillis: Long?,
    val arriveMillis: Long?,
    val totalSeconds: Double,
    val walkSeconds: Double,
    val waitSeconds: Double,
    val rideSeconds: Double,
    val transfers: Int,
    val badges: Set<TransitBadge> = emptySet(),
) {
    /**
     * Minutes until departure, rounded to the nearest minute. Negative means the
     * departure is already in the past; null without a departure time.
     */
    fun leaveInMinutes(nowMillis: Long): Long? =
        departMillis?.let { (it - nowMillis + 30_000L) / 60_000L }
}

object TransitComparison {

    fun rows(
        trips: List<TransitTrip>,
        arriveBy: Boolean = false,
        referenceTimeMillis: Long? = null,
    ): List<TransitComparisonRow> {
        val deduped = TransitItineraryIdentity.dedupe(trips)
        val sorted = deduped.sortedWith(
            compareBy<TransitTrip> { it.let { t -> if (arriveBy) t.arrive ?: Long.MAX_VALUE else t.depart ?: Long.MAX_VALUE } }
                .thenBy { it.durationSeconds },
        )
        val raw = sorted.map { trip ->
            var walk = 0.0
            var ride = 0.0
            var wait = 0.0
            val legs = trip.legs
            for (i in legs.indices) {
                val leg = legs[i]
                if (leg.isWalk) walk += leg.durationSeconds else ride += leg.durationSeconds
                if (i > 0) {
                    val prevArrive = legs[i - 1].arrive
                    val depart = leg.depart
                    if (prevArrive != null && depart != null && depart > prevArrive) {
                        wait += (depart - prevArrive) / 1000.0
                    }
                }
            }
            // Total door-to-door includes waiting between legs.
            val total = trip.durationSeconds.takeIf { it.isFinite() && it > 0.0 }
                ?: (ride + walk + wait)
            TransitComparisonRow(
                trip = trip,
                departMillis = trip.depart,
                arriveMillis = trip.arrive,
                totalSeconds = total,
                walkSeconds = walk,
                waitSeconds = wait,
                rideSeconds = ride,
                transfers = trip.transfers,
            )
        }
        if (raw.size <= 1) return raw
        // FASTEST is measured from the reference moment (now / picked departure time):
        // (arrive - reference) includes the wait for a later departure, so a later
        // express arriving sooner wins, while a short trip leaving in two hours is
        // never falsely crowned fastest ahead of an earlier arrival. Trips departing
        // before the reference (or without times) fall back to their own duration.
        fun fastestCost(row: TransitComparisonRow): Double {
            val ref = referenceTimeMillis
            val depart = row.departMillis
            val arrive = row.arriveMillis
            return if (!arriveBy && ref != null && depart != null && depart >= ref && arrive != null) {
                (arrive - ref) / 1000.0
            } else {
                row.totalSeconds
            }
        }
        val fastest = raw.minOf { fastestCost(it) }
        val fewest = raw.minOf { it.transfers }
        val leastWalk = raw.minOf { it.walkSeconds }
        fun uniqueMin(cost: Double, min: Double): Boolean =
            raw.count { fastestCost(it) == min } == 1 && min < raw.maxOf { fastestCost(it) }
        fun uniqueMinInt(value: Int, min: Int): Boolean =
            raw.count { it.transfers == min } == 1 && min < raw.maxOf { it.transfers }
        return raw.map { row ->
            val badges = buildSet {
                if (fastestCost(row) == fastest && uniqueMin(fastestCost(row), fastest)) add(TransitBadge.FASTEST)
                if (row.transfers == fewest && uniqueMinInt(row.transfers, fewest)) add(TransitBadge.FEWEST_CHANGES)
                if (row.walkSeconds == leastWalk && raw.count { it.walkSeconds == leastWalk } == 1 &&
                    leastWalk < raw.maxOf { it.walkSeconds }
                ) add(TransitBadge.LEAST_WALKING)
            }
            row.copy(badges = badges)
        }
    }
}

enum class TransitTimelineKind { WALK, WAIT, RIDE }

data class TransitTimelineSegment(
    val kind: TransitTimelineKind,
    val startOffsetSeconds: Double,
    val endOffsetSeconds: Double,
    val legIndex: Int,
    val line: String,
    val mode: String,
    val color: Long?,
) {
    val durationSeconds: Double get() = (endOffsetSeconds - startOffsetSeconds).coerceAtLeast(0.0)

    /** Fraction of the shared axis; tiny legs keep a floor so they never vanish visually. */
    fun fractionOf(axisMaxSeconds: Double, minFraction: Double = 0.02): Double {
        if (axisMaxSeconds <= 0.0) return minFraction
        return max(durationSeconds / axisMaxSeconds, minFraction)
    }
}

object TransitTimeline {

    /**
     * Segments on one time axis starting at the trip's first departure: walk legs, waits
     * between legs (including transfer walks as their own walk legs), and rides — with true
     * offsets (the UI floors only the drawn width, never the duration).
     */
    fun segments(trip: TransitTrip): List<TransitTimelineSegment> {
        val legs = trip.legs
        val start = legs.firstOrNull()?.depart ?: trip.depart ?: return emptyList()
        val out = mutableListOf<TransitTimelineSegment>()
        var cursor = start
        for ((i, leg) in legs.withIndex()) {
            val depart = leg.depart ?: cursor
            if (depart > cursor && out.isNotEmpty()) {
                out += TransitTimelineSegment(
                    kind = TransitTimelineKind.WAIT,
                    startOffsetSeconds = (cursor - start) / 1000.0,
                    endOffsetSeconds = (depart - start) / 1000.0,
                    legIndex = i,
                    line = "",
                    mode = "",
                    color = null,
                )
            }
            val arrive = leg.arrive ?: (depart + (leg.durationSeconds * 1000).toLong())
            out += TransitTimelineSegment(
                kind = if (leg.isWalk) TransitTimelineKind.WALK else TransitTimelineKind.RIDE,
                startOffsetSeconds = (depart - start) / 1000.0,
                endOffsetSeconds = (arrive - start) / 1000.0,
                legIndex = i,
                line = leg.line,
                mode = leg.mode,
                color = leg.color,
            )
            cursor = maxOf(cursor, arrive)
        }
        return out
    }

    /** Shared axis length across compared trips (their own door-to-door spans). */
    fun axisMaxSeconds(trips: List<TransitTrip>): Double =
        trips.maxOfOrNull { (it.arrive ?: 0L) - (it.depart ?: 0L) }?.let { it / 1000.0 } ?: 0.0
}

enum class TransitTransferMargin { COMFORTABLE, TIGHT, MISSED }

object TransitTransferPolicy {

    /** Slack at/under this is tight; negative slack is a missed connection. */
    const val TIGHT_SLACK_MS = 180_000L

    fun margin(previousArriveMillis: Long?, nextDepartMillis: Long?, walkSeconds: Double): TransitTransferMargin {
        if (previousArriveMillis == null || nextDepartMillis == null) return TransitTransferMargin.TIGHT
        val slack = nextDepartMillis - previousArriveMillis - (walkSeconds * 1000).toLong()
        return when {
            slack < 0L -> TransitTransferMargin.MISSED
            slack <= TIGHT_SLACK_MS -> TransitTransferMargin.TIGHT
            else -> TransitTransferMargin.COMFORTABLE
        }
    }
}
