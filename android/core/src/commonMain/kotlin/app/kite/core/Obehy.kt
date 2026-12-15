package app.kite.core

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlin.math.floor
import kotlin.math.roundToInt

/** Which provider supplied a stop, trip or live position. Saved in the model, never guessed in UI. */
enum class TransitProvider(val key: String, val label: String) {
    /** The default: capability-based combination; never a concrete data row. */
    AUTO("auto", "Automatic"),
    TRANSITOUS("transitous", "Transitous"),
    OBEHY("obehy", "Oběhy"),
}

/**
 * A live vehicle reported by Oběhy. [fresh] and [stale] are decided by the cache clock, not by a
 * timetable estimate: an old position never becomes a "live vehicle" merely because it is late.
 */
data class TransitVehicle(
    val provider: TransitProvider,
    val id: String,
    val line: String,
    val mode: String,
    /** Provider GTFS route type when present; the mode tag is the fallback. */
    val routeType: Int? = null,
    val color: Long?,
    val textColor: Long?,
    val headsign: String?,
    val location: LatLng,
    val bearing: Double?,
    val tripId: String?,
    val serviceDate: String?,
    val positionAt: Long?,
    val lastSeen: Long?,
    val state: String,
    val punctuality: String?,
    val delayMinutes: Int?,
    val fresh: Boolean = false,
    val stale: Boolean = false,
    /** Verified GTFS route identity from the feed (`line.route_id`, e.g. `jdf:route:199001`). */
    val routeId: String? = null,
    /** Upstream sub-feed that emitted this fix (`source`, e.g. `pid`) — preserved, never relabeled. */
    val upstreamSource: String? = null,
) {
    val sourceLabel: String get() = provider.label
    val isLive: Boolean get() = fresh && !stale
}

/**
 * Public Oběhy API v1 (Czech public transport). The OpenAPI is at
 * https://obehy.cz/api/v1/openapi.json; this client uses only documented endpoints.
 */
object Obehy {
    const val base = "https://obehy.cz/api/v1"
    private const val UA = "Kite-Maps-iOS (https://github.com/Brabal01/kite-maps)"
    private val client = Http.client(25)
    private val headers = mapOf("User-Agent" to UA)
    private val jsonHeaders = headers + ("Content-Type" to "application/json")

    data class Status(val releaseId: String, val generatedAt: Long?, val realtimeSources: Int)

    data class VehiclesAnswer(
        val vehicles: List<TransitVehicle>,
        /** 0 means the network failed; 200 is a valid answer, possibly empty. */
        val code: Int,
        val error: String? = null,
        /** A provider `Retry-After` on a 429, in milliseconds; null when absent or not seconds. */
        val retryAfterMs: Long? = null,
    ) {
        val valid: Boolean get() = code == 200 && error == null
        val empty: Boolean get() = valid && vehicles.isEmpty()
        /** The cell itself was rejected (422), not a temporary provider/network condition. */
        val invalidCell: Boolean get() = code == 422
        val rateLimited: Boolean get() = code == 429
    }

    /** A grid cell accepted by `/vehicles`: one aligned 1°, ½° or ¼° square. */
    data class VehicleCell(val size: Double, val west: Double, val south: Double, val east: Double, val north: Double) {
        val key: String get() = "obehy:${fmt("%.2f", size)}:${fmt("%.3f", west)},${fmt("%.3f", south)}"
        /**
         * The exact `bbox` query. Oběhy compares the text as well as the value: it accepts
         * `17.25,49.5,17.5,49.75` but rejects `17.250000,49.500000,17.500000,49.750000` and
         * `17.50,...` with 422 "bbox must be a cell of the map's grid". The old six-decimal
         * `%.6f` text was the city-zoom live-vehicle outage; keep this canonical and minimal.
         */
        val bbox: String get() = "${plain(west)},${plain(south)},${plain(east)},${plain(north)}"
    }

    suspend fun status(): Status? {
        val r = Http.getOrNull("$base/status", headers, client) ?: return null
        if (r.code != 200) return null
        return parseStatus(r.body)
    }

    fun parseStatus(data: ByteArray): Status? {
        val root = Json.obj(data) ?: return null
        return Status(
            releaseId = root["release_id"] as? String ?: "",
            generatedAt = Transitous.date(root["generated_at"]),
            realtimeSources = root["realtime"].asList()?.size ?: 0,
        )
    }

    suspend fun stops(south: Double, west: Double, north: Double, east: Double, limit: Int = 250): List<TransitStopPlace>? {
        val bbox = plain(west) + "," + plain(south) + "," + plain(east) + "," + plain(north)
        val r = Http.getOrNull("$base/stops?bbox=$bbox&limit=$limit", headers, client) ?: return null
        if (r.code != 200) return null
        return parseStops(r.body).take(limit)
    }

    fun parseStops(data: ByteArray): List<TransitStopPlace> {
        val root = Json.obj(data) ?: return emptyList()
        val list = root["stops"].asMaps() ?: return emptyList()
        return list.mapNotNull { s ->
            val id = s["location_id"] as? String ?: return@mapNotNull null
            val lat = s["latitude"].num() ?: return@mapNotNull null
            val lon = s["longitude"].num() ?: return@mapNotNull null
            val name = s["name"] as? String ?: return@mapNotNull null
            val group = s["group"].asMaps()?.firstOrNull()?.get("location_id") as? String
            TransitStopPlace(
                provider = TransitProvider.OBEHY,
                id = id,
                parentId = group ?: id,
                name = name,
                location = LatLng(lat, lon),
                modes = (s["modes"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                domain = s["domain"] as? String,
                code = (s["code"] as? String) ?: (s["stop_code"] as? String) ?: (s["stopCode"] as? String),
            )
        }
    }

    suspend fun departuresForStop(locationId: String, limit: Int = 30): Transitous.Board? {
        val r = Http.getOrNull("$base/stop-places/${urlEnc(locationId)}/departures?limit=$limit", headers, client) ?: return null
        if (r.code != 200) return null
        return parseDepartures(r.body)
    }

    /** The nearest stop place around [point], then its board. */
    suspend fun departures(point: LatLng, radius: Double = 250.0, limit: Int = 30): Transitous.Board? {
        val r = Http.getOrNull("$base/stops?near=${plain(point.lat)},${plain(point.lng)}&radius=${radius.roundToInt()}&limit=5", headers, client) ?: return null
        if (r.code != 200) return null
        val first = parseStops(r.body).firstOrNull() ?: return null
        val board = departuresForStop(first.id, limit) ?: return null
        return board.copy(stop = board.stop.ifBlank { first.name }, stopLocation = first.location)
    }

    fun parseDepartures(data: ByteArray): Transitous.Board? {
        val root = Json.obj(data) ?: return null
        val stop = root["stop"].asMap() ?: return null
        val stopName = stop["name"] as? String ?: ""
        val stopId = stop["location_id"] as? String
        val list = root["departures"].asMaps() ?: return null
        val rows = list.mapNotNull { d ->
            val tripId = d["trip_id"] as? String ?: return@mapNotNull null
            val line = d["line"].asMap() ?: return@mapNotNull null
            val scheduled = Transitous.date(d["scheduled"]) ?: return@mapNotNull null
            val estimated = Transitous.date(d["estimated"])
            val status = (d["status"] as? String)?.lowercase().orEmpty()
            val cancelled = status == "cancelled" || (d["punctuality"] as? String) == "cancelled"
            Transitous.Departure(
                line = (line["short_name"] as? String) ?: (line["long_name"] as? String).orEmpty(),
                mode = (line["mode"] as? String).orEmpty(),
                color = Transitous.hex(line["color"]),
                textColor = Transitous.hex(line["text_color"]),
                headsign = (d["headsign"] as? String) ?: (d["trip_short_name"] as? String).orEmpty(),
                time = estimated ?: scheduled,
                delayMinutes = d["delay_min"].int(),
                routeType = routeType((line["mode"] as? String).orEmpty()),
                tripId = tripId,
                routeId = line["route_id"] as? String,
                directionId = (d["direction_id"] as? String) ?: (d["directionId"]?.toString()),
                stopId = (d["location_id"] as? String) ?: stopId,
                scheduled = scheduled,
                realtime = estimated != null || status in setOf("predicted", "actual", "inferred"),
                cancelled = cancelled,
                platform = d["platform"] as? String,
                provider = TransitProvider.OBEHY,
                serviceDate = d["service_date"] as? String,
                stopSequence = d["sequence"].int(),
            )
        }
        return Transitous.Board(stopName, rows.sortedBy { it.time }, stopId, TransitProvider.OBEHY)
    }

    suspend fun trip(tripId: String, serviceDate: String): TransitTrip? {
        val r = Http.getOrNull("$base/trips/${urlEnc(tripId)}/${urlEnc(serviceDate)}?include=shape", headers, client) ?: return null
        if (r.code != 200) return null
        return parseTrip(r.body)
    }

    fun parseTrip(data: ByteArray): TransitTrip? {
        val root = Json.obj(data) ?: return null
        val tripId = root["trip_id"] as? String ?: return null
        val serviceDate = root["service_date"] as? String ?: ""
        val line = root["line"].asMap() ?: return null
        val calls = root["calls"].asMaps() ?: return null
        if (calls.isEmpty()) return null
        val stops = calls.mapNotNull { c ->
            val name = c["name"] as? String ?: return@mapNotNull null
            val lat = c["latitude"].num()
            val lon = c["longitude"].num()
            val scheduledDep = Transitous.date(c["scheduled_departure"])
            val scheduledArr = Transitous.date(c["scheduled_arrival"])
            val estimatedDep = Transitous.date(c["estimated_departure"])
            val estimatedArr = Transitous.date(c["estimated_arrival"])
            TransitStop(
                id = c["location_id"] as? String,
                name = name,
                lat = lat,
                lng = lon,
                scheduled = scheduledDep ?: scheduledArr,
                realtime = estimatedDep ?: estimatedArr,
                platform = c["platform"] as? String,
                cancelled = (c["status"] as? String) == "cancelled",
                sequence = c["sequence"].int() ?: 0,
            )
        }
        if (stops.isEmpty()) return null
        val shape = root["shape"].asMap()
        val coords = shape?.get("coordinates").asList()?.mapNotNull { p ->
            val xy = p.asList() ?: return@mapNotNull null
            val lon = xy.getOrNull(0).num() ?: return@mapNotNull null
            val lat = xy.getOrNull(1).num() ?: return@mapNotNull null
            LatLng(lat, lon)
        }.orEmpty()
        val stopPath = stops.mapNotNull { s -> s.lat?.let { lat -> s.lng?.let { lng -> LatLng(lat, lng) } } }
        val path = when {
            coords.size >= 2 -> coords
            stopPath.size >= 3 -> stopPath
            else -> emptyList()
        }
        val shapeKind = when {
            coords.size >= 2 -> "provider"
            stopPath.size >= 3 -> "stops"
            else -> "none"
        }
        val first = stops.first()
        val last = stops.last()
        val depart = first.at
        val arrive = last.at
        val mode = (line["mode"] as? String).orEmpty()
        val cancelled = stops.any { it.cancelled } || (root["realtime"].asMap()?.get("lifecycle") as? String) == "cancelled"
        val realtime = root["realtime"].asMap()
        // Oběhy usually has no directionId; preserve one if ever present and always derive a
        // verified terminus headsign (provider field, else the observed last call) so exact-trip
        // resolution can refuse an opposite run instead of guessing via firstOrNull().
        val headsign = listOfNotNull(root["headsign"] as? String, root["trip_headsign"] as? String)
            .map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: last.name
        val leg = TransitLeg(
            isWalk = false,
            mode = mode,
            routeType = routeType(mode),
            line = (line["short_name"] as? String) ?: (line["long_name"] as? String).orEmpty(),
            color = Transitous.hex(line["color"]),
            textColor = Transitous.hex(line["text_color"]),
            directionId = (root["direction_id"] as? String) ?: (root["directionId"]?.toString()),
            headsign = headsign,
            fromName = first.name,
            toName = last.name,
            depart = depart,
            arrive = arrive,
            durationSeconds = if (depart != null && arrive != null) (arrive - depart) / 1000.0 else 0.0,
            distanceMeters = Geo.length(path),
            stops = stops.size,
            delayMinutes = realtime?.get("delay_min").int(),
            path = path,
            tripId = tripId,
            routeId = line["route_id"] as? String,
            agencyName = root["agency"] as? String,
            serviceName = root["trip_short_name"] as? String,
            scheduledDepart = first.scheduled,
            scheduledArrive = last.scheduled,
            realtime = realtime != null && realtime["lifecycle"] != "cancelled",
            cancelled = cancelled,
            fromStopId = first.id,
            toStopId = last.id,
            fromPlatform = first.platform,
            toPlatform = last.platform,
            stopTimes = stops,
            shapeKind = shapeKind,
            provider = TransitProvider.OBEHY,
            serviceDate = serviceDate,
        )
        val note = when {
            cancelled -> "Cancelled by the provider."
            shapeKind == "none" -> "The provider sent no shape for this service; no connector is invented."
            stops.size < 2 -> "The provider returned no ordered stop list."
            else -> null
        }
        return TransitTrip(
            depart = depart,
            arrive = arrive,
            durationSeconds = leg.durationSeconds,
            transfers = 0,
            legs = listOf(leg),
            id = "obehy:$tripId:$serviceDate",
            fullService = true,
            provider = TransitProvider.OBEHY,
            serviceDate = serviceDate,
            note = note,
        )
    }

    /**
     * Enrich MOTIS/Transitous itinerary legs through the documented `POST /journeys/enrich`.
     * A leg is matched by its exact `tripId`; a line-name match is never used. Anything except
     * `resolved` leaves the original Transitous leg untouched.
     */
    suspend fun enrich(trips: List<TransitTrip>): List<TransitTrip> {
        val rides = trips.flatMap { it.rides }.filter { !it.tripId.isNullOrBlank() }
        if (rides.isEmpty()) return trips
        val body = mapOf("legs" to rides.map { leg ->
            mapOf(
                "trip_id" to leg.tripId,
                "from_stop_id" to leg.fromStopId,
                "to_stop_id" to leg.toStopId,
                "stop_ids" to leg.stopTimes.mapNotNull { it.id },
            )
        })
        val r = Http.post("$base/journeys/enrich", Json.write(body).encodeToByteArray(), "application/json", jsonHeaders, client)
        if (r.code != 200) return trips
        return applyEnrichment(trips, parseEnrichment(r.body))
    }

    /**
     * Resolve Transitous board trip ids through the documented `/journeys/enrich` endpoint before
     * combining boards. Only a resolved exact MOTIS trip id changes the provider/trip identity;
     * unresolved rows (for example FlixBus) stay untouched and cannot be merged by line number.
     */
    suspend fun enrichDepartures(departures: List<Transitous.Departure>): List<Transitous.Departure> {
        val rows = departures.filter {
            it.provider == TransitProvider.TRANSITOUS && !it.tripId.isNullOrBlank()
        }
        if (rows.isEmpty()) return departures
        val body = mapOf("legs" to rows.map { d ->
            mapOf(
                "trip_id" to d.tripId,
                "from_stop_id" to d.stopId,
                "stop_ids" to listOfNotNull(d.stopId),
            )
        })
        val r = try {
            Http.post("$base/journeys/enrich", Json.write(body).encodeToByteArray(), "application/json", jsonHeaders, client)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return departures
        }
        if (r.code != 200) return departures
        return applyDepartureEnrichment(departures, parseEnrichment(r.body))
    }

    /** Pure offline mapping; unresolved or unpaired departures keep their original source identity. */
    fun applyDepartureEnrichment(
        departures: List<Transitous.Departure>,
        enriched: List<Pair<String, Enriched>>,
    ): List<Transitous.Departure> {
        if (enriched.isEmpty()) return departures
        val byMotis = enriched.associateBy { it.first }
        return departures.map { d ->
            if (d.provider != TransitProvider.TRANSITOUS) return@map d
            val hit = d.tripId?.let { byMotis[it] }?.second ?: return@map d
            if (hit.outcome != "resolved") return@map d
            val ref = hit.trip ?: return@map d
            d.copy(
                provider = TransitProvider.OBEHY,
                tripId = ref.first,
                serviceDate = ref.second,
                line = hit.line ?: d.line,
                color = hit.color ?: d.color,
                textColor = hit.textColor ?: d.textColor,
                headsign = hit.headsign ?: d.headsign,
                routeId = hit.routeId ?: d.routeId,
                realtime = hit.realtime || d.realtime,
                cancelled = hit.cancelled || d.cancelled,
            )
        }
    }

    /** Pure enrichment mapping, kept public so the exact-trip-id rule is testable offline. */
    fun applyEnrichment(trips: List<TransitTrip>, enriched: List<Pair<String, Enriched>>): List<TransitTrip> {
        if (enriched.isEmpty()) return trips
        val byMotis = enriched.associateBy { it.first }
        return trips.map { trip ->
            val legs = trip.legs.map { leg ->
                val hit = leg.tripId?.let { byMotis[it] } ?: return@map leg
                if (hit.second.outcome != "resolved") return@map leg
                val ref = hit.second.trip ?: return@map leg
                val calls = hit.second.calls
                leg.copy(
                    provider = TransitProvider.OBEHY,
                    tripId = ref.first,
                    serviceDate = ref.second,
                    line = hit.second.line ?: leg.line,
                    color = hit.second.color ?: leg.color,
                    textColor = hit.second.textColor ?: leg.textColor,
                    headsign = hit.second.headsign ?: leg.headsign,
                    routeId = hit.second.routeId ?: leg.routeId,
                    agencyName = hit.second.agency ?: leg.agencyName,
                    stopTimes = if (hit.second.legCalls && calls.isNotEmpty()) calls else leg.stopTimes,
                    realtime = hit.second.realtime || leg.realtime,
                    cancelled = hit.second.cancelled || leg.cancelled,
                )
            }
            trip.copy(
                legs = legs,
                provider = if (legs.any { !it.isWalk && it.provider == TransitProvider.OBEHY }) TransitProvider.OBEHY else trip.provider,
                serviceDate = legs.firstNotNullOfOrNull { it.serviceDate } ?: trip.serviceDate,
            )
        }
    }

    data class Enriched(
        val motisTripId: String,
        val outcome: String,
        val trip: Pair<String, String>?,
        val line: String?,
        val color: Long?,
        val textColor: Long?,
        val headsign: String?,
        val routeId: String?,
        val agency: String?,
        val realtime: Boolean,
        val cancelled: Boolean,
        val calls: List<TransitStop>,
        val legCalls: Boolean,
    )

    fun parseEnrichment(data: ByteArray): List<Pair<String, Enriched>> {
        val root = Json.obj(data) ?: return emptyList()
        val legs = root["legs"].asMaps() ?: return emptyList()
        return legs.mapNotNull { e ->
            val motis = e["motis_trip_id"] as? String ?: return@mapNotNull null
            val outcome = e["outcome"] as? String ?: return@mapNotNull null
            val tripRef = e["trip"].asMap()
            val trip = if (tripRef != null) {
                val id = tripRef["trip_id"] as? String ?: return@mapNotNull null
                val date = tripRef["service_date"] as? String ?: return@mapNotNull null
                id to date
            } else null
            val line = e["line"].asMap()
            val realtime = e["realtime"].asMap()
            val calls = e["calls"].asMaps()?.mapNotNull { c -> call(c) }.orEmpty()
            motis to Enriched(
                motisTripId = motis,
                outcome = outcome,
                trip = trip,
                line = (line?.get("short_name") as? String) ?: (line?.get("long_name") as? String),
                color = Transitous.hex(line?.get("color")),
                textColor = Transitous.hex(line?.get("text_color")),
                headsign = e["headsign"] as? String,
                routeId = line?.get("route_id") as? String,
                agency = e["agency"] as? String,
                realtime = realtime != null && realtime["lifecycle"] != "cancelled",
                cancelled = (realtime?.get("lifecycle") as? String) == "cancelled",
                calls = calls,
                legCalls = e["leg_calls"] == true,
            )
        }
    }

    private fun call(c: Map<String, Any?>): TransitStop? {
        val name = c["name"] as? String ?: return null
        return TransitStop(
            id = c["location_id"] as? String,
            name = name,
            lat = c["latitude"].num(),
            lng = c["longitude"].num(),
            scheduled = Transitous.date(c["scheduled_departure"]) ?: Transitous.date(c["scheduled_arrival"]),
            realtime = Transitous.date(c["estimated_departure"]) ?: Transitous.date(c["estimated_arrival"]),
            platform = c["platform"] as? String,
            cancelled = (c["status"] as? String) == "cancelled",
            sequence = c["sequence"].int() ?: 0,
        )
    }

    // Vehicles

    /**
     * A grid cell containing [lat]/[lng]. Only 1°, ½° and ¼° squares aligned on their own
     * multiples are accepted by the server; an arbitrary viewport would answer 422.
     */
    fun cellFor(lat: Double, lng: Double, size: Double): VehicleCell? {
        if (size !in setOf(1.0, 0.5, 0.25)) return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        val west = floor(lng / size) * size
        val south = floor(lat / size) * size
        return VehicleCell(size, west, south, west + size, south + size)
    }

    /** The small set of cells covering a viewport; empty when it would take more than [max]. */
    fun cellsForViewport(south: Double, west: Double, north: Double, east: Double, size: Double, max: Int = 4): List<VehicleCell> {
        if (size !in setOf(1.0, 0.5, 0.25)) return emptyList()
        if (!south.isFinite() || !west.isFinite() || !north.isFinite() || !east.isFinite()) return emptyList()
        if (north < -90.0 || south > 90.0 || west < -180.0 || east > 180.0) return emptyList()
        if (north < south || east < west) return emptyList()
        val x0 = floor(west / size).toInt(); val x1 = floor(east / size).toInt()
        val y0 = floor(south / size).toInt(); val y1 = floor(north / size).toInt()
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > max) return emptyList()
        val out = mutableListOf<VehicleCell>()
        for (y in y0..y1) for (x in x0..x1) out.add(VehicleCell(size, x * size, y * size, (x + 1) * size, (y + 1) * size))
        return out
    }

    /** 1° at a regional view, ½° near a city, ¼° in a city; the map layer never asks for more. */
    fun cellSizeForZoom(zoom: Double): Double = when {
        zoom >= 13.0 -> 0.25
        zoom >= 10.5 -> 0.5
        else -> 1.0
    }

    suspend fun vehicles(cell: VehicleCell): VehiclesAnswer {
        val r = try {
            Http.get("$base/vehicles?bbox=${cell.bbox}", headers, client)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return VehiclesAnswer(emptyList(), 0, "network")
        }
        return parseVehicles(r.code, r.body, retryAfterMs(r.headers["Retry-After"]))
    }

    /** `Retry-After` in seconds, as documented for 429; an HTTP-date is left to the normal retry floor. */
    fun retryAfterMs(value: String?): Long? =
        value?.trim()?.toLongOrNull()?.takeIf { it in 1..86_400 }?.times(1_000L)

    fun parseVehicles(code: Int, data: ByteArray?, retryAfterMs: Long? = null): VehiclesAnswer {
        if (code != 200) {
            val why = when (code) {
                422 -> "invalid cell"
                429 -> "rate limited"
                else -> "HTTP $code"
            }
            return VehiclesAnswer(emptyList(), code, why, retryAfterMs)
        }
        val root = data?.let { Json.obj(it) } ?: return VehiclesAnswer(emptyList(), code, "unreadable")
        val list = root["vehicles"].asMaps() ?: return VehiclesAnswer(emptyList(), code, "unreadable")
        val vehicles = list.mapNotNull { v ->
            val id = v["vehicle_id"] as? String ?: return@mapNotNull null
            if (id.isBlank()) return@mapNotNull null
            val lat = v["latitude"].num() ?: return@mapNotNull null
            val lon = v["longitude"].num() ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val positionAt = Transitous.date(v["position_at"])
            val lastSeen = Transitous.date(v["last_seen"])
            // No timestamp means no verified live position. A timetable row or a scheduled
            // FlixBus must never become a map vehicle merely because it has a destination.
            if (positionAt == null && lastSeen == null) return@mapNotNull null
            val line = v["line"].asMap()
            val mode = (line?.get("mode") as? String).orEmpty()
            TransitVehicle(
                provider = TransitProvider.OBEHY,
                id = id,
                line = (line?.get("short_name") as? String) ?: (line?.get("long_name") as? String).orEmpty(),
                mode = mode,
                routeType = line?.get("route_type").int() ?: line?.get("routeType").int() ?: routeType(mode),
                color = Transitous.hex(line?.get("color")),
                textColor = Transitous.hex(line?.get("text_color")),
                headsign = v["headsign"] as? String,
                location = LatLng(lat, lon),
                bearing = v["bearing"].num(),
                tripId = v["trip_id"] as? String,
                serviceDate = v["service_date"] as? String,
                positionAt = positionAt,
                lastSeen = lastSeen,
                state = v["state"] as? String ?: "",
                punctuality = v["punctuality"] as? String,
                delayMinutes = v["delay_min"].int(),
                routeId = line?.get("route_id") as? String,
                upstreamSource = v["source"] as? String,
            )
        }
        return VehiclesAnswer(dedupe(vehicles), code)
    }

    /** Same provider vehicle in overlapping cells keeps one row, the newest position. */
    fun dedupe(vehicles: List<TransitVehicle>): List<TransitVehicle> {
        val out = LinkedHashMap<String, TransitVehicle>()
        for (v in vehicles) {
            val key = LiveVehicleSourcePolicy.identityKey(v)
            val old = out[key]
            if (old == null || (v.positionAt ?: 0) >= (old.positionAt ?: 0)) out[key] = v
        }
        return out.values.toList()
    }

    private fun routeType(mode: String): Int? = when (mode.lowercase()) {
        "tram" -> 0
        "subway", "metro" -> 1
        "rail", "train", "regional_rail", "long_distance", "night_rail" -> 2
        "bus" -> 3
        "ferry" -> 4
        "trolleybus" -> 11
        else -> null
    }
}

/**
 * One in-flight feed request: a provider switch, a layer switch-off or a newer view invalidates
 * an older answer. Kept pure so the stale-response rule is testable without a network.
 */
class TransitResponseGate {
    private var generation = 0

    fun begin(): Int = ++generation

    fun invalidate() { generation++ }

    fun accepts(token: Int): Boolean = token == generation
}

/**
 * Per-cell vehicle cache. A valid empty cell is remembered as empty; it is not an error and not
 * evidence that the provider lacks coverage. Fresh positions are shown live, older ones stale,
 * and after [staleMs] they disappear.
 */
class ObehyVehicleStore {
    private class Cached(val at: Long, val vehicles: List<TransitVehicle>)

    private val lock = KLock()
    private val cells = linkedMapOf<String, Cached>()
    @Volatile var version: Int = 0
        private set

    companion object {
        /**
         * How long a cached cell may be used without asking Oběhy again. This is deliberately
         * shorter than [freshMs]: a stationary visible cell revalidates about every 25 s while a
         * provider position remains live for [freshMs]. Refreshing the cell must never age a
         * live marker early — coordinate freshness is read from the provider's own position
         * timestamp, presence from the fetch clock (see [snapshot]).
         */
        const val revalidationMs = 12_000L
        /** C2: the selected vehicle's own cell revalidates faster than the background cells. */
        const val priorityRevalidationMs = 10_000L
        /** C2: with no vehicle selected/followed, visible cells idle at the slower cadence. */
        const val idleRevalidationMs = 30_000L
        /**
         * Provider-position observation freshness: how old the vehicle's own upstream fix
         * may be while it still counts as live. The controlling observation is
         * [TransitVehicle.positionAt] whenever it exists — it is the timestamp of the
         * coordinates being drawn. [TransitVehicle.lastSeen] is only a fallback for rows
         * with no position time: nothing in the documented payload proves a newer
         * last-seen re-confirms the same coordinates, so it must not promote an old
         * position (captured payloads show last-seen up to a minute past the fix).
         * Real Oběhy feeds report fixes on a ~60 s cadence (captured Olomouc payloads,
         * 2026-12-11), so the old 45 s band dropped live pins between 30 s
         * revalidations of a stationary viewport — vehicles vanished mid-cycle.
         */
        const val freshMs = 90_000L
        /**
         * Bounded clock skew tolerated on provider timestamps: an observation at most
         * this far in the future still counts (age clamped to zero); further in the
         * future it is untrustworthy and can never be live. Missing timestamps and
         * untrustworthy-future observations are stale at best, never live.
         */
        const val maxFutureSkewMs = 120_000L
        /**
         * Presence freshness, the second clock: how long ago a *successful* fetch of the
         * vehicle's cell actually contained it. Live requires both clocks fresh — being
         * listed by the provider just now ([presenceMs]) and a fix that is not old
         * ([freshMs]) — so a transient outage preserves still-fresh observations until
         * genuine expiry, while an ancient upstream fix is never relabelled live merely
         * because the cell was just fetched.
         */
        const val presenceMs = 90_000L
        const val staleMs = 5 * 60_000L
        const val maxCells = 200
        val shared by lazy { ObehyVehicleStore() }
    }

    fun clear() {
        lock.locked {
            if (cells.isEmpty()) return
            cells.clear(); version++
        }
    }

    /** Cells that are missing or older than [revalidationMs]. Never compared with [freshMs]. */
    fun due(keys: List<String>, now: Long = nowMillis()): List<String> = due(keys, now, priorityKey = null, idle = false)

    /**
     * C2 cadence-aware due check: the selected vehicle's cell revalidates at
     * [priorityRevalidationMs], other visible cells at [revalidationMs] while active, and
     * everything idles at [idleRevalidationMs] when nothing is selected/followed.
     */
    fun due(
        keys: List<String>,
        now: Long = nowMillis(),
        priorityKey: String? = null,
        idle: Boolean = false,
    ): List<String> = lock.locked {
        keys.filter { k ->
            val threshold = when {
                k == priorityKey -> priorityRevalidationMs
                idle -> idleRevalidationMs
                else -> revalidationMs
            }
            cells[k]?.let { now - it.at >= threshold } ?: true
        }
    }

    fun put(key: String, vehicles: List<TransitVehicle>, now: Long = nowMillis()) = lock.locked {
        cells[key] = Cached(now, vehicles)
        if (cells.size > maxCells) {
            for (old in cells.entries.sortedBy { it.value.at }.take(cells.size - maxCells / 2)) cells.remove(old.key)
        }
        version++
    }

    /**
     * Every cached vehicle, deduped across cell borders and marked fresh/stale/expired by
     * two clocks (Stage C): the upstream fix age and the last successful fetch time of a
     * cell that contained the vehicle. Live = recently listed by the provider AND a
     * trustworthy fix within [freshMs] — positionAt controls freshness whenever present
     * (lastSeen is fallback only), missing or beyond-skew future observations are never
     * live. A vehicle only listed long ago, or whose fix is ancient even though just
     * fetched, is stale (kept for status, never a pin) or expired (dropped). A failed
     * refresh never touches the cache, so still-fresh observations survive a transient
     * outage until these bands genuinely expire them.
     */
    fun snapshot(now: Long = nowMillis()): List<TransitVehicle> {
        class Occ(val vehicle: TransitVehicle, var fetchedAt: Long)
        // Coordinate freshness is controlled by positionAt; lastSeen only fills in
        // when positionAt is absent (see freshMs). 0 = no trustworthy observation.
        fun observedAt(v: TransitVehicle): Long = v.positionAt ?: v.lastSeen ?: 0L
        val byId = linkedMapOf<String, Occ>()
        lock.locked {
            for (cell in cells.values) {
                for (v in cell.vehicles) {
                    val old = byId[v.id]
                    when {
                        old == null -> byId[v.id] = Occ(v, cell.at)
                        cell.at > old.fetchedAt -> {
                            // Presence is the newest fetch containing this id on any cell;
                            // the shown row stays the newest-fix occurrence.
                            val keepFix = observedAt(v) > observedAt(old.vehicle)
                            byId[v.id] = Occ(if (keepFix) v else old.vehicle, cell.at)
                        }
                        observedAt(v) > observedAt(old.vehicle) -> byId[v.id] = Occ(v, old.fetchedAt)
                    }
                }
            }
        }
        return byId.values.mapNotNull { occ ->
            val v = occ.vehicle
            val observed = observedAt(v)
            // No observation, or one implausibly far in the future, is untrustworthy:
            // stale at best while presence lasts, never live. Within bounded skew the
            // age clamps to zero (device/provider clocks differ by seconds).
            val untrustworthy = observed <= 0L || observed > now + maxFutureSkewMs
            val fixAge = if (observed > 0L) (now - observed).coerceAtLeast(0L) else null
            val presenceAge = (now - occ.fetchedAt).coerceAtLeast(0L)
            when {
                presenceAge > staleMs -> null
                !untrustworthy && fixAge != null && fixAge > staleMs -> null
                !untrustworthy && presenceAge <= presenceMs && fixAge != null && fixAge <= freshMs ->
                    v.copy(fresh = true, stale = false)
                else -> v.copy(fresh = false, stale = true)
            }
        }
    }

    fun isEmpty(): Boolean = lock.locked { cells.isEmpty() }
}

/**
 * Canonical decimal query text: six digits are enough for a coordinate, but trailing zeros are
 * removed. Oběhy's viewport grammar rejects padded numbers (`17.250000`, `17.50`); see
 * [Obehy.VehicleCell.bbox]. `-0.0` is written as `0`.
 */
private fun plain(v: Double): String {
    if (v == 0.0) return "0"
    var s = fmt("%.6f", v)
    if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
    return s
}
