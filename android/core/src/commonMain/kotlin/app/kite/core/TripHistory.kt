package app.kite.core

import kotlin.math.roundToInt

/**
 * G8 one locally-recorded trip. [mode] is the statistics key ("DRIVE", "WALK", "BIKE",
 * "TRANSIT") so transit journeys reconcile alongside road trips. Purely on-device:
 * recorded only when private mode is off and the drive wasn't simulated.
 */
data class TripHistoryEntry(
    val id: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val mode: String,
    /** Drive/Walk/Bike label key from [TravelMode.name]; "TRANSIT" for transit journeys. */
    val originName: String,
    val destinationName: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val routeSummary: String,
    /** Sampled travelled geometry (≤24 points), never the full polyline. */
    val routeSample: List<LatLng> = emptyList(),
    val excludedFromStats: Boolean = false,
) {
    fun encode(): Map<String, Any?> = mapOf(
        "id" to id,
        "startedAtMillis" to startedAtMillis,
        "endedAtMillis" to endedAtMillis,
        "mode" to mode,
        "originName" to originName,
        "destinationName" to destinationName,
        "distanceMeters" to distanceMeters,
        "durationSeconds" to durationSeconds,
        "routeSummary" to routeSummary,
        "routeSample" to routeSample.map { listOf(it.lat, it.lng) },
        "excludedFromStats" to excludedFromStats,
    )

    companion object {
        fun fromTravelMode(mode: TravelMode): String = mode.name
        const val TRANSIT_MODE = "TRANSIT"

        fun decode(m: Map<String, Any?>): TripHistoryEntry? {
            val id = m["id"] as? String ?: return null
            val started = m["startedAtMillis"].long() ?: return null
            return TripHistoryEntry(
                id = id,
                startedAtMillis = started,
                endedAtMillis = m["endedAtMillis"].long() ?: started,
                mode = m["mode"] as? String ?: "DRIVE",
                originName = m["originName"] as? String ?: "",
                destinationName = m["destinationName"] as? String ?: "",
                distanceMeters = m["distanceMeters"].num() ?: 0.0,
                durationSeconds = m["durationSeconds"].num() ?: 0.0,
                routeSummary = m["routeSummary"] as? String ?: "",
                routeSample = (m["routeSample"] as? List<*>)?.mapNotNull { raw ->
                    val xy = raw as? List<*> ?: return@mapNotNull null
                    val lat = xy.getOrNull(0).num() ?: return@mapNotNull null
                    val lng = xy.getOrNull(1).num() ?: return@mapNotNull null
                    LatLng(lat, lng)
                }.orEmpty(),
                excludedFromStats = m["excludedFromStats"] == true,
            )
        }
    }
}

object TripHistoryStore {
    /** Meaningful-trip floor: shorter hops never pollute history/statistics. */
    const val MIN_DISTANCE_METERS = 100.0
    const val MAX_SAMPLE_POINTS = 24

    fun shouldRecord(
        privateMode: Boolean,
        simulated: Boolean,
        distanceMeters: Double,
        arrived: Boolean,
    ): Boolean = !privateMode && !simulated && (distanceMeters >= MIN_DISTANCE_METERS || arrived)

    /** Evenly sampled travelled geometry, capped at [MAX_SAMPLE_POINTS] points. */
    fun sampleRoute(line: List<LatLng>, traveledMeters: Double, maxPoints: Int = MAX_SAMPLE_POINTS): List<LatLng> {
        if (line.size < 2 || maxPoints <= 0) return emptyList()
        val total = Geo.length(line)
        val upto = traveledMeters.coerceIn(0.0, total)
        if (upto <= 0.0) return listOf(line.first())
        val cum = Geo.cumulative(line)
        val count = minOf(maxPoints, line.size)
        return (0 until count).map { i ->
            val along = if (count == 1) 0.0 else upto * i / (count - 1)
            Geo.point(line, along, cum)
        }.distinct()
    }

    fun record(entries: List<TripHistoryEntry>, entry: TripHistoryEntry): List<TripHistoryEntry> =
        listOf(entry) + entries

    fun toggleExcluded(entries: List<TripHistoryEntry>, id: String): List<TripHistoryEntry> =
        entries.map { if (it.id == id) it.copy(excludedFromStats = !it.excludedFromStats) else it }

    fun delete(entries: List<TripHistoryEntry>, id: String): List<TripHistoryEntry> =
        entries.filterNot { it.id == id }

    fun clearAll(): List<TripHistoryEntry> = emptyList()

    fun encode(entries: List<TripHistoryEntry>): List<Map<String, Any?>> = entries.map { it.encode() }

    fun decode(raw: List<Map<String, Any?>>): List<TripHistoryEntry> = raw.mapNotNull { decode1(it) }

    private fun decode1(m: Map<String, Any?>): TripHistoryEntry? = TripHistoryEntry.decode(m)
}

// ---------------------------------------------------------------------------
// G9 statistics
// ---------------------------------------------------------------------------

enum class TripStatsPeriod { DAY, WEEK, MONTH }

data class TripModeStats(
    val distanceMeters: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val tripCount: Int = 0,
)

data class TripStatistics(
    val totalDistanceMeters: Double = 0.0,
    val totalDurationSeconds: Double = 0.0,
    val tripCount: Int = 0,
    val excludedCount: Int = 0,
    val perMode: Map<String, TripModeStats> = emptyMap(),
)

/**
 * G9 reconciliation computed directly from the entry list (never cached aggregates):
 * excluded entries never count, and edits/deletions reflect immediately. Buckets use
 * an explicit UTC offset so day/week/month boundaries are calendar-safe.
 */
object TripStatisticsCalculator {
    const val DAY_MS = 86_400_000L

    fun summarize(
        entries: List<TripHistoryEntry>,
        period: TripStatsPeriod,
        nowMillis: Long,
        tzOffsetMinutes: Int,
    ): TripStatistics {
        val offsetMs = tzOffsetMinutes * 60_000L
        val nowDay = floorDiv(nowMillis + offsetMs, DAY_MS)
        val startDay = when (period) {
            TripStatsPeriod.DAY -> nowDay
            TripStatsPeriod.WEEK -> nowDay - weekdayMonday0(nowDay)
            TripStatsPeriod.MONTH -> monthStartDay(nowDay)
        }
        val endDay = when (period) {
            TripStatsPeriod.DAY -> startDay + 1
            TripStatsPeriod.WEEK -> startDay + 7
            TripStatsPeriod.MONTH -> monthStartDayAfter(startDay)
        }
        val startMs = startDay * DAY_MS - offsetMs
        val endMs = endDay * DAY_MS - offsetMs
        var distance = 0.0
        var duration = 0.0
        var count = 0
        var excluded = 0
        val perMode = mutableMapOf<String, TripModeStats>()
        for (entry in entries) {
            if (entry.startedAtMillis !in startMs until endMs) continue
            if (entry.excludedFromStats) {
                excluded++
                continue
            }
            count++
            distance += entry.distanceMeters
            duration += entry.durationSeconds
            val prev = perMode[entry.mode] ?: TripModeStats()
            perMode[entry.mode] = prev.copy(
                distanceMeters = prev.distanceMeters + entry.distanceMeters,
                durationSeconds = prev.durationSeconds + entry.durationSeconds,
                tripCount = prev.tripCount + 1,
            )
        }
        return TripStatistics(distance, duration, count, excluded, perMode.toMap())
    }

    /** Unit-safe distance: kilometres metric, miles imperial (mirrors the app units). */
    fun formatDistance(meters: Double, metric: Boolean): String =
        if (metric) {
            if (meters < 950.0) "${meters.toLong()} m" else "${(meters / 100.0).roundToInt() / 10.0} km"
        } else {
            val miles = meters / 1609.344
            if (miles < 0.1) "${(meters * 3.28084).toLong()} ft" else "${(miles * 10).roundToInt() / 10.0} mi"
        }

    internal fun floorDiv(a: Long, b: Long): Long {
        var q = a / b
        if (a % b != 0L && (a < 0) != (b < 0)) q--
        return q
    }

    /** Monday=0 … Sunday=6 for a day index (epoch day 0 = Thursday 1970-01-01). */
    internal fun weekdayMonday0(dayIndex: Long): Long {
        val r = floorMod(dayIndex + 3L, 7L)
        return r
    }

    internal fun floorMod(a: Long, b: Long): Long {
        val r = a % b
        return if (r < 0) r + b else r
    }

    /** Day index of the 1st of the month containing [dayIndex] (civil-from-days inverse). */
    internal fun monthStartDay(dayIndex: Long): Long {
        val (year, month, _) = civilFromDays(dayIndex)
        return daysFromCivil(year, month, 1)
    }

    internal fun monthStartDayAfter(startDay: Long): Long {
        val (year, month, _) = civilFromDays(startDay)
        val (nextYear, nextMonth) = if (month == 12L) (year + 1) to 1L else year to (month + 1)
        return daysFromCivil(nextYear.toLong(), nextMonth.toLong(), 1)
    }

    // Howard Hinnant's civil calendar algorithms (days since 1970-01-01).
    internal fun civilFromDays(dayIndex: Long): Triple<Long, Long, Long> {
        val z = dayIndex + 719_468L
        val era = floorDiv(z, 146_097L)
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y
        return Triple(year, m, d)
    }

    internal fun daysFromCivil(yearIn: Long, monthIn: Long, day: Long): Long {
        val y = if (monthIn <= 2) yearIn - 1 else yearIn
        val era = floorDiv(y, 400L)
        val yoe = y - era * 400L
        val mp = if (monthIn > 2) monthIn - 3 else monthIn + 9
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
