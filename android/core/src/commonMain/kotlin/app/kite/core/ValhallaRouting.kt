package app.kite.core

/**
 * Valhalla `/route` provider (documented, public API), with real maneuver, lane and roundabout
 * fields. One request per planned mode, no retries or probing; [AUTO] falls back to Kite's
 * existing OSRM/Google path when this endpoint cannot plan.
 */
object ValhallaRouting {
    /** The documented FOSSGIS instance; a fork can point this at its own allowed server. */
    var endpoint: String = "https://valhalla1.openstreetmap.de/route"
    private val client by lazy { Http.client(20) }

    private fun costing(mode: TravelMode) = when (mode) {
        TravelMode.DRIVE -> "auto"
        TravelMode.BIKE -> "bicycle"
        TravelMode.WALK -> "pedestrian"
    }

    /** Null when this provider cannot produce a usable route; the caller keeps its own fallback. */
    suspend fun routes(
        a: LatLng, b: LatLng, mode: TravelMode,
        avoidHighways: Boolean, avoidTolls: Boolean,
        via: List<LatLng>, alternatives: Boolean, heading: Double? = null,
        options: RouteOptions? = null,
        schedule: TripSchedule? = null,
        scheduleNowMillis: Long = nowMillis(),
    ): List<Route>? {
        val o = options ?: RouteOptions(avoidHighways = avoidHighways, avoidTolls = avoidTolls)
        val body = requestBody(a, b, mode, o, via, alternatives, heading, schedule, scheduleNowMillis)

        val response = try {
            Http.post(
                endpoint,
                Json.write(body).encodeToByteArray(),
                "application/json",
                headers = mapOf("User-Agent" to "KiteMaps/0.8.2"),
                client = client,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (!response.ok) return null
        val root = Json.obj(response.text) ?: return null
        val trips = mutableListOf<Map<String, Any?>>()
        (root["trip"] as? Map<String, Any?>)?.let { trips += it }
        (root["alternates"] as? List<*>)?.forEach { alt ->
            ((alt as? Map<String, Any?>)?.get("trip") as? Map<String, Any?>)?.let { trips += it }
        }
        val out = trips.mapNotNull { parseTrip(it, mode) }
        return out.ifEmpty { null }
    }

    /** The exact JSON body: kept separate so capability encoding is unit-testable without network. */
    internal fun requestBody(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        options: RouteOptions,
        via: List<LatLng>,
        alternatives: Boolean,
        heading: Double? = null,
        schedule: TripSchedule? = null,
        scheduleNowMillis: Long = nowMillis(),
    ): Map<String, Any?> {
        val first = LinkedHashMap<String, Any?>()
        first["lat"] = a.lat
        first["lon"] = a.lng
        first["type"] = "break"
        if (heading != null && mode == TravelMode.DRIVE) {
            first["heading"] = heading
            first["heading_tolerance"] = 60
        }
        val locations = listOf<Map<String, Any?>>(first) + (via + b).map { mapOf("lat" to it.lat, "lon" to it.lng, "type" to "break") }
        val body = LinkedHashMap<String, Any?>()
        body["locations"] = locations
        body["costing"] = costing(mode)
        body["directions_options"] = mapOf("units" to "kilometers", "language" to AppLanguageChoice.tag)
        // Required at the top level (not inside directions_options) for lane guidance.
        body["turn_lanes"] = true
        body["alternates"] = if (alternatives) 2 else 0
        // C7: type 1 = depart at, type 2 = arrive by, value is local origin time. Leave-now
        // sends nothing, keeping the historical request body byte-identical.
        schedule?.let { s -> ScheduleSupport.valhallaDateTime(s, scheduleNowMillis)?.let { body["date_time"] = it } }
        val opts = LinkedHashMap<String, Any?>()
        if (options.avoidFerries) opts["use_ferry"] = 0.0
        when (mode) {
            TravelMode.DRIVE -> {
                if (options.avoidHighways) opts["use_highways"] = 0.0
                if (options.avoidTolls) opts["use_tolls"] = 0.0
                if (options.avoidUnpaved) opts["exclude_unpaved"] = true
            }
            TravelMode.BIKE -> {
                // 1.0 disallows surfaces that are poor for the default hybrid bike (gravel/dirt).
                if (options.avoidUnpaved) opts["avoid_bad_surfaces"] = 1.0
            }
            TravelMode.WALK -> {
                // Valhalla has no stair toggle; a one-hour penalty per flight genuinely avoids them.
                if (options.avoidStairs) opts["step_penalty"] = 3600.0
            }
        }
        if (options.preference == RoutePreference.SHORTEST) opts["shortest"] = true
        if (opts.isNotEmpty()) body["costing_options"] = mapOf(costing(mode) to opts)
        return body
    }

    internal fun parseTrip(trip: Map<String, Any?>, mode: TravelMode): Route? {
        val legs = (trip["legs"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> } ?: return null
        if (legs.isEmpty()) return null
        val line = mutableListOf<LatLng>()
        val maneuvers = mutableListOf<Maneuver>()
        // Joined-line vertex of each maneuver, resolved to kilometrage once the seam
        // stitching below is complete (per-leg cumulatives disagree with the drawn
        // line whenever adjacent leg shapes do not share the exact seam point).
        val maneuverVertex = mutableListOf<Pair<Maneuver, Int>>()
        var totalSeconds = 0.0

        for ((legIndex, leg) in legs.withIndex()) {
            val shape = Geo.decodePolyline(leg["shape"] as? String ?: return null, 1e6)
            if (shape.size < 2) return null
            val startIdx = line.size
            // Seam stitch, same rule as RouteGeometry.joinLegs (Apple legs): the two
            // leg shapes meet at the via. An exact shared point is dropped once; two
            // genuine seam points within LEG_JOIN_TOLERANCE_METERS are both kept (the
            // via snapped onto each leg's own edge, a metre-scale provider detail).
            // Beyond tolerance the legs are disconnected: reject this route cleanly
            // instead of drawing an invented straight connector between the points.
            // Callers keep their existing fallback (prior active route, Apple steps,
            // or the next provider), so no chord is ever painted.
            var skip = 0
            if (line.isEmpty()) {
                line.addAll(shape)
            } else {
                val gap = line.last().distanceTo(shape.first())
                if (gap > RouteGeometry.LEG_JOIN_TOLERANCE_METERS) return null
                if (gap <= RouteGeometry.DUPLICATE_METERS) {
                    line.addAll(shape.drop(1))
                    skip = 1
                } else {
                    line.addAll(shape)
                }
            }
            totalSeconds += (leg["summary"] as? Map<String, *>)?.get("time")?.num() ?: 0.0

            val steps = (leg["maneuvers"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> } ?: emptyList()
            for (raw in steps) {
                val valhallaType = raw["type"]?.int() ?: 0
                // The roundabout's exit leg is folded into its enter maneuver: one banner, one count.
                if (valhallaType == 27) continue
                val type = maneuverType(valhallaType)
                // A via leg ends with its own "destination": not the trip's arrival.
                if (type == ManeuverType.ARRIVE && legIndex != legs.lastIndex) continue
                // A missing or out-of-range shape index cannot be placed on its intended
                // vertex: never coerce it to a nearby point (that would invent a maneuver
                // location). Reject the route; callers use their existing fallback.
                val begin = raw["begin_shape_index"]?.int() ?: return null
                if (begin !in shape.indices) return null
                val idx = startIdx + begin - skip
                val location = line[idx]
                val distance = ((raw["length"]?.num() ?: 0.0) * 1000.0).coerceAtLeast(0.0)
                totalSeconds += raw["time"]?.num() ?: 0.0
                val instruction = raw["instruction"] as? String
                val street = (raw["street_names"] as? List<*>)?.firstOrNull() as? String
                val exit = raw["roundabout_exit_count"]?.int()
                    ?: Regex("""(\d+)(?:st|nd|rd|th)\s+exit""").find(instruction ?: "")?.groupValues?.getOrNull(1)?.toIntOrNull()
                val lanes = parseLanes(raw["lanes"] as? List<*>)
                val maneuver = Maneuver(
                    type = type,
                    instruction = (instruction ?: if (type == ManeuverType.ARRIVE) "You have arrived" else "Continue").trim().trimEnd('.'),
                    location = location,
                    // Placeholder until the joined line is complete: kilometrage is
                    // assigned from the drawn line's own cumulative below, never from
                    // a per-leg cumulative that the seam stitch may have changed.
                    alongMeters = 0.0,
                    distanceMeters = distance,
                    road = street?.takeIf { it.isNotBlank() },
                    lanes = lanes,
                    lanesAt = if (lanes.isNotEmpty()) 0.0 else null,
                    exit = exit,
                    silent = false,
                    bearingBefore = raw["bearing_before"]?.num(),
                    bearingAfter = raw["bearing_after"]?.num(),
                )
                maneuvers += maneuver
                maneuverVertex += maneuver to idx
            }
        }

        val joinedCum = Geo.cumulative(line)
        for ((maneuver, idx) in maneuverVertex) {
            val at = joinedCum[idx.coerceIn(0, joinedCum.lastIndex)]
            maneuver.alongMeters = at
            if (maneuver.lanesAt != null) maneuver.lanesAt = at
        }

        if (line.size < 2 || maneuvers.isEmpty()) return null
        if (maneuvers.none { it.type == ManeuverType.ARRIVE }) {
            maneuvers += Maneuver(
                type = ManeuverType.ARRIVE, instruction = "You have arrived", location = line.last(),
                alongMeters = Geo.length(line), distanceMeters = 0.0,
            )
        }
        val summary = trip["summary"] as? Map<String, *>
        val seconds = summary?.get("time")?.num()?.takeIf { it > 0 } ?: totalSeconds.takeIf { it > 0 } ?: 0.0
        val r = Route(
            mode = mode,
            polyline = line,
            distanceMeters = Geo.length(line),
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = null,
            maneuvers = maneuvers,
            source = "valhalla",
        )
        return Roundabouts.settle(r)
    }

    private fun maneuverType(t: Int): ManeuverType = when (t) {
        1, 2, 3 -> ManeuverType.DEPART
        4, 5, 6 -> ManeuverType.ARRIVE
        7, 8, 17, 22 -> ManeuverType.STRAIGHT
        9 -> ManeuverType.SLIGHT_RIGHT
        10 -> ManeuverType.TURN_RIGHT
        11 -> ManeuverType.SHARP_RIGHT
        12, 13 -> ManeuverType.UTURN
        14 -> ManeuverType.SHARP_LEFT
        15 -> ManeuverType.TURN_LEFT
        16 -> ManeuverType.SLIGHT_LEFT
        18, 20 -> ManeuverType.RAMP_RIGHT
        19, 21 -> ManeuverType.RAMP_LEFT
        23 -> ManeuverType.KEEP_RIGHT
        24 -> ManeuverType.KEEP_LEFT
        25 -> ManeuverType.MERGE
        26 -> ManeuverType.ROUNDABOUT
        else -> ManeuverType.STRAIGHT
    }

    /**
     * Valhalla lane bits: 2 straight, 4 sharp left, 8 left, 16 slight left, 32 slight right,
     * 64 right, 128 sharp right, 256 reverse, 512 merge left, 1024 merge right.
     *
     * Valhalla usually sends only `directions`, often only an `active` mask on the recommended
     * lane, and omits `valid` entirely. A direction-bearing lane without an explicit valid flag is
     * usable; treating omission as false was dropping every real Valhalla arrow. The response's
     * array order is physical left to right and is preserved.
     */
    internal fun parseLanes(raw: List<*>?): List<Lane> = raw.orEmpty().mapNotNull { item ->
        val lane = item as? Map<String, Any?> ?: return@mapNotNull null
        val activeMask = laneMask(lane["active"])
        val validMask = laneMask(lane["valid"])
        val layout = laneMask(lane["directions"])
        val dirs = if (layout > 1) layout else activeMask or validMask
        val indications = directions(dirs)
        val preferred = if (activeMask == 1) indications else directions(activeMask and dirs)
        val recommended = if (validMask == 1) indications else directions(validMask and dirs)
        // Keep legacy "usable" separate from an explicit instruction to use the lane.
        Lane(indications, valid = indications.isNotEmpty() &&
            (lane["valid"] == null || recommended.isNotEmpty() || preferred.isNotEmpty()),
            active = preferred.isNotEmpty(), recommendedDirections = recommended, preferredDirections = preferred)
    }

    private fun directions(dirs: Int): List<String> {
        val ind = mutableListOf<String>()
        if (dirs and 4 != 0) ind += "sharp left"
        if (dirs and 8 != 0) ind += "left"
        if (dirs and 16 != 0) ind += "slight left"
        if (dirs and 256 != 0) ind += "uturn"
        if (dirs and 2 != 0) ind += "straight"
        if (dirs and 32 != 0) ind += "slight right"
        if (dirs and 64 != 0) ind += "right"
        if (dirs and 128 != 0) ind += "sharp right"
        if (dirs and 512 != 0) ind += "merge left"
        if (dirs and 1024 != 0) ind += "merge right"
        return ind
    }

    private val laneBits = mapOf(
        "sharp left" to 4, "left" to 8, "slight left" to 16, "straight" to 2, "through" to 2,
        "slight right" to 32, "right" to 64, "sharp right" to 128, "uturn" to 256, "reverse" to 256,
        "merge left" to 512, "merge right" to 1024,
    )

    /** Valhalla normally sends an integer bitmask; accept string/list forms from other instances. */
    private fun laneMask(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt()
        is Boolean -> if (raw) 1 else 0
        is String -> raw.toIntOrNull() ?: (laneBits[raw.lowercase()] ?: 0)
        is List<*> -> raw.sumOf { item ->
            when (item) {
                is Number -> item.toInt()
                is String -> laneBits[item.lowercase()] ?: 0
                else -> 0
            }
        }
        else -> 0
    }
}
