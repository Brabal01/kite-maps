package app.kite.core

/** The exact service and boarding point a journey was started from; never reconstructed from a line number. */
data class TransitBoarding(
    val tripId: String,
    val line: String,
    val directionId: String? = null,
    val headsign: String? = null,
    val routeId: String? = null,
    val stopId: String? = null,
    val stopName: String,
    val depart: Long? = null,
    /** Day/time the service was selected for, preserved across a restart of the screen. */
    val serviceAt: Long? = null,
    /** Which provider supplied [tripId], and its service date when it needs one. */
    val provider: TransitProvider = TransitProvider.TRANSITOUS,
    val serviceDate: String? = null,
    /** Boarding platform when the provider sent one; part of the exact occurrence identity. */
    val platform: String? = null,
    /** Provider stop sequence of the boarding call when known (loop visits differ by it). */
    val stopSequence: Int? = null,
    /** Monotonic exact-trip request id; late replies for older ids are always rejected. */
    val requestId: Long = 0L,
    /** Mode/line paint for the immediate compact header before the service reply lands. */
    val mode: String = "",
    val routeType: Int? = null,
    val color: Long? = null,
    val textColor: Long? = null,
)

enum class TransitPhaseKind { WALK, WAIT, RIDE, ALIGHT }

/** One step of an active transit journey. Times are epoch millis and stay scheduled/live aware. */
data class TransitPhase(
    val kind: TransitPhaseKind,
    val legIndex: Int,
    val line: String = "",
    val mode: String = "",
    val routeType: Int? = null,
    val color: Long? = null,
    val textColor: Long? = null,
    val headsign: String? = null,
    val agency: String? = null,
    val fromName: String = "",
    val toName: String = "",
    val from: LatLng? = null,
    val to: LatLng? = null,
    val fromStopId: String? = null,
    val toStopId: String? = null,
    val fromPlatform: String? = null,
    val toPlatform: String? = null,
    val depart: Long? = null,
    val arrive: Long? = null,
    val durationSeconds: Double = 0.0,
    val stops: Int = 0,
    val tripId: String? = null,
    val routeId: String? = null,
    val directionId: String? = null,
    val cancelled: Boolean = false,
    val realtime: Boolean = false,
    val delayMinutes: Int? = null,
    val shapeKind: String = "none",
    val path: List<LatLng> = emptyList(),
    val approximate: Boolean = false,
    val stopTimes: List<TransitStop> = emptyList(),
    /** Provider service date, preserved so a live vehicle is only paired with the same day. */
    val serviceDate: String? = null,
) {
    val vehicle: TransitLeg.Vehicle get() = TransitLeg.Vehicle.of(mode, routeType)
    val isRide: Boolean get() = kind == TransitPhaseKind.RIDE
}

/** Where the current ride position came from. Only LIVE is a provider vehicle fix. */
enum class TransitPositionSource { LIVE, GPS, SCHEDULE, LOST }

/** What the rider is between: a passed and a next stop on the same verified trip. */
data class TransitRideStatus(
    val source: TransitPositionSource,
    val currentStopName: String?,
    val nextStopName: String?,
    val nextStopAt: Long?,
    val label: String,
    val currentStopId: String? = null,
    val nextStopId: String? = null,
    /** A matching provider row exists but is too old to be a live position. */
    val feedStale: Boolean = false,
    /** Provider or timetable delay, shown beside the position rather than hidden. */
    val delayMinutes: Int? = null,
    /** Indices into [TransitPhase.stopTimes]; null when the position cannot be placed. */
    val currentStopIndex: Int? = null,
    val nextStopIndex: Int? = null,
    val alightingStopIndex: Int? = null,
    /** Stops left to ride, counting the alighting stop itself. */
    val stopsRemaining: Int? = null,
    val stopsUntilAlighting: Int? = null,
)

/**
 * Ride position without inventing a branch. A provider vehicle only counts when the exact tripId
 * and service date match and the fix is fresh; otherwise the rider's own GPS is shown as GPS, and
 * a timetable position is explicitly labelled as an estimate. A timetable estimate never returns
 * a state that can auto-alight the rider.
 */
object TransitRides {
    fun status(
        phase: TransitPhase,
        now: Long,
        vehicle: TransitVehicle?,
        user: LatLng?,
        gpsLost: Boolean = false,
    ): TransitRideStatus {
        // Match the exact service first. A stale row proves the feed reported this trip but its
        // position is no longer live; it must only colour the estimate, never pose as LIVE.
        val matching = vehicle?.takeIf {
            it.provider == TransitProvider.OBEHY &&
                !it.tripId.isNullOrEmpty() && it.tripId == phase.tripId &&
                !phase.serviceDate.isNullOrEmpty() && it.serviceDate == phase.serviceDate
        }
        val live = matching?.takeIf { it.fresh && !it.stale }
        if (live != null) {
            return byLocation(
                phase, live.location, TransitPositionSource.LIVE, now,
                staleFeed = false, delayMinutes = live.delayMinutes,
            )
        }
        if (!gpsLost && user != null) {
            val onPath = phase.path.size >= 2 &&
                Geo.project(user, phase.path).offset <= 250.0
            if (onPath) {
                return byLocation(
                    phase, user, TransitPositionSource.GPS, now,
                    staleFeed = matching != null, delayMinutes = phase.delayMinutes,
                )
            }
        }
        return schedule(phase, now, gpsLost, staleFeed = matching != null)
    }

    private fun byLocation(
        phase: TransitPhase,
        at: LatLng,
        source: TransitPositionSource,
        now: Long,
        staleFeed: Boolean,
        delayMinutes: Int?,
    ): TransitRideStatus {
        val stops = phase.stopTimes
        if (phase.path.size < 2 || stops.size < 2) {
            return schedule(phase, now, source == TransitPositionSource.LOST, staleFeed)
        }
        val cum = Geo.cumulative(phase.path)
        val here = Geo.project(at, phase.path, cum)
        val placed = stops.mapIndexedNotNull { i, s ->
            val p = s.lat?.let { lat -> s.lng?.let { lng -> LatLng(lat, lng) } } ?: return@mapIndexedNotNull null
            val q = Geo.project(p, phase.path, cum)
            if (q.offset > 300.0) null else i to q.along
        }
        if (placed.size < 2) return schedule(phase, now, source == TransitPositionSource.LOST, staleFeed)
        val current = placed.lastOrNull { it.second <= here.along + 30.0 }?.first
        val next = placed.firstOrNull { it.second > here.along + 30.0 }?.first
        val alight = alightingIndex(phase)
        val remaining = remainingStops(alight, current, next)
        return TransitRideStatus(
            source = source,
            currentStopName = current?.let { stops[it].name },
            nextStopName = next?.let { stops[it].name },
            nextStopAt = next?.let { stops[it].at },
            currentStopId = current?.let { stops[it].id },
            nextStopId = next?.let { stops[it].id },
            label = when (source) {
                TransitPositionSource.LIVE -> "Live vehicle"
                TransitPositionSource.GPS -> "Your GPS"
                else -> "Estimated from timetable"
            } + staleSuffix(staleFeed) + delaySuffix(delayMinutes),
            feedStale = staleFeed,
            delayMinutes = delayMinutes,
            currentStopIndex = current,
            nextStopIndex = next,
            alightingStopIndex = alight,
            stopsRemaining = remaining,
            stopsUntilAlighting = remaining,
        )
    }

    private fun schedule(
        phase: TransitPhase,
        now: Long,
        gpsLost: Boolean,
        staleFeed: Boolean,
    ): TransitRideStatus {
        val timed = phase.stopTimes.withIndex().filter { it.value.at != null }
        val current = timed.lastOrNull { it.value.at!! <= now }?.index
        val next = timed.firstOrNull { it.value.at!! > now }?.index
        val estimate = buildString {
            if (phase.vehicle == TransitLeg.Vehicle.METRO) append("Metro · ")
            if (gpsLost) append("GPS lost · ")
            if (staleFeed) append("Live feed stale · ")
            append("Estimated from timetable")
        }
        val alight = alightingIndex(phase)
        val remaining = remainingStops(alight, current, next)
        return TransitRideStatus(
            source = if (gpsLost) TransitPositionSource.LOST else TransitPositionSource.SCHEDULE,
            currentStopName = current?.let { phase.stopTimes[it].name },
            nextStopName = next?.let { phase.stopTimes[it].name },
            nextStopAt = next?.let { phase.stopTimes[it].at },
            currentStopId = current?.let { phase.stopTimes[it].id },
            nextStopId = next?.let { phase.stopTimes[it].id },
            label = estimate + delaySuffix(phase.delayMinutes),
            feedStale = staleFeed,
            delayMinutes = phase.delayMinutes,
            currentStopIndex = current,
            nextStopIndex = next,
            alightingStopIndex = alight,
            stopsRemaining = remaining,
            stopsUntilAlighting = remaining,
        )
    }

    private fun alightingIndex(phase: TransitPhase): Int? {
        val stops = phase.stopTimes
        if (stops.isEmpty()) return null
        val byId = phase.toStopId?.let { id -> stops.indexOfFirst { it.id == id } }
        if (byId != null && byId >= 0) return byId
        val byName = if (phase.toName.isNotBlank()) stops.indexOfLast { it.name == phase.toName } else -1
        return if (byName >= 0) byName else stops.lastIndex
    }

    private fun remainingStops(alight: Int?, current: Int?, next: Int?): Int? {
        if (alight == null) return null
        val from = next ?: current ?: return null
        return (alight - from).coerceAtLeast(0) + if (next != null) 1 else 0
    }

    private fun staleSuffix(stale: Boolean) = if (stale) " · live feed stale" else ""

    private fun delaySuffix(minutes: Int?): String = when {
        minutes == null || minutes == 0 -> ""
        minutes > 0 -> " · $minutes min late"
        else -> " · ${-minutes} min early"
    }
}

/** F5: how much slack a transfer has, from the actual/delayed arrival to the next departure. */
enum class TransferMargin { COMFORTABLE, TIGHT, AT_RISK, MISSED, UNKNOWN }

data class TransferMarginAssessment(
    val margin: TransferMargin,
    val marginMillis: Long? = null,
) {
    val needsReplacement: Boolean get() = margin == TransferMargin.AT_RISK || margin == TransferMargin.MISSED
}

object TransferMarginPolicy {
    const val TIGHT_THRESHOLD_MS = 120_000L
    const val COMFORTABLE_THRESHOLD_MS = 300_000L

    /**
     * @param arrivalAtMillis actual (live/GPS-delayed) arrival; null when only a timetable
     * estimate exists, which is honestly UNKNOWN rather than a confident margin.
     * @param departureAtMillis the next leg's departure.
     */
    fun evaluate(arrivalAtMillis: Long?, departureAtMillis: Long?): TransferMarginAssessment {
        if (arrivalAtMillis == null || departureAtMillis == null) {
            return TransferMarginAssessment(TransferMargin.UNKNOWN, null)
        }
        val marginMs = departureAtMillis - arrivalAtMillis
        val margin = when {
            marginMs < 0L -> TransferMargin.MISSED
            marginMs < TIGHT_THRESHOLD_MS -> TransferMargin.AT_RISK
            marginMs < COMFORTABLE_THRESHOLD_MS -> TransferMargin.TIGHT
            else -> TransferMargin.COMFORTABLE
        }
        return TransferMarginAssessment(margin, marginMs)
    }

    fun needsReplacement(margin: TransferMargin): Boolean =
        margin == TransferMargin.AT_RISK || margin == TransferMargin.MISSED

    /**
     * Arrival actually expected: the planned arrival shifted by the live vehicle's delay
     * beyond whatever delay was already planned. No live delay -> the planned arrival;
     * no planned arrival -> null (honestly UNKNOWN upstream).
     */
    fun effectiveArrival(
        plannedArriveMs: Long?,
        plannedDelayMin: Int?,
        liveDelayMin: Int?,
    ): Long? {
        val planned = plannedArriveMs ?: return null
        val live = liveDelayMin ?: return planned
        val shiftMs = (live - (plannedDelayMin ?: 0)).toLong() * 60_000L
        return planned + shiftMs
    }
}

/** F5: prepare to alight — shown, never acted on automatically. */
data class AlightingReminder(
    val stopName: String,
    val stopsRemaining: Int,
    val source: TransitPositionSource,
)

object AlightingReminderPolicy {
    /** Alerts this many stops before the alighting stop (when the position is verified). */
    const val STOPS_BEFORE = 2

    /**
     * A reminder fires only on verified LIVE/GPS progress. A timetable estimate (SCHEDULE/
     * LOST) never auto-alights and never triggers the reminder; the rider always confirms.
     */
    fun evaluate(phase: TransitPhase, status: TransitRideStatus): AlightingReminder? {
        if (status.source != TransitPositionSource.LIVE && status.source != TransitPositionSource.GPS) return null
        val remaining = status.stopsUntilAlighting ?: status.stopsRemaining ?: return null
        if (remaining !in 1..STOPS_BEFORE) return null
        val alightIndex = status.alightingStopIndex ?: return null
        val stop = phase.stopTimes.getOrNull(alightIndex) ?: return null
        return AlightingReminder(stop.name.ifBlank { phase.toName }, remaining, status.source)
    }
}

/** One real gap between arriving at a stop and the next ride leaving it. */
data class TransitWait(
    val atName: String,
    val from: Long?,
    val until: Long?,
    val seconds: Double,
    /** The ride leg this wait precedes, so the UI can insert it in the itinerary order. */
    val legIndex: Int = 0,
)

/**
 * Itinerary time split into what the rider actually does. A long wait is not a long ride:
 * providers may report both in one duration, so the UI must label them separately.
 */
data class TransitTiming(
    val totalSeconds: Double,
    val rideSeconds: Double,
    val walkSeconds: Double,
    val waitSeconds: Double,
    val waits: List<TransitWait>,
) {
    /** A wait long enough that "total duration" alone would be misleading. */
    val materialWait: Boolean get() = waitSeconds >= TransitTimingRules.MATERIAL_WAIT_SECONDS
    val firstWaitSeconds: Double get() = waits.firstOrNull()?.seconds ?: 0.0
}

object TransitTimingRules {
    const val MATERIAL_WAIT_SECONDS = 5 * 60.0

    fun of(trip: TransitTrip): TransitTiming {
        val rides = trip.legs.filter { !it.isWalk }
        val rideSeconds = rides.sumOf { maxOf(0.0, it.durationSeconds) }
        val walkSeconds = trip.legs.filter { it.isWalk }.sumOf { maxOf(0.0, it.durationSeconds) }
        val waits = mutableListOf<TransitWait>()
        trip.legs.forEachIndexed { index, leg ->
            if (leg.isWalk) return@forEachIndexed
            val previous = trip.legs.getOrNull(index - 1)
            val previousEnd = previous?.arrive ?: previous?.scheduledArrive ?: trip.depart
            val depart = leg.depart ?: leg.scheduledDepart
            if (previousEnd != null && depart != null && depart > previousEnd) {
                val seconds = (depart - previousEnd) / 1000.0
                // Sub-minute differences are scheduling noise, not a rider-visible wait.
                if (seconds >= 60.0) {
                    waits += TransitWait(
                        atName = previous?.toName?.takeIf { it.isNotBlank() }
                            ?: leg.fromName.ifBlank { "the stop" },
                        from = previousEnd,
                        until = depart,
                        seconds = seconds,
                        legIndex = index,
                    )
                }
            }
        }
        val waitSeconds = waits.sumOf { it.seconds }
        val total = trip.durationSeconds.takeIf { it > 0 }
            ?: ((trip.arrive ?: 0L) - (trip.depart ?: 0L)).coerceAtLeast(0L) / 1000.0
        return TransitTiming(
            totalSeconds = total,
            rideSeconds = rideSeconds,
            walkSeconds = walkSeconds,
            waitSeconds = waitSeconds,
            waits = waits,
        )
    }
}

data class TransitJourneyPlan(
    val trip: TransitTrip,
    val phases: List<TransitPhase>,
    val destination: Place? = null,
    val boarding: TransitBoarding? = null,
    val totalSeconds: Double = trip.durationSeconds,
    val serviceAt: Long? = trip.depart,
) {
    val rides: List<TransitPhase> get() = phases.filter { it.kind == TransitPhaseKind.RIDE }
    val tripIds: List<String> get() = rides.mapNotNull { it.tripId }.distinct()
}

/**
 * A pure phase machine. AppModel owns the camera/voice; this owns only which step is current and
 * which manual/automatic transitions are allowed. A ride cannot be entered without boarding and
 * cannot be left without alighting.
 */
data class TransitJourneyState(
    val plan: TransitJourneyPlan,
    val phaseIndex: Int = 0,
    val startedAt: Long = 0,
) {
    val phase: TransitPhase? get() = plan.phases.getOrNull(phaseIndex)
    val done: Boolean get() = phaseIndex >= plan.phases.size
    val phaseNumber: Int get() = phaseIndex + 1
    val phaseCount: Int get() = plan.phases.size

    fun advance(): TransitJourneyState =
        if (done) this else copy(phaseIndex = (phaseIndex + 1).coerceAtMost(plan.phases.size))

    /** True when the current walk can be skipped and its boarding WAIT entered. */
    val canBoardFromWalk: Boolean
        get() = phase?.kind == TransitPhaseKind.WALK &&
            plan.phases.getOrNull(phaseIndex + 1)?.kind == TransitPhaseKind.WAIT

    /**
     * The manual "I'm on board" transition. From a boarding walk it skips that walk and its WAIT
     * fence in one guarded step; from WAIT it enters the ride. A second tap sees RIDE and does
     * nothing, so it cannot advance two phases.
     */
    fun board(): TransitJourneyState = when {
        phase?.kind == TransitPhaseKind.WAIT -> advance()
        canBoardFromWalk -> copy(phaseIndex = (phaseIndex + 2).coerceAtMost(plan.phases.size))
        else -> this
    }

    /** The manual "I got off" transition; only an ALIGHT phase leaves its ride. */
    fun alight(): TransitJourneyState =
        if (phase?.kind == TransitPhaseKind.ALIGHT) advance() else this
}

object TransitPhases {
    /**
     * Build the whole itinerary. With [boarding] set (a departure board or a line detail), only that
     * verified ride is used and [alightStopId] must name a later stop of the same service.
     */
    fun build(
        trip: TransitTrip,
        boarding: TransitBoarding? = null,
        alightStopId: String? = null,
        destination: Place? = null,
        alightStopOccurrence: Int? = null,
    ): TransitJourneyPlan? {
        val phases = if (boarding != null) {
            buildRide(trip, boarding, alightStopId, alightStopOccurrence)
        } else buildItinerary(trip, destination)
        if (phases.isNullOrEmpty() || phases.none { it.kind == TransitPhaseKind.RIDE }) return null
        val total = if (boarding != null) {
            phases.filter { it.kind == TransitPhaseKind.RIDE }.sumOf { it.durationSeconds }.takeIf { it > 0 }
        } else null
        return TransitJourneyPlan(
            trip = trip,
            phases = phases,
            destination = destination,
            boarding = boarding,
            totalSeconds = total ?: trip.durationSeconds.takeIf { it > 0 } ?: phases.sumOf { it.durationSeconds },
            serviceAt = boarding?.serviceAt ?: trip.depart,
        )
    }

    /**
     * A confirmed early exit: insert a real pedestrian leg from the rider's current position to the
     * next transfer stop, or to the original destination when no transfer remains. The planned
     * ALIGHT at the old stop is dropped; the selected trip/service identity is unchanged.
     */
    fun earlyExit(
        plan: TransitJourneyPlan,
        phaseIndex: Int,
        here: LatLng,
        now: Long,
    ): TransitJourneyPlan? {
        val ride = plan.phases.getOrNull(phaseIndex) ?: return null
        if (ride.kind != TransitPhaseKind.RIDE) return null
        val afterRide = plan.phases.drop(phaseIndex + 1).toMutableList()
        if (afterRide.firstOrNull()?.kind == TransitPhaseKind.ALIGHT) afterRide.removeAt(0)
        val transfer = afterRide.firstOrNull { it.kind == TransitPhaseKind.WAIT }
        val target = when {
            transfer?.from != null -> transfer.from to (
                transfer.fromName.ifBlank {
                    transfer.stopTimes.firstOrNull { it.id == transfer.fromStopId }?.name ?: ""
                }
            )
            plan.destination?.location != null -> plan.destination.location to plan.destination.name
            ride.to != null -> ride.to to ride.toName
            else -> null
        } ?: return null
        if (afterRide.firstOrNull()?.kind == TransitPhaseKind.WALK &&
            afterRide.first().to?.distanceTo(target.first)?.let { it < 30.0 } == true) afterRide.removeAt(0)
        if (here.distanceTo(target.first) <= 25.0) {
            return plan.copy(phases = plan.phases.take(phaseIndex + 1) + afterRide)
        }
        val seconds = here.distanceTo(target.first) / 1.35
        val walk = TransitPhase(
            kind = TransitPhaseKind.WALK,
            legIndex = ride.legIndex,
            fromName = "Your location",
            toName = target.second.ifBlank { "the next stop" },
            from = here,
            to = target.first,
            depart = now,
            arrive = now + (seconds * 1000).toLong(),
            durationSeconds = seconds,
            path = emptyList(),
            shapeKind = "routing",
            serviceDate = ride.serviceDate,
        )
        return plan.copy(
            phases = plan.phases.take(phaseIndex + 1) + walk + afterRide,
            totalSeconds = plan.totalSeconds + seconds,
        )
    }

    /** Null when the service is cancelled or left too long ago; the UI shows another selection. */
    fun startProblem(plan: TransitJourneyPlan, nowMillis: Long, graceMillis: Long = 120_000L): String? {
        val firstRide = plan.rides.firstOrNull() ?: return "No ride in this service."
        if (firstRide.cancelled) return "This service is cancelled. Choose another trip."
        val depart = firstRide.depart
        if (depart != null && depart + graceMillis < nowMillis) return "This trip has already left. Choose another."
        return null
    }

    private fun buildItinerary(trip: TransitTrip, destination: Place?): List<TransitPhase>? {
        val phases = mutableListOf<TransitPhase>()
        var previousArrive = trip.depart
        var lastRide: TransitPhase? = null
        trip.legs.forEachIndexed { index, leg ->
            val serviceDate = leg.serviceDate ?: trip.serviceDate
            if (leg.isWalk) {
                val stops = leg.stopTimes
                val from = stops.firstOrNull()?.let(::point) ?: leg.path.firstOrNull()
                val to = stops.lastOrNull()?.let(::point) ?: leg.path.lastOrNull()
                phases.add(
                    phase(leg, index, TransitPhaseKind.WALK, from, to, leg.depart, leg.arrive, leg.durationSeconds, leg.path)
                        .copy(serviceDate = serviceDate),
                )
                previousArrive = leg.arrive ?: leg.scheduledArrive ?: previousArrive
            } else {
                val gap = if (leg.depart != null && previousArrive != null) (leg.depart - previousArrive) / 1000.0 else 0.0
                // Boarding is always an explicit phase. Even a zero-length wait keeps the manual
                // "Nastoupil/a jsem" confirmation between arriving at the stop and entering the ride.
                phases.add(waitPhase(leg, index, legPathStart(leg), gap).copy(serviceDate = serviceDate))
                val ride = phase(leg, index, TransitPhaseKind.RIDE, legPathStart(leg), legPathEnd(leg), leg.depart, leg.arrive, leg.durationSeconds, leg.path)
                    .copy(serviceDate = serviceDate)
                phases.add(ride)
                lastRide = ride
                phases.add(alightPhase(leg, index).copy(serviceDate = serviceDate))
                previousArrive = leg.arrive ?: leg.scheduledArrive ?: previousArrive
            }
        }
        // A plan can end at the alighting stop with no final walk leg. Add one only when the real
        // destination is known; AppModel resolves its actual pedestrian route when the phase starts.
        val lastPhase = phases.lastOrNull()
        val alreadyThere = lastPhase?.kind == TransitPhaseKind.WALK &&
            lastPhase.to?.let { it.distanceTo(destination?.location ?: it) < 30.0 } == true
        if (destination != null && lastRide != null && !alreadyThere) {
            val lastTo = lastRide.to
            if (lastTo != null && lastTo.distanceTo(destination.location) > 25.0) {
                phases.add(
                    TransitPhase(
                        kind = TransitPhaseKind.WALK,
                        legIndex = trip.legs.lastIndex,
                        fromName = lastRide.toName,
                        toName = destination.name,
                        from = lastTo,
                        to = destination.location,
                        depart = lastRide.arrive,
                        arrive = trip.arrive,
                        durationSeconds = 0.0,
                        path = emptyList(),
                        shapeKind = "routing",
                        serviceDate = trip.serviceDate,
                    ),
                )
            }
        }
        return phases.ifEmpty { null }
    }

    private fun buildRide(
        trip: TransitTrip,
        boarding: TransitBoarding,
        alightStopId: String?,
        alightStopOccurrence: Int?,
    ): List<TransitPhase>? {
        if (alightStopId == null) return null
        val match = TransitExactTripPolicy.resolveRide(trip, boarding, boarding.tripId)
        if (!match.matched) return null
        val ride = match.ride ?: return null
        val stops = ride.stopTimes
        if (stops.size < 2) return null
        val boardIndex = TransitExactTripPolicy.resolveBoardIndex(stops, boarding) ?: return null
        val visits = TransitLayers.stopVisits(stops)
        val alightIndex = stops.indices.firstOrNull { index ->
            index > boardIndex &&
                (stops[index].id == alightStopId || stops[index].name == alightStopId) &&
                (alightStopOccurrence == null || visits[index].occurrenceIndex == alightStopOccurrence)
        } ?: return null
        if (alightIndex <= boardIndex) return null
        val boardStop = stops[boardIndex]
        val alightStop = stops[alightIndex]
        val from = point(boardStop) ?: legPathStart(ride)
        val to = point(alightStop) ?: legPathEnd(ride)
        val clipped = clip(ride.path, boardStop, alightStop, stops.subList(boardIndex, alightIndex + 1))
        val depart = boardStop.at ?: boarding.depart ?: ride.depart
        val arrive = alightStop.at ?: ride.arrive
        val duration = if (depart != null && arrive != null) maxOf(0.0, (arrive - depart) / 1000.0) else ride.durationSeconds
        val ridePhase = TransitPhase(
            kind = TransitPhaseKind.RIDE,
            legIndex = trip.legs.indexOf(ride).coerceAtLeast(0),
            line = boarding.line.ifEmpty { ride.line },
            mode = ride.mode,
            routeType = ride.routeType,
            color = ride.color,
            textColor = ride.textColor,
            headsign = boarding.headsign ?: ride.headsign,
            agency = ride.agencyName,
            fromName = boardStop.name,
            toName = alightStop.name,
            from = from,
            to = to,
            fromStopId = boardStop.id,
            toStopId = alightStop.id,
            fromPlatform = boardStop.platform,
            toPlatform = alightStop.platform,
            depart = depart,
            arrive = arrive,
            durationSeconds = duration,
            stops = maxOf(1, alightIndex - boardIndex),
            tripId = ride.tripId,
            routeId = ride.routeId,
            directionId = boarding.directionId ?: ride.directionId,
            cancelled = ride.cancelled || boardStop.cancelled || alightStop.cancelled,
            realtime = ride.realtime || boardStop.realtime != null,
            delayMinutes = boardStop.delayMinutes ?: ride.delayMinutes,
            shapeKind = ride.shapeKind,
            path = clipped,
            approximate = ride.shapeKind != "provider",
            stopTimes = stops.subList(boardIndex, alightIndex + 1),
            serviceDate = ride.serviceDate ?: trip.serviceDate,
        )
        val phases = mutableListOf<TransitPhase>()
        phases.add(
            TransitPhase(
                kind = TransitPhaseKind.WAIT,
                legIndex = ridePhase.legIndex,
                line = ridePhase.line,
                mode = ridePhase.mode,
                routeType = ridePhase.routeType,
                color = ridePhase.color,
                textColor = ridePhase.textColor,
                headsign = ridePhase.headsign,
                agency = ridePhase.agency,
                fromName = boardStop.name,
                toName = boardStop.name,
                from = from,
                to = from,
                fromStopId = boardStop.id,
                toStopId = boardStop.id,
                fromPlatform = boardStop.platform,
                toPlatform = boardStop.platform,
                depart = depart,
                arrive = depart,
                durationSeconds = 0.0,
                tripId = ridePhase.tripId,
                routeId = ridePhase.routeId,
                directionId = ridePhase.directionId,
                cancelled = ridePhase.cancelled,
                realtime = ridePhase.realtime,
                delayMinutes = ridePhase.delayMinutes,
                stopTimes = ridePhase.stopTimes,
                serviceDate = ridePhase.serviceDate,
            ),
        )
        phases.add(ridePhase)
        phases.add(alightPhase(ride, ridePhase.legIndex, alightStop, arrive).copy(serviceDate = ridePhase.serviceDate))
        return phases
    }

    private fun phase(
        leg: TransitLeg,
        index: Int,
        kind: TransitPhaseKind,
        from: LatLng?,
        to: LatLng?,
        depart: Long?,
        arrive: Long?,
        duration: Double,
        path: List<LatLng>,
    ) = TransitPhase(
        kind = kind,
        legIndex = index,
        line = leg.line,
        mode = leg.mode,
        routeType = leg.routeType,
        color = leg.color,
        textColor = leg.textColor,
        headsign = leg.headsign,
        agency = leg.agencyName,
        fromName = leg.fromName,
        toName = leg.toName,
        from = from,
        to = to,
        fromStopId = leg.fromStopId,
        toStopId = leg.toStopId,
        fromPlatform = leg.fromPlatform,
        toPlatform = leg.toPlatform,
        depart = depart,
        arrive = arrive,
        durationSeconds = duration,
        stops = leg.stops,
        tripId = leg.tripId,
        routeId = leg.routeId,
        directionId = leg.directionId,
        cancelled = leg.cancelled,
        realtime = leg.realtime,
        delayMinutes = leg.delayMinutes,
        shapeKind = leg.shapeKind,
        path = path,
        approximate = !leg.isWalk && leg.shapeKind != "provider",
        stopTimes = leg.stopTimes,
        serviceDate = leg.serviceDate,
    )

    private fun waitPhase(leg: TransitLeg, index: Int, at: LatLng?, duration: Double) = TransitPhase(
        kind = TransitPhaseKind.WAIT,
        legIndex = index,
        line = leg.line,
        mode = leg.mode,
        routeType = leg.routeType,
        color = leg.color,
        textColor = leg.textColor,
        headsign = leg.headsign,
        agency = leg.agencyName,
        fromName = leg.fromName,
        toName = leg.fromName,
        from = at,
        to = at,
        fromStopId = leg.fromStopId,
        fromPlatform = leg.fromPlatform,
        depart = leg.depart,
        arrive = leg.depart,
        durationSeconds = maxOf(0.0, duration),
        tripId = leg.tripId,
        routeId = leg.routeId,
        directionId = leg.directionId,
        cancelled = leg.cancelled,
        realtime = leg.realtime,
        delayMinutes = leg.delayMinutes,
        stopTimes = leg.stopTimes,
        serviceDate = leg.serviceDate,
    )

    private fun alightPhase(leg: TransitLeg, index: Int, stop: TransitStop? = null, at: Long? = null): TransitPhase {
        val name = stop?.name ?: leg.toName
        val point = stop?.let(::point) ?: legPathEnd(leg)
        return TransitPhase(
            kind = TransitPhaseKind.ALIGHT,
            legIndex = index,
            line = leg.line,
            mode = leg.mode,
            routeType = leg.routeType,
            color = leg.color,
            textColor = leg.textColor,
            headsign = leg.headsign,
            agency = leg.agencyName,
            fromName = name,
            toName = name,
            from = point,
            to = point,
            fromStopId = stop?.id ?: leg.toStopId,
            toStopId = stop?.id ?: leg.toStopId,
            toPlatform = stop?.platform ?: leg.toPlatform,
            depart = at ?: leg.arrive,
            arrive = at ?: leg.arrive,
            stops = 0,
            tripId = leg.tripId,
            routeId = leg.routeId,
            directionId = leg.directionId,
            cancelled = leg.cancelled || (stop?.cancelled == true),
            realtime = leg.realtime,
            delayMinutes = stop?.delayMinutes ?: leg.delayMinutes,
            stopTimes = leg.stopTimes,
            serviceDate = leg.serviceDate,
        )
    }

    private fun legPathStart(leg: TransitLeg) =
        leg.stopTimes.firstOrNull()?.let(::point) ?: leg.path.firstOrNull()

    private fun legPathEnd(leg: TransitLeg) =
        leg.stopTimes.lastOrNull()?.let(::point) ?: leg.path.lastOrNull()

    private fun point(stop: TransitStop): LatLng? =
        if (stop.lat != null && stop.lng != null) LatLng(stop.lat, stop.lng) else null

    /** The part of the provider shape between the boarding and alighting stops. */
    private fun clip(
        path: List<LatLng>,
        fromStop: TransitStop,
        toStop: TransitStop,
        stopPath: List<TransitStop>,
    ): List<LatLng> {
        if (path.size >= 2) {
            val a = point(fromStop)
            val b = point(toStop)
            if (a != null && b != null) {
                val cum = Geo.cumulative(path)
                val pa = Geo.project(a, path, cum)
                val pb = Geo.project(b, path, cum)
                if (pa.offset < 250.0 && pb.offset < 250.0 && pb.along > pa.along) {
                    val piece = Geo.slice(path, pa.along, pb.along, cum)
                    if (piece.size >= 2) return piece
                }
            }
        }
        return stopPath.mapNotNull(::point).takeIf { it.size >= 2 } ?: path
    }
}

/**
 * H2 live-transfer advice: warns (once per state derivation, no repetitive alerts in UI)
 * when the next boarding is tight or already missed. Boarding itself is never inferred
 * from the clock — phases advance only via explicit manual transitions in [TransitJourneyState].
 */
object TransitGuidanceAdvice {

    fun transferWarning(state: TransitJourneyState, nowMillis: Long): TransitTransferMargin {
        val phases = state.plan.phases
        val current = phases.getOrNull(state.phaseIndex)
        if (current?.kind == TransitPhaseKind.RIDE) {
            // Already riding: the current ride's departure is in the past and must never
            // read as a missed connection. Judge only the NEXT ride, with slack measured
            // from the later of now and this ride's scheduled arrival, minus the walk
            // phases in between. No next ride means nothing can be missed.
            val nextRide = phases.drop(state.phaseIndex + 1)
                .firstOrNull { it.kind == TransitPhaseKind.RIDE }
                ?: return TransitTransferMargin.COMFORTABLE
            val depart = nextRide.depart ?: return TransitTransferMargin.COMFORTABLE
            val fromMillis = maxOf(nowMillis, current.arrive ?: nowMillis)
            val walkSeconds = phases.drop(state.phaseIndex + 1)
                .takeWhile { it.kind != TransitPhaseKind.RIDE }
                .filter { it.kind == TransitPhaseKind.WALK }
                .sumOf { it.durationSeconds }
            return TransitTransferPolicy.margin(fromMillis, depart, walkSeconds)
        }
        val upcomingRide = phases.drop(state.phaseIndex)
            .firstOrNull { it.kind == TransitPhaseKind.RIDE }
            ?: return TransitTransferMargin.COMFORTABLE
        val depart = upcomingRide.depart ?: return TransitTransferMargin.COMFORTABLE
        // Transfer walk seconds: sum of walk phases from now until that ride.
        val walkSeconds = phases.drop(state.phaseIndex)
            .takeWhile { it.kind != TransitPhaseKind.RIDE }
            .filter { it.kind == TransitPhaseKind.WALK }
            .sumOf { it.durationSeconds }
        val slack = depart - nowMillis - (walkSeconds * 1000).toLong()
        return TransitTransferPolicy.margin(nowMillis, depart, walkSeconds)
            .let { if (slack < 0) TransitTransferMargin.MISSED else it }
    }

    /** True when a replacement-journey offer is warranted (missed connection only). */
    fun offerReplacement(state: TransitJourneyState, nowMillis: Long): Boolean =
        transferWarning(state, nowMillis) == TransitTransferMargin.MISSED
}
