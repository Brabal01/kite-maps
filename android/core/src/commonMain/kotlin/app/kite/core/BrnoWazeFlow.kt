package app.kite.core

import kotlin.math.abs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One measured flow source Kite may use for route painting. [coverage] is a deliberate provider
 * boundary, not the whole country: this feed only speaks for Brno.
 */
data class TrafficFlowSource(
    val id: String,
    val label: String,
    val region: String,
    val attribution: String,
    val license: String,
    val coverage: SignalBounds,
)

enum class TrafficFlowFetchState { NOT_COVERED, OK, EMPTY, FAILED }

data class TrafficFlowFetch(
    val source: TrafficFlowSource,
    val segments: List<TrafficFlowSegment> = emptyList(),
    val state: TrafficFlowFetchState = TrafficFlowFetchState.EMPTY,
    val error: String? = null,
)

/**
 * City of Brno / Waze for Cities public jam layer.
 *
 * Source: https://gis.brno.cz/ags1/rest/services/Hosted/WazeJams/FeatureServer/0
 * Item: https://www.arcgis.com/home/item.html?id=a20869c60f024dbbadf82a581617e898
 * License: CC BY; visible attribution to Waze and the City of Brno is required by the Czech
 * national catalogue. The layer documents jam level, delay, absolute observed speed, timestamps
 * and a directed GeoJSON line. Only the observed jam level is used as severity. The absolute
 * speed is never turned into a free-flow ratio.
 */
object BrnoWazeFlow {
    const val id = "brno-waze"
    const val label = "Brno Waze jams"
    const val region = "Brno, Czechia"
    const val attribution = "Waze + City of Brno · CC BY"
    const val license = "CC BY"

    /** Conservative municipal boundary; D35, Vienna and other regions are outside it. */
    val coverage = SignalBounds(north = 49.32, east = 16.75, south = 49.10, west = 16.35)

    val source = TrafficFlowSource(
        id = id,
        label = label,
        region = region,
        attribution = attribution,
        license = license,
        coverage = coverage,
    )

    /** Waze jam levels are 1 small, 2 moderate, 3 heavy, 4 standstill. Kite paints 1/2/3. */
    const val maxObservationAgeMs = 5 * 60_000L
    const val cacheMs = 60_000L
    const val failureCacheMs = 15_000L
    const val maxRows = 500

    private const val base = "https://gis.brno.cz/ags1/rest/services/Hosted/WazeJams/FeatureServer/0/query"
    private val client = Http.client(20)
    private val headers = mapOf("User-Agent" to "Kite-Maps-iOS (https://github.com/Brabal01/kite-maps)")
    private val gate = Mutex()

    private class Cached(val at: Long, val value: TrafficFlowFetch)

    private var cached: Cached? = null

    fun covers(routeLine: List<LatLng>): Boolean {
        if (routeLine.isEmpty()) return false
        val north = routeLine.maxOf { it.lat }
        val south = routeLine.minOf { it.lat }
        val east = routeLine.maxOf { it.lng }
        val west = routeLine.minOf { it.lng }
        return north >= coverage.south && south <= coverage.north &&
            east >= coverage.west && west <= coverage.east
    }

    fun queryUrl(now: Long = nowMillis()): String {
        val since = (now - maxObservationAgeMs).coerceAtLeast(0L)
        val where = urlEnc("pubMillis>=$since")
        val geometry = urlEnc(
            "${coverage.west},${coverage.south},${coverage.east},${coverage.north}",
        )
        return "$base?where=$where&geometry=$geometry&geometryType=esriGeometryEnvelope&inSR=4326" +
            "&spatialRel=esriSpatialRelIntersects&outFields=uuid,pubMillis,level,speedKMH,street,city,country" +
            "&returnGeometry=true&outSR=4326&f=json&resultRecordCount=$maxRows&orderByFields=pubMillis%20DESC"
    }

    /** NOT_COVERED is a deliberate, non-error outside-Brno state; FAILED is a provider/network error. */
    suspend fun fetch(routeLine: List<LatLng>, now: Long = nowMillis()): TrafficFlowFetch {
        if (!covers(routeLine)) return TrafficFlowFetch(source, state = TrafficFlowFetchState.NOT_COVERED)
        return gate.withLock {
            cached?.let { c ->
                val age = now - c.at
                val ttl = if (c.value.state == TrafficFlowFetchState.FAILED) failureCacheMs else cacheMs
                if (age in 0..ttl) return@withLock c.value
            }
            val answer = try {
                Http.getOrNull(queryUrl(now), headers, client)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val value = when {
                answer == null || answer.code != 200 -> TrafficFlowFetch(
                    source,
                    state = TrafficFlowFetchState.FAILED,
                    error = answer?.let { "HTTP ${it.code}" } ?: "network",
                )
                else -> {
                    // ArcGIS reports query/validation failures inside a 200 JSON body. That is not
                    // a valid empty coverage answer.
                    val arcGisError = errorPayload(answer.body)
                    if (arcGisError != null) {
                        TrafficFlowFetch(source, state = TrafficFlowFetchState.FAILED, error = arcGisError)
                    } else {
                        val segments = parse(answer.body)
                        TrafficFlowFetch(
                            source,
                            segments = segments,
                            state = if (segments.isEmpty()) TrafficFlowFetchState.EMPTY else TrafficFlowFetchState.OK,
                        )
                    }
                }
            }
            cached = Cached(now, value)
            value
        }
    }

    internal fun errorPayload(data: ByteArray): String? {
        val error = Json.obj(data)?.get("error").asMap() ?: return null
        val message = (error["message"] as? String).orEmpty()
        val details = error["details"].asList()?.joinToString("; ") { it.toString() }.orEmpty()
        return listOf(message, details).filter { it.isNotBlank() }.joinToString(": ").ifBlank { "ArcGIS error" }
    }

    /**
     * Each ESRI path is an independent jam geometry. They are never concatenated: a multi-part
     * feature that leaves a gap must not become a straight invented connector.
     */
    fun parse(data: ByteArray): List<TrafficFlowSegment> {
        val root = Json.obj(data) ?: return emptyList()
        val features = root["features"].asList() ?: return emptyList()
        val latest = LinkedHashMap<String, TrafficFlowSegment>()
        for (raw in features) {
            val f = raw.asMap() ?: continue
            val a = f["attributes"].asMap() ?: continue
            val uuid = (a["uuid"] as? String)?.takeIf { it.isNotBlank() } ?: continue
            val observedAt = a["pubMillis"].long() ?: continue
            if (observedAt <= 0L) continue
            val wazeLevel = a["level"].int() ?: continue
            val level = severity(wazeLevel) ?: continue
            val paths = f["geometry"].asMap()?.get("paths").asList() ?: continue
            val multiplePaths = paths.size > 1
            paths.forEachIndexed { pathIndex, rawPath ->
                val parts = splitPath(rawPath)
                val multipleParts = multiplePaths || parts.size > 1
                parts.forEachIndexed { partIndex, line ->
                    val segment = TrafficFlowSegment(
                        id = if (multipleParts) "$uuid:$pathIndex:$partIndex" else uuid,
                        line = line,
                        bearingDegrees = Geo.bearing(line.first(), line.last()),
                        level = level,
                        speedKmh = a["speedKMH"].num(),
                        observedAtMillis = observedAt,
                        // The feed documents no quality score. Unknown quality is explicit; the
                        // matcher still applies geometry, direction, freshness and coverage gates.
                        confidence = null,
                        street = a["street"] as? String,
                        region = (a["city"] as? String) ?: region,
                        country = a["country"] as? String,
                    )
                    val old = latest[segment.id]
                    if (old == null || segment.observedAtMillis >= old.observedAtMillis) {
                        latest[segment.id] = segment
                    }
                }
            }
        }
        return latest.values.toList()
    }

    /**
     * A malformed path is rejected. A bad point splits the path into independent valid pieces;
     * the missing stretch is never bridged with a straight line.
     */
    private fun splitPath(rawPath: Any?): List<List<LatLng>> {
        val points = rawPath.asList() ?: return emptyList()
        val out = mutableListOf<List<LatLng>>()
        var current = mutableListOf<LatLng>()
        fun flush() {
            if (current.size >= 2) out += current
            current = mutableListOf()
        }
        for (rawPoint in points) {
            val xy = rawPoint.asList()
            val lng = xy?.getOrNull(0).num()
            val lat = xy?.getOrNull(1).num()
            val valid = lng != null && lat != null &&
                lng.isFinite() && lat.isFinite() && abs(lat) <= 90.0 && abs(lng) <= 180.0
            if (!valid) {
                flush()
                continue
            }
            val point = LatLng(lat, lng)
            if (current.lastOrNull()?.distanceTo(point) ?: 1.0 < 0.1) continue
            current.add(point)
        }
        flush()
        return out
    }

    /**
     * Only the documented Brno/Waze 0–5 jam levels are accepted. 0 means no jam and produces no
     * paint; 1 slow, 2–3 heavy, 4 queue, 5 standstill (E1 tiers 1–4). Above 5 are rejected.
     */
    fun severity(wazeLevel: Int): Int? = when (wazeLevel) {
        0 -> null
        1 -> 1
        2, 3 -> 2
        4 -> 3
        5 -> 4
        else -> null
    }

    /** Tests only: a new route request must still be able to hit the live endpoint. */
    fun clearCacheForTests() {
        cached = null
    }
}
