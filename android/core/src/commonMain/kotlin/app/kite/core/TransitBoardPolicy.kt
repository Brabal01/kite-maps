package app.kite.core

import kotlin.math.ceil
import kotlin.math.roundToInt

/** F2: one honest presentation state for a departure-board row. */
enum class DepartureStatus { CANCELLED, STALE, ARRIVING, DELAYED, EARLY, LIVE, SCHEDULED, NO_SERVICE }

/** The classified row plus the data the UI needs for its icon, label and countdown. */
data class DepartureAssessment(
    val status: DepartureStatus,
    val minutesUntil: Long,
    val delayMinutes: Int?,
    val realtime: Boolean,
    val agencyTime: String? = null,
    /** Split agency clock (`HH:mm`) for the large time; the offset badge renders separately. */
    val agencyClock: String? = null,
    val agencyOffsetText: String? = null,
) {
    /** True only for a provider realtime row that is neither cancelled nor stale. */
    val isLive: Boolean get() = realtime && status != DepartureStatus.CANCELLED && status != DepartureStatus.STALE
}

/**
 * F2 pure clock rules. Countdowns are epoch differences, so a 23:55 board reading a 00:10
 * departure after midnight is +15 minutes by construction — never a negative wall-clock
 * subtraction. Agency offsets are formatted arithmetically; without one the caller falls
 * back to the phone's local time.
 */
object TransitClock {
    const val DAY_MINUTES = 1440L

    /** Whole minutes until [departureAtMillis], rounded up so "arriving" never reads as past. */
    fun minutesUntil(departureAtMillis: Long, nowMillis: Long): Long {
        val delta = departureAtMillis - nowMillis
        if (delta <= 0L) return 0L
        return ceil(delta / 60_000.0).toLong()
    }

    /** Minutes between two times-of-day, wrapping past midnight (23:55 -> 00:10 is 15). */
    fun dayCountdownMinutes(fromMinuteOfDay: Int, toMinuteOfDay: Int): Long {
        val from = ((fromMinuteOfDay % DAY_MINUTES) + DAY_MINUTES) % DAY_MINUTES
        val to = ((toMinuteOfDay % DAY_MINUTES) + DAY_MINUTES) % DAY_MINUTES
        return ((to - from) % DAY_MINUTES + DAY_MINUTES) % DAY_MINUTES
    }

    /** `HH:mm` at a fixed UTC offset (minutes east of UTC), wrapping across days. */
    fun formatTime(epochMillis: Long, offsetMinutes: Int): String {
        val truncMinutes = epochMillis / 60_000L
        val floorMinutes = if (epochMillis % 60_000L < 0L) truncMinutes - 1L else truncMinutes
        val minuteOfDay = (floorMinutes + offsetMinutes).mod(DAY_MINUTES)
        val h = minuteOfDay / 60
        val m = minuteOfDay % 60
        return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
    }

    /** `UTC+02:00` / `UTC-05:30` / `UTC` for an offset in minutes. */
    fun formatOffset(offsetMinutes: Int): String {
        if (offsetMinutes == 0) return "UTC"
        val sign = if (offsetMinutes < 0) "-" else "+"
        val abs = kotlin.math.abs(offsetMinutes)
        return "UTC$sign${(abs / 60).toString().padStart(2, '0')}:${(abs % 60).toString().padStart(2, '0')}"
    }

    /** Agency-local time with its offset, or null when the provider sent no offset. */
    fun agencyTime(epochMillis: Long, offsetMinutes: Int?): String? =
        offsetMinutes?.let { "${formatTime(epochMillis, it)} ${formatOffset(it)}" }
}

/** F2 classification: cancelled/stale/arriving/delayed/early/live/scheduled/no-service. */
object DepartureClassifier {
    /** An observation older than this is stale even if the row still claims realtime. */
    const val STALE_AFTER_MS = 120_000L
    /** "Arriving" window: imminent (within a minute either side of now). */
    const val ARRIVING_WINDOW_MS = 60_000L

    fun classify(
        departure: Transitous.Departure,
        nowMillis: Long,
        boardStale: Boolean = false,
        observedAtMillis: Long? = null,
    ): DepartureAssessment = classify(
        timeMillis = departure.time,
        scheduledMillis = departure.scheduled,
        delayMinutes = departure.delayMinutes,
        realtime = departure.realtime,
        cancelled = departure.cancelled,
        nowMillis = nowMillis,
        boardStale = boardStale,
        observedAtMillis = observedAtMillis,
        agencyOffsetMinutes = departure.agencyOffsetMinutes,
    )

    fun classify(
        timeMillis: Long?,
        scheduledMillis: Long?,
        delayMinutes: Int?,
        realtime: Boolean,
        cancelled: Boolean,
        nowMillis: Long,
        boardStale: Boolean = false,
        observedAtMillis: Long? = null,
        agencyOffsetMinutes: Int? = null,
    ): DepartureAssessment {
        val derivedDelay = delayMinutes ?: if (realtime && scheduledMillis != null && timeMillis != null) {
            ((timeMillis - scheduledMillis) / 60_000.0).roundToInt()
        } else null
        if (cancelled) {
            return DepartureAssessment(
                DepartureStatus.CANCELLED,
                timeMillis?.let { TransitClock.minutesUntil(it, nowMillis) } ?: 0L,
                derivedDelay,
                realtime = false,
                agencyTime = timeMillis?.let { TransitClock.agencyTime(it, agencyOffsetMinutes) },
                agencyClock = timeMillis?.let { t -> agencyOffsetMinutes?.let { o -> TransitClock.formatTime(t, o) } },
                agencyOffsetText = agencyOffsetMinutes?.let { TransitClock.formatOffset(it) },
            )
        }
        if (timeMillis == null || timeMillis <= 0L) {
            return DepartureAssessment(
                DepartureStatus.NO_SERVICE, 0L, derivedDelay, realtime = false,
                agencyTime = null,
            )
        }
        val stale = boardStale ||
            (observedAtMillis != null && nowMillis - observedAtMillis > STALE_AFTER_MS)
        val minutes = TransitClock.minutesUntil(timeMillis, nowMillis)
        val status = when {
            stale -> DepartureStatus.STALE
            kotlin.math.abs(timeMillis - nowMillis) <= ARRIVING_WINDOW_MS -> DepartureStatus.ARRIVING
            derivedDelay != null && derivedDelay > 0 -> DepartureStatus.DELAYED
            derivedDelay != null && derivedDelay < 0 -> DepartureStatus.EARLY
            realtime -> DepartureStatus.LIVE
            else -> DepartureStatus.SCHEDULED
        }
        return DepartureAssessment(
            status = status,
            minutesUntil = minutes,
            delayMinutes = derivedDelay,
            realtime = realtime && !stale,
            agencyTime = TransitClock.agencyTime(timeMillis, agencyOffsetMinutes),
            agencyClock = agencyOffsetMinutes?.let { TransitClock.formatTime(timeMillis, it) },
            agencyOffsetText = agencyOffsetMinutes?.let { TransitClock.formatOffset(it) },
        )
    }
}

/**
 * F6: the optional Home favourite-departures board is bounded in stops, rows and refresh
 * rate, and pauses whenever Home is offscreen (searching, planning, navigating) or the app
 * is backgrounded.
 */
object FavoriteDepartureBoardPolicy {
    const val MAX_STOPS = 3
    const val MAX_DEPARTURES = 3
    const val MIN_REFRESH_MS = 45_000L

    fun <T> cappedStops(stops: List<T>): List<T> = stops.take(MAX_STOPS)

    fun cappedDepartures(departures: List<Transitous.Departure>): List<Transitous.Departure> =
        departures.take(MAX_DEPARTURES)

    fun shouldRefresh(
        lastFetchAtMillis: Long?,
        nowMillis: Long,
        homeVisible: Boolean,
        appVisible: Boolean = true,
    ): Boolean = homeVisible && appVisible &&
        (lastFetchAtMillis == null || nowMillis - lastFetchAtMillis >= MIN_REFRESH_MS)
}
