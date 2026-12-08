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
) {
    val vehicle: TransitLeg.Vehicle get() = TransitLeg.Vehicle.of(mode, routeType)
    val isRide: Boolean get() = kind == TransitPhaseKind.RIDE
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

    /** The manual "Nastoupil/a jsem" transition; only a WAIT phase can enter its ride. */
    fun board(): TransitJourneyState =
        if (phase?.kind == TransitPhaseKind.WAIT) advance() else this

    /** The manual "Vystoupil/a jsem" transition; only an ALIGHT phase leaves its ride. */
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
    ): TransitJourneyPlan? {
        val phases = if (boarding != null) buildRide(trip, boarding, alightStopId) else buildItinerary(trip, destination)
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
            if (leg.isWalk) {
                val stops = leg.stopTimes
                val from = stops.firstOrNull()?.let(::point) ?: leg.path.firstOrNull()
                val to = stops.lastOrNull()?.let(::point) ?: leg.path.lastOrNull()
                phases.add(
                    phase(leg, index, TransitPhaseKind.WALK, from, to, leg.depart, leg.arrive, leg.durationSeconds, leg.path),
                )
                previousArrive = leg.arrive ?: leg.scheduledArrive ?: previousArrive
            } else {
                val gap = if (leg.depart != null && previousArrive != null) (leg.depart - previousArrive) / 1000.0 else 0.0
                // Boarding is always an explicit phase. Even a zero-length wait keeps the manual
                // "Nastoupil/a jsem" confirmation between arriving at the stop and entering the ride.
                phases.add(waitPhase(leg, index, legPathStart(leg), gap))
                val ride = phase(leg, index, TransitPhaseKind.RIDE, legPathStart(leg), legPathEnd(leg), leg.depart, leg.arrive, leg.durationSeconds, leg.path)
                phases.add(ride)
                lastRide = ride
                phases.add(alightPhase(leg, index))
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
                    ),
                )
            }
        }
        return phases.ifEmpty { null }
    }

    private fun buildRide(trip: TransitTrip, boarding: TransitBoarding, alightStopId: String?): List<TransitPhase>? {
        if (alightStopId == null) return null
        val ride = trip.rides.firstOrNull { it.tripId == boarding.tripId }
            ?: trip.rides.firstOrNull { it.routeId == boarding.routeId && it.directionId == boarding.directionId }
            ?: return null
        val stops = ride.stopTimes
        if (stops.size < 2) return null
        val boardIndex = stops.indexOfFirst {
            (boarding.stopId != null && it.id == boarding.stopId) || it.name == boarding.stopName
        }.takeIf { it >= 0 } ?: return null
        val alightIndex = stops.indexOfFirst { it.id == alightStopId || it.name == alightStopId }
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
            ),
        )
        phases.add(ridePhase)
        phases.add(alightPhase(ride, ridePhase.legIndex, alightStop, arrive))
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
