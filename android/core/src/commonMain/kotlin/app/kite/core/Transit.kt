package app.kite.core

import kotlin.concurrent.Volatile
import kotlin.time.Instant
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A stop place from either provider. [id] is the provider's stop id, [parentId] its stable parent. */
data class TransitStopPlace(
    val provider: TransitProvider,
    val id: String,
    val parentId: String,
    val name: String,
    val location: LatLng,
    val modes: List<String> = emptyList(),
    val domain: String? = null,
    /** Provider stop code/ID when it is safe to compare across sources; never a name guess. */
    val code: String? = null,
) {
    val pinId: String get() = "transit-place:${provider.key}:$id"
}

/** One dated call along a transit leg. Times are epoch millis; scheduled and realtime stay separate. */
data class TransitStop(
    val id: String?,
    val name: String,
    val lat: Double?,
    val lng: Double?,
    val scheduled: Long?,
    val realtime: Long?,
    val platform: String?,
    val cancelled: Boolean,
    val sequence: Int,
) {
    val at: Long? get() = realtime ?: scheduled
    val delayMinutes: Int?
        get() = if (scheduled != null && realtime != null) ((realtime - scheduled) / 60_000.0).roundToInt() else null
}

/** One part of a transit trip: a walk, or a ride on one line between two stops. Times are epoch millis. */
data class TransitLeg(
    val isWalk: Boolean,
    val mode: String,
    /** GTFS route_type when the provider sent it (11 = trolleybus, not a line-number guess). */
    var routeType: Int? = null,
    var line: String = "",
    var color: Long? = null,
    var textColor: Long? = null,
    var headsign: String? = null,
    val fromName: String = "",
    val toName: String = "",
    val depart: Long? = null,
    val arrive: Long? = null,
    val durationSeconds: Double = 0.0,
    var distanceMeters: Double = 0.0,
    var stops: Int = 0,
    var delayMinutes: Int? = null,
    var path: List<LatLng> = emptyList(),
    /** Provider identity, preserved so the whole line can be opened without guessing from its number. */
    var tripId: String? = null,
    var routeId: String? = null,
    var directionId: String? = null,
    var agencyName: String? = null,
    var serviceName: String? = null,
    var scheduledDepart: Long? = null,
    var scheduledArrive: Long? = null,
    var realtime: Boolean = false,
    var cancelled: Boolean = false,
    var fromStopId: String? = null,
    var toStopId: String? = null,
    var fromPlatform: String? = null,
    var toPlatform: String? = null,
    /** The full ordered stop list when the provider supplied it (from -> intermediate -> to). */
    var stopTimes: List<TransitStop> = emptyList(),
    /** "provider" shape, "stops" polyline, or the old honest "straight" fallback. */
    var shapeKind: String = "none",
    /** Which source supplied this leg's trip id and times. */
    var provider: TransitProvider = TransitProvider.TRANSITOUS,
    /** Service date for the provider trip id (Oběhy requires it). */
    var serviceDate: String? = null,
) {
    val vehicle: Vehicle get() = Vehicle.of(mode, routeType)

    enum class Vehicle(val label: String) {
        WALK("Walk"),
        BUS("Bus"),
        TROLLEYBUS("Trolleybus"),
        METRO("Metro"),
        TRAM("Tram"),
        TRAIN("Train"),
        FERRY("Ferry"),
        OTHER("Transit");

        companion object {
            fun of(mode: String, routeType: Int? = null): Vehicle {
                // GTFS route_type is more specific than the general mode: 11 is a trolleybus even
                // when OTP labels the leg simply "BUS".
                when (routeType) {
                    0, 5 -> return TRAM
                    1 -> return METRO
                    2 -> return TRAIN
                    3 -> return BUS
                    4 -> return FERRY
                    11 -> return TROLLEYBUS
                    12 -> return TRAIN
                }
                return when (mode) {
                    "WALK", "BIKE", "CAR", "RENTAL" -> WALK
                    "BUS", "COACH", "LONG_DISTANCE_BUS", "ODM", "FLEX" -> BUS
                    "TROLLEYBUS", "TROLLEY_BUS" -> TROLLEYBUS
                    "SUBWAY", "METRO" -> METRO
                    "TRAM", "CABLE_CAR", "FUNICULAR", "AERIAL_LIFT" -> TRAM
                    "FERRY" -> FERRY
                    else -> if (mode.contains("RAIL") || mode == "SUBURBAN" || mode == "LONG_DISTANCE") TRAIN else OTHER
                }
            }
        }
    }
}

/** One way to get there by public transit. */
data class TransitTrip(
    val depart: Long?,
    val arrive: Long?,
    val durationSeconds: Double,
    val transfers: Int,
    val legs: List<TransitLeg>,
    val id: String = newId(),
    /** True only when the provider returned the whole service, not just the selected section. */
    val fullService: Boolean = false,
    val provider: TransitProvider = TransitProvider.TRANSITOUS,
    val serviceDate: String? = null,
    /** Human note when the service is cancelled, short or lacks geometry; shown next to the trip. */
    val note: String? = null,
) {
    val rides: List<TransitLeg> get() = legs.filter { !it.isWalk }
    val walkSeconds: Double get() = legs.filter { it.isWalk }.sumOf { it.durationSeconds }
    val path: List<LatLng> get() = legs.flatMap { it.path }
    val realtime: Boolean get() = rides.any { it.realtime }
    val cancelled: Boolean get() = rides.any { it.cancelled }
    /** Stable identity for a selected service, not a random UI key. */
    val serviceKey: String get() = rides.mapNotNull { it.tripId }.distinct().joinToString("+").ifEmpty { id }
}

/** Public transit directions from Transitous (transitous.org), keyless, with live delays where agencies send them. */
object Transitous {
    const val base = "https://api.transitous.org"
    private val client = Http.client(25)
    private val headers = mapOf("User-Agent" to "Kite-Maps-iOS/0.8.2 (https://github.com/Brabal01/kite-maps)")

    fun planURL(from: LatLng, to: LatLng, max: Int = 5, timeMillis: Long? = null, arriveBy: Boolean = false): String {
        var s = "$base/api/v1/plan?fromPlace=${from.lat.plain()},${from.lng.plain()}&toPlace=${to.lat.plain()},${to.lng.plain()}&numItineraries=$max"
        if (timeMillis != null) {
            s += "&time=" + Instant.fromEpochMilliseconds(timeMillis).toString().replace(Regex("\\.\\d+Z$"), "Z")
            if (arriveBy) s += "&arriveBy=true"
        }
        return s
    }

    /** Trips leaving now, or around [timeMillis]. Throws on a network error. */
    suspend fun plan(from: LatLng, to: LatLng, timeMillis: Long? = null, arriveBy: Boolean = false): List<TransitTrip> {
        val r = Http.get(planURL(from, to, timeMillis = timeMillis, arriveBy = arriveBy), headers, client)
        if (r.code != 200) throw KiteError.http(r.code)
        return parse(r.body)
    }

    /** H1: versioned MOTIS v6 plan URL with cursor paging (Earlier/Later, never auto-looped). */
    fun planPageURL(
        from: LatLng,
        to: LatLng,
        max: Int = 5,
        timeMillis: Long? = null,
        arriveBy: Boolean = false,
        pageCursor: String? = null,
    ): String {
        var s = "$base/api/v6/plan?fromPlace=${from.lat.plain()},${from.lng.plain()}&toPlace=${to.lat.plain()},${to.lng.plain()}&numItineraries=$max"
        if (timeMillis != null) {
            s += "&time=" + Instant.fromEpochMilliseconds(timeMillis).toString().replace(Regex("\\.\\d+Z$"), "Z")
            if (arriveBy) s += "&arriveBy=true"
        }
        if (!pageCursor.isNullOrBlank()) s += "&pageCursor=${urlEnc(pageCursor)}"
        return s
    }

    /** H1: one v6 page (null on provider/network failure); cursors retained for paging. */
    suspend fun planPage(
        from: LatLng,
        to: LatLng,
        timeMillis: Long? = null,
        arriveBy: Boolean = false,
        pageCursor: String? = null,
    ): TransitPlanPage? {
        val r = Http.getOrNull(
            planPageURL(from, to, timeMillis = timeMillis, arriveBy = arriveBy, pageCursor = pageCursor),
            headers, client,
        ) ?: return null
        if (r.code != 200) return null
        return parsePage(r.body, nowMillis())
    }

    /** Parses a v6 page body; itinerary/leg shapes share the v1 mapper with v6 fallbacks. */
    fun parsePage(data: ByteArray, fetchedAtMillis: Long = nowMillis()): TransitPlanPage {
        val root = Json.obj(data)
        val trips = parse(data)
        return TransitPlanPage(
            trips = trips,
            nextPageCursor = (root?.get("nextPageCursor") as? String)?.takeIf { it.isNotBlank() },
            previousPageCursor = (root?.get("previousPageCursor") as? String)?.takeIf { it.isNotBlank() },
            fetchedAtMillis = fetchedAtMillis,
            status = if (trips.isEmpty()) TransitPlanPageStatus.EMPTY else TransitPlanPageStatus.OK,
        )
    }

    /** Whole-service trip details are cached by provider trip id; live results shorter than timetable. */
    private data class CachedTrip(val atMillis: Long, val trip: TransitTrip)
    private val tripCache = mutableMapOf<String, CachedTrip>()

    /** The whole service for one verified trip id (v1 trip endpoint, detailed legs). Null = unavailable. */
    suspend fun trip(tripId: String): TransitTrip? {
        val now = nowMillis()
        tripCache[tripId]?.let { c ->
            val ttl = if (c.trip.realtime) 30_000L else 300_000L
            if (now - c.atMillis in 0..ttl) return c.trip
        }
        val r = Http.getOrNull("$base/api/v1/trip?tripId=${urlEnc(tripId)}&detailedLegs=true", headers, client) ?: return null
        if (r.code != 200) return null
        val parsed = parseTripDetail(r.body) ?: return null
        tripCache[tripId] = CachedTrip(now, parsed)
        return parsed
    }

    fun parseTripDetail(data: ByteArray): TransitTrip? {
        val root = Json.obj(data) ?: return null
        val itinerary = when {
            root["legs"].asMaps() != null -> root
            root["trip"].asMap() != null -> root["trip"].asMap()
            root["itineraries"].asMaps()?.firstOrNull() != null -> root["itineraries"].asMaps()?.firstOrNull()
            else -> null
        } ?: return null
        return itinerary(itinerary)?.copy(fullService = true, provider = TransitProvider.TRANSITOUS)
    }

    data class Departure(
        val line: String, val mode: String, val color: Long?, val textColor: Long?, val headsign: String,
        val time: Long, val delayMinutes: Int?,
        val routeType: Int? = null,
        val tripId: String? = null,
        val routeId: String? = null,
        val directionId: String? = null,
        val stopId: String? = null,
        val scheduled: Long? = null,
        val realtime: Boolean = false,
        val cancelled: Boolean = false,
        val platform: String? = null,
        val provider: TransitProvider = TransitProvider.TRANSITOUS,
        val serviceDate: String? = null,
        /** Agency UTC offset (minutes) when the provider sends one; null falls back to local time. */
        val agencyOffsetMinutes: Int? = null,
        val agencyTimeZone: String? = null,
        /** Provider call sequence at the board stop when supplied; part of exact loop identity. */
        val stopSequence: Int? = null,
    ) {
        val vehicle get() = TransitLeg.Vehicle.of(mode, routeType)
    }

    data class Board(
        val stop: String,
        val departures: List<Departure>,
        val stopId: String? = null,
        val provider: TransitProvider = TransitProvider.TRANSITOUS,
        /** Exact provider stop coordinates when the nearest-stop query returned them. */
        val stopLocation: LatLng? = null,
    )

    /** The departure board for the stop nearest [point] (its parent station, so every platform is on one board). */
    suspend fun departures(point: LatLng, radius: Double = 150.0): Board? {
        val dLat = radius / 111_320
        val dLng = radius / (111_320 * cos(point.lat * PI / 180))
        val r = Http.getOrNull("$base/api/v1/map/stops?min=${(point.lat - dLat).plain()},${(point.lng - dLng).plain()}&max=${(point.lat + dLat).plain()},${(point.lng + dLng).plain()}", headers, client) ?: return null
        val stops = Json.parse(r.body).asMaps() ?: return null
        data class S(val name: String, val id: String, val parent: String?, val d: Double, val location: LatLng)
        val nearest = stops.mapNotNull { s ->
            val id = (s["parentId"] as? String) ?: (s["stopId"] as? String) ?: return@mapNotNull null
            val p = point(s) ?: return@mapNotNull null
            S(s["name"] as? String ?: "", id, s["parentId"] as? String, p.distanceTo(point), p)
        }.sortedBy { it.d }
        val first = nearest.firstOrNull() ?: return null
        val ids = nearest.filter { it.name == first.name || it.d - first.d < 25 }.map { it.id }.distinct().take(4)
        val all = mutableListOf<Departure>()
        for (id in ids) {
            val d = Http.getOrNull("$base/api/v1/stoptimes?stopId=${urlEnc(id)}&n=30", headers, client) ?: continue
            all += parseStopTimes(d.body, first.name, id)
        }
        if (all.isEmpty()) return null
        val seen = HashSet<String>()
        return Board(
            first.name, all.sortedBy { it.time }.filter { seen.add(boardRowKey(it)) },
            first.parent ?: first.id, stopLocation = first.location,
        )
    }

    /**
     * The exact stop's own board. Unlike [departures] this does not search a radius again after
     * pairing, so a provider stop id/parent remains authoritative for the supplementary source.
     */
    suspend fun departuresForStop(stopId: String, stopName: String = "", limit: Int = 30): Board? {
        if (stopId.isBlank()) return null
        val r = Http.getOrNull("$base/api/v1/stoptimes?stopId=${urlEnc(stopId)}&n=${limit.coerceIn(1, 100)}", headers, client)
            ?: return null
        if (r.code != 200) return null
        val rows = parseStopTimes(r.body, stopName, stopId)
            .distinctBy { boardRowKey(it) }
            .sortedBy { it.time }
        return Board(stopName, rows, stopId)
    }

    /** One provider's own board: line + direction + time is a safe row identity. */
    private fun boardRowKey(d: Departure): String = "${d.line}|${d.headsign}|${d.time}"

    /** Stops in a viewport, with the provider stop/parent identity kept for a tap. */
    suspend fun stops(south: Double, west: Double, north: Double, east: Double, limit: Int = 250): List<TransitStopPlace>? {
        val r = Http.getOrNull("$base/api/v1/map/stops?min=${south.plain()},${west.plain()}&max=${north.plain()},${east.plain()}", headers, client) ?: return null
        if (r.code != 200) return null
        return parseStops(r.body).take(limit)
    }

    fun parseStops(data: ByteArray): List<TransitStopPlace> {
        val list = Json.parse(data).asMaps() ?: return emptyList()
        return list.mapNotNull { s ->
            val id = (s["stopId"] as? String) ?: return@mapNotNull null
            val lat = s["lat"].num() ?: return@mapNotNull null
            val lon = s["lon"].num() ?: return@mapNotNull null
            val name = s["name"] as? String ?: return@mapNotNull null
            TransitStopPlace(
                provider = TransitProvider.TRANSITOUS,
                id = id,
                parentId = (s["parentId"] as? String) ?: id,
                name = name,
                location = LatLng(lat, lon),
                modes = (s["modes"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                domain = s["vertexType"] as? String,
                code = (s["code"] as? String) ?: (s["stopCode"] as? String),
            )
        }
    }

    fun parseStopTimes(data: ByteArray, stopName: String = "", boardStopId: String? = null): List<Departure> {
        val list = Json.obj(data)?.get("stopTimes").asMaps() ?: return emptyList()
        return list.mapNotNull { st ->
            val place = st["place"].asMap() ?: emptyMap()
            val cancelled = st["tripCancelled"] == true || place["cancelled"] == true || st["cancelled"] == true
            if (cancelled) return@mapNotNull null
            val time = date(place["departure"]) ?: return@mapNotNull null
            val scheduled = date(place["scheduledDeparture"])
            var delay: Int? = null
            if (st["realTime"] == true && scheduled != null) delay = ((time - scheduled) / 60_000.0).roundToInt()
            val line = listOf(st["routeShortName"], st["displayName"], st["routeLongName"]).mapNotNull { (it as? String)?.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
            val end = st["tripTo"].asMap()?.get("name") as? String
            if (end != null && stopName.isNotEmpty() && end == stopName) return@mapNotNull null
            var headsign = st["headsign"] as? String ?: ""
            if (!end.isNullOrEmpty() && (headsign.isEmpty() || headsign == stopName)) headsign = end
            val tripId = st["tripId"] as? String
            Departure(
                line = line,
                mode = st["mode"] as? String ?: "",
                color = hex(st["routeColor"]),
                textColor = hex(st["routeTextColor"]),
                headsign = headsign,
                time = time,
                delayMinutes = delay,
                routeType = routeType(st),
                tripId = tripId,
                routeId = st["routeId"] as? String,
                directionId = st["directionId"]?.toString(),
                stopId = boardStopId ?: (place["parentId"] as? String) ?: (place["stopId"] as? String),
                scheduled = scheduled,
                realtime = st["realTime"] == true,
                cancelled = cancelled,
                platform = (place["platform"] as? String) ?: (place["stopCode"] as? String),
                serviceDate = (st["serviceDate"] as? String)
                    ?: (st["service_date"] as? String)
                    ?: serviceDateFromTripId(tripId),
            )
        }
    }

    /**
     * MOTIS stoptimes usually carry the service day only inside the trip id prefix
     * (`20261209_13:29_cz-DPMO_...`). Keep it so a board merge can require the same service day
     * instead of guessing from a midnight-crossing wall-clock time.
     */
    private fun serviceDateFromTripId(tripId: String?): String? {
        val prefix = tripId?.substringBefore('_') ?: return null
        if (prefix.length != 8 || prefix.any { it !in '0'..'9' }) return null
        return "${prefix.substring(0, 4)}-${prefix.substring(4, 6)}-${prefix.substring(6, 8)}"
    }

    /**
     * A stretch of a local transit line with its provider color. The experimental route feed
     * carries rail, tram and bus geometry where the provider has it; [vehicle] keeps that scope
     * explicit instead of presenting every mode as a metro line.
     */
    data class Line(
        val points: List<LatLng>,
        /** Provider colour when present; otherwise the light semantic fallback (see [colorIsFallback]). */
        val color: Long,
        val metro: Boolean,
        val names: List<String>,
        val vehicle: TransitLeg.Vehicle = if (metro) TransitLeg.Vehicle.TRAM else TransitLeg.Vehicle.TRAIN,
        /** True when [color] is Kite's mode fallback, not a provider colour, so dark can re-pick it. */
        val colorIsFallback: Boolean = false,
        /** Every provider mode on this shared geometry, including coach when it is really tagged so. */
        val modes: Set<TransitFilterMode> = emptySet(),
        /** ROUTED, TIMETABLE or NONE: decides whether sparse jumps are a shape or a connector. */
        val pathSource: String = "",
        /** Provider route instance used by route-details for exact line-owned stops. */
        val routeIdx: Long? = null,
        val routeId: String? = null,
        /** Every provider route id sharing this geometry (a shared corridor keeps each real id). */
        val routeIds: List<String> = emptyList(),
        /** Real provider destination names (longName/headsign) when present; never fabricated. */
        val destinations: List<String> = emptyList(),
        /** Stable provider/line/part identity, never the viewport index. */
        val key: String = "",
        /** Already split and simplified drawable parts; empty means derive them from [points]. */
        val parts: List<List<LatLng>> = emptyList(),
        /** Parsed once, not recomputed for every mode toggle or frame. */
        val shapeRevision: Long = Geo.revision(points),
        val reverseShapeRevision: Long = Geo.revision(points.asReversed()),
        val bounds: SignalBounds? = if (points.isEmpty()) null else SignalBounds(
            points.maxOf { it.lat }, points.maxOf { it.lng },
            points.minOf { it.lat }, points.minOf { it.lng },
        ),
        /** Provider-part keys/revisions prepared with [parts] off the rendering path. */
        val partKeys: List<String> = emptyList(),
        val partRevisions: List<Long> = emptyList(),
    )

    /** How the last [lines] request went, for the build's log. */
    @Volatile var linesNote = ""

    suspend fun lines(south: Double, west: Double, north: Double, east: Double, zoom: Int): List<Line>? {
        val started = nowMillis()
        val r = try { Http.get("$base/api/experimental/map/routes?min=${south.plain()},${west.plain()}&max=${north.plain()},${east.plain()}&zoom=$zoom", headers, client) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { linesNote = "${errName(e)}: ${e.message} after ${nowMillis() - started} ms"; return null }
        linesNote = "HTTP ${r.code}, ${r.body.size} bytes in ${nowMillis() - started} ms" +
            if (r.code != 200) ": " + r.text.take(120) else ""
        if (r.code != 200) return null
        // Decoding and splitting hundreds of polylines must not run inside a compose frame.
        return withContext(Dispatchers.Default) { parseLines(r.body) }
    }

    /** Provider route mode aliases, with GTFS route_type as the documented fallback. */
    private fun routeMode(r: Map<String, Any?>): String = (r["mode"] as? String).orEmpty()

    private fun routeFilterMode(r: Map<String, Any?>): TransitFilterMode? =
        TransitFilterMode.fromRaw(routeMode(r), routeType(r))

    private fun routeVehicle(r: Map<String, Any?>): TransitLeg.Vehicle =
        TransitLeg.Vehicle.of(routeMode(r), routeType(r))

    /** A shared polyline takes the most specific line's colour, not whichever bus came first. */
    private fun routePriority(r: Map<String, Any?>): Int = when (routeFilterMode(r)) {
        TransitFilterMode.METRO -> 0
        TransitFilterMode.TRAM, TransitFilterMode.TROLLEYBUS -> 1
        TransitFilterMode.TRAIN -> 2
        else -> 3
    }

    private data class CachedRouteStops(val atMillis: Long, val stops: List<TransitStopPlace>)
    private val routeStopCache = mutableMapOf<Long, CachedRouteStops>()

    /** Exact stop sequence of one experimental map route, used for line-owned stops. */
    suspend fun routeStops(routeIdx: Long): List<TransitStopPlace>? {
        val now = nowMillis()
        routeStopCache[routeIdx]?.let { if (now - it.atMillis in 0..600_000L) return it.stops }
        val r = Http.getOrNull("$base/api/experimental/map/route-details?routeIdx=$routeIdx", headers, client) ?: return null
        if (r.code != 200) return null
        val stops = parseRouteStops(r.body) ?: return null
        if (routeStopCache.size > 48) routeStopCache.clear()
        routeStopCache[routeIdx] = CachedRouteStops(now, stops)
        return stops
    }

    fun parseRouteStops(data: ByteArray): List<TransitStopPlace>? {
        val root = Json.obj(data) ?: return null
        val list = root["stops"].asMaps() ?: return null
        return TransitLayers.dedupeStops(list.mapNotNull { s ->
            val id = s["stopId"] as? String ?: return@mapNotNull null
            val lat = s["lat"].num() ?: return@mapNotNull null
            val lon = s["lon"].num() ?: return@mapNotNull null
            val name = s["name"] as? String ?: return@mapNotNull null
            TransitStopPlace(
                provider = TransitProvider.TRANSITOUS,
                id = id,
                parentId = (s["parentId"] as? String) ?: id,
                name = name,
                location = LatLng(lat, lon),
                modes = (s["modes"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                code = (s["code"] as? String) ?: (s["stopCode"] as? String),
            )
        })
    }

    fun parseLines(data: ByteArray): List<Line> {
        val root = Json.obj(data) ?: return emptyList()
        val routes = root["routes"].asMaps() ?: return emptyList()
        val polys = root["polylines"].asMaps() ?: return emptyList()
        val out = mutableListOf<Line>()
        for (p in polys) {
            val rs = (p["routeIndexes"].asList() ?: emptyList()).mapNotNull { it.int()?.let { i -> routes.getOrNull(i) } }
                .filter { routeFilterMode(it) != null }
                .sortedBy { routePriority(it) }
            if (rs.isEmpty()) continue
            val enc = p["polyline"].asMap() ?: continue
            val pts = enc["points"] as? String ?: continue
            val vehicle = rs.map { routeVehicle(it) }
                .firstOrNull { it != TransitLeg.Vehicle.OTHER } ?: continue
            val color = rs.firstNotNullOfOrNull { hex(it["transitRoutes"].asMaps()?.firstOrNull()?.get("color")) }
            val metro = rs.any { routeVehicle(it) in setOf(TransitLeg.Vehicle.METRO, TransitLeg.Vehicle.TRAM) }
            val names = rs.mapNotNull { it["transitRoutes"].asMaps()?.firstOrNull()?.get("shortName") as? String }
            val modes = rs.mapNotNull { routeFilterMode(it) }.toSet()
            // A shared segment is real geometry if any route has a routed path. A timetable-only
            // sibling must not erase a routed bus/tram shape; a shared bus must not hide a tram.
            val sources = rs.mapNotNull { (it["pathSource"] as? String)?.uppercase() }
            val pathSource = when {
                "ROUTED" in sources -> "ROUTED"
                "TIMETABLE" in sources -> "TIMETABLE"
                "NONE" in sources -> "NONE"
                else -> ""
            }
            val primary = rs.minByOrNull { routePriority(it) } ?: continue
            val routeIdx = primary["routeIdx"].long()
            val routeId = primary["transitRoutes"].asMaps()?.firstOrNull()?.get("id") as? String
            // A shared corridor is one drawn stroke but several real services: keep every route
            // id (in the same priority order as the modes) so labels/taps never claim only one.
            val routeIds = rs.flatMap { r ->
                r["transitRoutes"].asMaps().orEmpty().mapNotNull { it["id"] as? String }
            }.distinct()
            val destinations = rs.flatMap { r ->
                r["transitRoutes"].asMaps().orEmpty().mapNotNull { route ->
                    (route["longName"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: (route["headsign"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                }
            }.distinct()
            val precision = (enc["precision"].int() ?: 6).coerceIn(5, 7)
            val line = Geo.decodePolyline(pts, 10.0.pow(precision))
            if (line.size < 2) continue
            // A sparse long-distance rail segment can hide its own geometry; local lines stay legible.
            if (vehicle == TransitLeg.Vehicle.TRAIN && Geo.length(line) / (line.size - 1) > 700 &&
                pathSource != "ROUTED"
            ) continue
            val shapeRevision = Geo.revision(line)
            val bounds = SignalBounds(
                line.maxOf { it.lat }, line.maxOf { it.lng },
                line.minOf { it.lat }, line.minOf { it.lng },
            )
            // Single-service keys are unchanged; a shared corridor joins every real id so one
            // overlay/label can never masquerade as only the primary service.
            val idSegment = routeIds.joinToString("+")
                .ifEmpty { routeId ?: names.firstOrNull() ?: "route" }
            val key = "transitous:$idSegment:${routeIdx ?: 0}:$shapeRevision"
            val shape = Line(
                line, color ?: TransitStyle.fallbackColor(modes, vehicle), metro, names.distinct().sorted(), vehicle,
                colorIsFallback = color == null,
                modes = modes, pathSource = pathSource, routeIdx = routeIdx, routeId = routeId,
                routeIds = routeIds, destinations = destinations, key = key,
                shapeRevision = shapeRevision, reverseShapeRevision = Geo.revision(line.asReversed()), bounds = bounds,
            )
            // A provider line can survive with no drawable part (a huge timetable gap); both
            // renderers draw only valid parts and never connect them. Simplification, part
            // identity and revisions happen here on Dispatchers.Default, never in a map snapshot.
            val parts = TransitLayers.splitParts(shape).map { TransitLayers.simplifyPart(it) }
            val revisions = parts.map { Geo.revision(it) }
            val partKeys = parts.mapIndexed { i, _ -> "${shape.key}:part:$i:${revisions[i]}" }
            out.add(shape.copy(parts = parts, partKeys = partKeys, partRevisions = revisions))
        }
        return out
    }

    fun parse(data: ByteArray): List<TransitTrip> {
        val its = Json.obj(data)?.get("itineraries").asMaps() ?: return emptyList()
        val trips = its.mapNotNull { itinerary(it) }
        // H1: verified-identity dedupe (stop sequence/service/trip/boarding/times), so
        // different departures on one line survive and one run never shows twice.
        return TransitItineraryIdentity.dedupe(trips)
    }

    private fun itinerary(it: Map<String, Any?>): TransitTrip? {
        val rawLegs = it["legs"].asMaps() ?: return null
        val legs = rawLegs.map { leg(it) }
        if (legs.none { !it.isWalk }) return null
        val start = date(it["startTime"])
        val end = date(it["endTime"])
        val dur = it["duration"].num() ?: if (start != null && end != null) (end - start) / 1000.0 else 0.0
        val transfers = it["transfers"].int() ?: maxOf(0, legs.count { !it.isWalk } - 1)
        val serviceKey = legs.mapNotNull { leg -> leg.tripId }.distinct().joinToString("+")
        return TransitTrip(start, end, dur, transfers, legs, id = serviceKey.ifEmpty { newId() })
    }

    private fun leg(l: Map<String, Any?>): TransitLeg {
        val mode = l["mode"] as? String ?: ""
        val from = l["from"].asMap() ?: emptyMap()
        val to = l["to"].asMap() ?: emptyMap()
        // v1 names first; v6 (MOTIS v2.11.4 TripSegment) departure/arrival fallbacks.
        val start = date(l["startTime"]) ?: date(l["departure"]) ?: date(l["scheduledDeparture"])
        val end = date(l["endTime"]) ?: date(l["arrival"]) ?: date(l["scheduledArrival"])
        val dur = l["duration"].num() ?: if (start != null && end != null) (end - start) / 1000.0 else 0.0
        val out = TransitLeg(TransitLeg.Vehicle.of(mode) == TransitLeg.Vehicle.WALK, mode, fromName = from["name"] as? String ?: "",
            toName = to["name"] as? String ?: "", depart = start, arrive = end, durationSeconds = dur,
            distanceMeters = l["distance"].num() ?: 0.0, path = path(l))
        val stops = stopTimes(l, from, to)
        out.stopTimes = stops
        if (out.path.size < 2) {
            // No provider shape: use the real stop positions before the old straight A→B approximation.
            out.path = stops.mapNotNull { s -> s.lat?.let { lat -> s.lng?.let { lng -> LatLng(lat, lng) } } }
            out.shapeKind = if (out.path.size >= 3) "stops" else "straight"
            if (out.path.size < 2) {
                val a = point(from)
                val b = point(to)
                if (a != null && b != null) out.path = listOf(a, b)
            }
        } else {
            out.shapeKind = "provider"
        }
        if (out.distanceMeters == 0.0) out.distanceMeters = Geo.length(out.path)
        out.fromStopId = (from["stopId"] as? String)
        out.toStopId = (to["stopId"] as? String)
        out.fromPlatform = (from["platform"] as? String) ?: (from["stopCode"] as? String)
        out.toPlatform = (to["platform"] as? String) ?: (to["stopCode"] as? String)
        out.scheduledDepart = date(l["scheduledStartTime"]) ?: date(l["scheduledDeparture"]) ?: date(from["scheduledDeparture"])
        out.scheduledArrive = date(l["scheduledEndTime"]) ?: date(l["scheduledArrival"]) ?: date(to["scheduledArrival"])
        out.realtime = l["realTime"] == true
        out.cancelled = l["cancelled"] == true || l["tripCancelled"] == true
        if (out.isWalk) return out
        out.line = listOf(l["routeShortName"], l["displayName"], l["routeLongName"]).mapNotNull { (it as? String)?.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        out.routeType = routeType(l)
        out.color = hex(l["routeColor"])
        out.textColor = hex(l["routeTextColor"])
        out.headsign = (l["headsign"] as? String)?.ifEmpty { null }
        out.tripId = l["tripId"] as? String
        out.routeId = l["routeId"] as? String
        out.directionId = l["directionId"]?.toString()
        out.agencyName = l["agencyName"] as? String
        out.serviceName = l["tripShortName"] as? String
        out.stops = maxOf(1, (l["intermediateStops"].asList()?.size ?: 0) + 1)
        if (out.realtime && start != null) out.scheduledDepart?.let { out.delayMinutes = ((start - it) / 60_000.0).roundToInt() }
        return out
    }

    private fun stopTimes(l: Map<String, Any?>, from: Map<String, Any?>, to: Map<String, Any?>): List<TransitStop> {
        val out = mutableListOf<TransitStop>()
        stopTime(from, 0, departure = true)?.let { out.add(it) }
        l["intermediateStops"].asList()?.forEachIndexed { i, v ->
            v.asMap()?.let { stopTime(it, out.size, departure = false)?.let { s -> out.add(s) } }
        }
        stopTime(to, out.size, departure = false)?.let { out.add(it) }
        return out
    }

    private fun stopTime(o: Map<String, Any?>, sequence: Int, departure: Boolean): TransitStop? {
        val name = o["name"] as? String ?: return null
        val scheduled = if (departure) date(o["scheduledDeparture"]) ?: date(o["scheduledArrival"]) else date(o["scheduledArrival"]) ?: date(o["scheduledDeparture"])
        val realtime = if (departure) date(o["departure"]) ?: date(o["arrival"]) else date(o["arrival"]) ?: date(o["departure"])
        return TransitStop(
            id = (o["stopId"] as? String) ?: "fallback:$name:$sequence",
            name = name,
            lat = o["lat"].num(),
            lng = o["lon"].num(),
            scheduled = scheduled,
            realtime = realtime,
            platform = (o["platform"] as? String) ?: (o["stopCode"] as? String),
            cancelled = o["cancelled"] == true,
            sequence = sequence,
        )
    }

    private fun path(l: Map<String, Any?>): List<LatLng> {
        val g = l["legGeometry"].asMap() ?: return emptyList()
        val pts = g["points"] as? String ?: return emptyList()
        if (pts.isEmpty()) return emptyList()
        val p = (g["precision"].int() ?: 6).coerceIn(5, 7)
        return Geo.decodePolyline(pts, 10.0.pow(p)).filter { it.lat in -90.0..90.0 && it.lng in -180.0..180.0 }
    }

    private fun point(o: Map<String, Any?>): LatLng? {
        val lat = o["lat"].num() ?: return null
        val lon = o["lon"].num() ?: return null
        return LatLng(lat, lon)
    }

    fun hex(v: Any?): Long? {
        var s = (v as? String)?.trim() ?: return null
        if (s.isEmpty()) return null
        if (s.startsWith("#")) s = s.drop(1)
        return if (s.length == 6) s.toLongOrNull(16) else null
    }

    /** GTFS route_type can arrive flat or on a nested route object, depending on the provider version. */
    fun routeType(o: Map<String, Any?>): Int? =
        o["routeType"].int()
            ?: o["route_type"].int()
            ?: o["route"].asMap()?.get("routeType").int()
            ?: o["route"].asMap()?.get("route_type").int()

    fun date(v: Any?): Long? {
        val s = v as? String ?: return null
        if (s.isEmpty()) return null
        return try { Instant.parse(s).toEpochMilliseconds() } catch (e: Exception) { null }
    }
}
