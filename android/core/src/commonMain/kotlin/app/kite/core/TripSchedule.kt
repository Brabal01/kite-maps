package app.kite.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** C7: when a trip should leave or arrive. [LEAVE_NOW] needs no instant of its own. */
enum class TripScheduleKind {
    LEAVE_NOW, DEPART_AT, ARRIVE_BY;

    /** The legacy transit segmented control encoding: 0 now, 1 depart at, 2 arrive by. */
    val transitKindInt: Int get() = when (this) {
        LEAVE_NOW -> 0
        DEPART_AT -> 1
        ARRIVE_BY -> 2
    }

    companion object {
        fun ofTransit(kind: Int, arriveBy: Boolean): TripScheduleKind = when {
            kind == 2 || arriveBy -> ARRIVE_BY
            kind == 1 -> DEPART_AT
            else -> LEAVE_NOW
        }
    }
}

/**
 * C7: a trip schedule in one journey-wide timezone.
 *
 * [atMillis] is the requested departure instant for [TripScheduleKind.DEPART_AT] and the
 * requested arrival instant for [TripScheduleKind.ARRIVE_BY]; it is null for leave-now.
 * The instant is always absolute epoch millis — every daylight-saving, overnight and
 * timezone decision is made from [timeZoneId] through `kotlinx.datetime`, never a fixed
 * offset, so a Prague schedule and a New York schedule behave correctly on transition days.
 */
data class TripSchedule(
    val kind: TripScheduleKind = TripScheduleKind.LEAVE_NOW,
    val atMillis: Long? = null,
    val timeZoneId: String = TimeZone.currentSystemDefault().id,
) {
    init {
        require(kind == TripScheduleKind.LEAVE_NOW || atMillis != null) {
            "A depart-at/arrive-by schedule needs its instant"
        }
    }

    val isLeaveNow: Boolean get() = kind == TripScheduleKind.LEAVE_NOW

    val timeZone: TimeZone get() = ScheduleSupport.timeZone(timeZoneId)

    /** The legacy transit pair (`transitTime`, `arriveBy`) this schedule is written back as. */
    fun toTransitTime(): Long? = if (isLeaveNow) null else atMillis
    val arriveBy: Boolean get() = kind == TripScheduleKind.ARRIVE_BY

    fun withZone(zoneId: String): TripSchedule = copy(timeZoneId = zoneId)

    companion object {
        fun leaveNow(zoneId: String = TimeZone.currentSystemDefault().id): TripSchedule =
            TripSchedule(TripScheduleKind.LEAVE_NOW, null, zoneId)

        fun departAt(atMillis: Long, zoneId: String = TimeZone.currentSystemDefault().id): TripSchedule =
            TripSchedule(TripScheduleKind.DEPART_AT, atMillis, zoneId)

        fun arriveBy(atMillis: Long, zoneId: String = TimeZone.currentSystemDefault().id): TripSchedule =
            TripSchedule(TripScheduleKind.ARRIVE_BY, atMillis, zoneId)

        /** Bridge from the pre-C7 transit state, preserving its exact meaning. */
        fun fromTransit(
            transitTimeMillis: Long?,
            arriveBy: Boolean,
            zoneId: String = TimeZone.currentSystemDefault().id,
        ): TripSchedule = when {
            transitTimeMillis == null -> leaveNow(zoneId)
            arriveBy -> arriveBy(transitTimeMillis, zoneId)
            else -> departAt(transitTimeMillis, zoneId)
        }
    }
}

/** Departure/arrival instants a schedule produces for one route duration (plus dwell). */
data class ScheduledTimes(
    val departureMillis: Long,
    val arrivalMillis: Long,
    val crossesMidnight: Boolean,
    /** Arrival local date minus departure local date, in days (0 same day, 1 next day, …). */
    val arrivalDayOffsetDays: Long,
    val timeZoneId: String,
)

/** What one routing provider actually did with a schedule. Unsupported is never hidden. */
data class ScheduleReport(
    val provider: ScheduleProvider,
    val kind: TripScheduleKind,
    val supported: Boolean,
) {
    /** True only when a non-now schedule was really handed to this provider. */
    val usesSchedule: Boolean get() = supported && kind != TripScheduleKind.LEAVE_NOW
}

/** Every planner provider surface Kite can route through. */
enum class ScheduleProvider { TRANSIT, VALHALLA, APPLE, OSRM, GOOGLE }

/** The two optional instants `MKDirections.Request` accepts: departureDate / arrivalDate. */
data class AppleSchedule(val departureMillis: Long?, val arrivalMillis: Long?)

object ScheduleSupport {
    /** Resolve a zone id; an unknown/blank id falls back to the device zone rather than guessing UTC. */
    fun timeZone(id: String?): TimeZone {
        val clean = id?.trim().orEmpty()
        if (clean.isEmpty()) return TimeZone.currentSystemDefault()
        return try {
            TimeZone.of(clean)
        } catch (e: Exception) {
            TimeZone.currentSystemDefault()
        }
    }

    fun local(millis: Long, zoneId: String?): LocalDateTime =
        Instant.fromEpochMilliseconds(millis).toLocalDateTime(timeZone(zoneId))

    /**
     * The zone's UTC offset at that exact instant (DST-aware, never a fixed number):
     * the wall-clock reading of the instant minus the instant itself, read as UTC.
     */
    fun offsetSecondsAt(millis: Long, zoneId: String?): Int {
        val instant = Instant.fromEpochMilliseconds(millis)
        val wallAsUtc = instant.toLocalDateTime(timeZone(zoneId)).toInstant(TimeZone.UTC)
        return (wallAsUtc.epochSeconds - instant.epochSeconds).toInt()
    }

    private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

    /** `HH:mm` (24-hour) in the zone. Manual padding: digits must never be locale-shaped. */
    fun formatClock(millis: Long, zoneId: String?): String {
        val t = local(millis, zoneId)
        return "${pad(t.hour, 2)}:${pad(t.minute, 2)}"
    }

    /** `yyyy-MM-dd` in the zone. */
    fun formatDate(millis: Long, zoneId: String?): String {
        val d = local(millis, zoneId).date
        return "${pad(d.year, 4)}-${pad(d.month.ordinal + 1, 2)}-${pad(d.day, 2)}"
    }

    /** `yyyy-MM-ddTHH:mm` in the zone — the exact Valhalla `date_time.value` shape. */
    fun formatDateTime(millis: Long, zoneId: String?): String =
        "${formatDate(millis, zoneId)}T${formatClock(millis, zoneId)}"

    /**
     * The next instant at [hour]:[minute] local clock time at/after [nowMillis].
     *
     * Overnight rule: a clock time earlier than "now" never means today in the past — it
     * rolls to tomorrow at the same local clock time. The rollover is date arithmetic
     * (epoch days), so on a DST transition day the clock time is preserved and the offset
     * is recomputed for the new date instead of adding a flat 24 hours.
     *
     * Spring-forward gap (02:30 does not exist): `kotlinx.datetime` resolves the
     * nonexistent local time with the pre-transition offset, which lands just after the
     * gap — the result is always a real instant whose local time is verified by tests.
     * Fall-back overlap (02:30 happens twice): the earlier offset (first occurrence) wins.
     */
    fun resolveClockTime(nowMillis: Long, hour: Int, minute: Int, zoneId: String?, second: Int = 0): Long {
        val zone = timeZone(zoneId)
        val nowLocal = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(zone)
        val time = LocalTime(hour.coerceIn(0, 23), minute.coerceIn(0, 59), second.coerceIn(0, 59))
        val today = LocalDateTime(nowLocal.date, time).toInstant(zone).toEpochMilliseconds()
        if (today >= nowMillis) return today
        val tomorrow = LocalDate.fromEpochDays(nowLocal.date.toEpochDays() + 1)
        return LocalDateTime(tomorrow, time).toInstant(zone).toEpochMilliseconds()
    }

    /**
     * Roll a picked instant forward by whole local days (same local clock time) until it
     * is no longer in the past relative to [nowMillis]. Used when a date/time picker hands
     * back "today 09:00" after 09:00 has already passed: that means tomorrow 09:00 local,
     * with the DST offset of tomorrow — not 24h added to the epoch value. Bounded so a
     * nonsense instant can never loop.
     */
    fun resolveScheduleInstant(kind: TripScheduleKind, pickedMillis: Long, nowMillis: Long, zoneId: String?): Long {
        if (kind == TripScheduleKind.LEAVE_NOW) return nowMillis
        val zone = timeZone(zoneId)
        var millis = pickedMillis
        var guard = 0
        while (millis < nowMillis && guard < 400) {
            val local = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone)
            val nextDate = LocalDate.fromEpochDays(local.date.toEpochDays() + 1)
            millis = LocalDateTime(nextDate, local.time).toInstant(zone).toEpochMilliseconds()
            guard++
        }
        return millis
    }

    fun resolve(schedule: TripSchedule, nowMillis: Long): TripSchedule {
        if (schedule.isLeaveNow) return schedule
        val at = schedule.atMillis ?: return schedule
        return schedule.copy(atMillis = resolveScheduleInstant(schedule.kind, at, nowMillis, schedule.timeZoneId))
    }

    /**
     * Departure/arrival for a route: leave-now departs at [nowMillis]; depart-at adds the
     * full travel time (route duration + dwell) to the picked departure; arrive-by subtracts
     * the same total from the picked arrival to show the required departure. Arrival
     * crossing local midnight reports the next-day date via [ScheduledTimes].
     */
    fun times(
        schedule: TripSchedule,
        nowMillis: Long,
        durationSeconds: Double,
        dwellSeconds: Double = 0.0,
    ): ScheduledTimes {
        val totalMillis = (((durationSeconds.coerceAtLeast(0.0) + dwellSeconds.coerceAtLeast(0.0)) * 1000.0)).toLong()
        val resolved = resolve(schedule, nowMillis)
        val departure = when (resolved.kind) {
            TripScheduleKind.LEAVE_NOW -> nowMillis
            TripScheduleKind.DEPART_AT -> resolved.atMillis ?: nowMillis
            TripScheduleKind.ARRIVE_BY -> (resolved.atMillis ?: nowMillis) - totalMillis
        }
        val arrival = departure + totalMillis
        val zoneId = resolved.timeZoneId
        val departureDate = local(departure, zoneId).date
        val arrivalDate = local(arrival, zoneId).date
        return ScheduledTimes(
            departureMillis = departure,
            arrivalMillis = arrival,
            crossesMidnight = departureDate != arrivalDate,
            arrivalDayOffsetDays = arrivalDate.toEpochDays() - departureDate.toEpochDays(),
            timeZoneId = zoneId,
        )
    }

    fun departureMillis(schedule: TripSchedule, nowMillis: Long, durationSeconds: Double, dwellSeconds: Double = 0.0): Long =
        times(schedule, nowMillis, durationSeconds, dwellSeconds).departureMillis

    fun arrivalMillis(schedule: TripSchedule, nowMillis: Long, durationSeconds: Double, dwellSeconds: Double = 0.0): Long =
        times(schedule, nowMillis, durationSeconds, dwellSeconds).arrivalMillis

    /**
     * Valhalla `date_time`: depart-at is type 1 (leave at), arrive-by is type 2 (arrive at);
     * the value is local wall time in the schedule's own zone, `YYYY-MM-DDTHH:MM`.
     * Leave-now sends nothing, so historical requests stay byte-identical.
     */
    fun valhallaDateTime(schedule: TripSchedule, nowMillis: Long): Map<String, Any?>? {
        if (schedule.isLeaveNow) return null
        val at = resolve(schedule, nowMillis).atMillis ?: return null
        val type = if (schedule.kind == TripScheduleKind.ARRIVE_BY) 2 else 1
        return mapOf("type" to type, "value" to formatDateTime(at, schedule.timeZoneId))
    }

    /** The `MKDirections` instants for a schedule; exactly one is set, or neither for leave-now. */
    fun appleSchedule(schedule: TripSchedule, nowMillis: Long): AppleSchedule {
        if (schedule.isLeaveNow) return AppleSchedule(null, null)
        val at = resolve(schedule, nowMillis).atMillis
        return when (schedule.kind) {
            TripScheduleKind.DEPART_AT -> AppleSchedule(at, null)
            TripScheduleKind.ARRIVE_BY -> AppleSchedule(null, at)
            TripScheduleKind.LEAVE_NOW -> AppleSchedule(null, null)
        }
    }

    /**
     * Capability matrix. A provider is credited only when its real request surface carries
     * the schedule: Transitous plans depart/arrive, Valhalla takes `date_time`, and
     * `MKDirections` takes departure/arrival dates. OSRM (route/v1 has no time parameter in
     * Kite's request) and Kite's Google preview request carry **no** schedule — for them a
     * non-now schedule is reported unsupported, never silently pretended to have applied.
     * Leave-now is trivially supported everywhere and uses no schedule.
     */
    fun supports(provider: ScheduleProvider, kind: TripScheduleKind): Boolean = when (provider) {
        ScheduleProvider.TRANSIT, ScheduleProvider.VALHALLA, ScheduleProvider.APPLE -> true
        ScheduleProvider.OSRM, ScheduleProvider.GOOGLE -> kind == TripScheduleKind.LEAVE_NOW
    }

    fun supports(engine: RouteEngine, kind: TripScheduleKind): Boolean = supports(
        when (engine) {
            RouteEngine.VALHALLA -> ScheduleProvider.VALHALLA
            RouteEngine.APPLE -> ScheduleProvider.APPLE
            RouteEngine.OSRM -> ScheduleProvider.OSRM
            RouteEngine.GOOGLE -> ScheduleProvider.GOOGLE
        },
        kind,
    )

    fun supports(source: String?, kind: TripScheduleKind): Boolean {
        val engine = RouteEngine.ofSource(source) ?: return kind == TripScheduleKind.LEAVE_NOW
        return supports(engine, kind)
    }

    /** The choice's primary engine (AUTO plans on Valhalla first); actual routes report by source. */
    fun supports(choice: RouterChoice, kind: TripScheduleKind): Boolean = supports(
        RouteOptionSupport.engineFor(choice), kind,
    )

    fun report(engine: RouteEngine, schedule: TripSchedule): ScheduleReport {
        val provider = when (engine) {
            RouteEngine.VALHALLA -> ScheduleProvider.VALHALLA
            RouteEngine.APPLE -> ScheduleProvider.APPLE
            RouteEngine.OSRM -> ScheduleProvider.OSRM
            RouteEngine.GOOGLE -> ScheduleProvider.GOOGLE
        }
        return ScheduleReport(provider, schedule.kind, supports(provider, schedule.kind))
    }

    fun report(provider: ScheduleProvider, schedule: TripSchedule): ScheduleReport =
        ScheduleReport(provider, schedule.kind, supports(provider, schedule.kind))

    /** Report for the route that was actually returned, or null when its source is unknown. */
    fun reportForSource(source: String?, schedule: TripSchedule): ScheduleReport? {
        val engine = RouteEngine.ofSource(source) ?: return null
        return report(engine, schedule)
    }
}
