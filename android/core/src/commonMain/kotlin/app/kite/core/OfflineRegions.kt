package app.kite.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong

/**
 * G6 provider-license honesty. ONLY OpenStreetMap road context (ODbL) and the user's
 * own saved route packs may be bulk-downloaded for offline use, and only inside the
 * strict bounded area cap. Apple Maps, Google Maps, Esri satellite imagery and Waze
 * feeds are NEVER bulk-downloaded — their tiles/feed require online access per the
 * providers' terms, and this app must never fake offline satellite/Apple tiles.
 */
enum class OfflineProvider(val key: String) {
    OPENSTREETMAP("osm"),
    SAVED_ROUTE_PACK("route_pack"),
    APPLE_MAPS("apple"),
    GOOGLE_MAPS("google"),
    ESRI_SATELLITE("esri"),
    WAZE("waze"),
}

object OfflineProviderPolicy {
    /** Strict licensed area cap: a region/bulk scrape larger than this is refused. */
    const val MAX_AREA_KM2 = 2500.0
    const val OSM_ATTRIBUTION = "OpenStreetMap contributors"

    fun isAllowed(provider: OfflineProvider): Boolean =
        provider == OfflineProvider.OPENSTREETMAP || provider == OfflineProvider.SAVED_ROUTE_PACK

    fun canBulkDownload(provider: OfflineProvider, areaKm2: Double): Boolean =
        isAllowed(provider) && areaKm2 <= MAX_AREA_KM2

    /** Honest localized refusal reason, or null when the download may proceed. */
    fun rejectionReason(provider: OfflineProvider, bounds: SignalBounds, czech: Boolean): String? {
        if (!isAllowed(provider)) {
            return if (czech) {
                "Poskytovatel ${provider.key} neumožňuje stahovat dlaždice offline. Offline fungují jen silnice a data OpenStreetMap a vaše uložené trasy."
            } else {
                "Provider ${provider.key} doesn't allow bulk tile downloads. Only OpenStreetMap road data and your saved routes work offline."
            }
        }
        val area = OfflineRegionEstimator.areaKm2(bounds)
        if (area > MAX_AREA_KM2) {
            return if (czech) {
                "Oblast má ${area.toLong()} km² — limit je ${MAX_AREA_KM2.toLong()} km². Přibližte mapu a zkuste menší oblast."
            } else {
                "That area is ${area.toLong()} km² — the limit is ${MAX_AREA_KM2.toLong()} km². Zoom in and try a smaller area."
            }
        }
        return null
    }
}

enum class OfflineRegionStatus { ESTIMATED, DOWNLOADING, READY, FAILED, CANCELLED }

/** One bounded licensed offline region (OSM road context for the saved bounds). */
data class OfflineRegion(
    val id: String,
    val name: String,
    val bounds: SignalBounds,
    val status: OfflineRegionStatus = OfflineRegionStatus.ESTIMATED,
    val progress: Float = 0f,
    val estimatedBytes: Long = 0L,
    val actualBytes: Long = 0L,
    val downloadedAtMillis: Long? = null,
    val licenseAttribution: String = OfflineProviderPolicy.OSM_ATTRIBUTION,
    val roadWayCount: Int = 0,
    val signalCount: Int = 0,
    val cameraCount: Int = 0,
    val errorMessage: String? = null,
) {
    /** Stale once the download is more than 30 days old. */
    fun isStale(nowMillis: Long): Boolean =
        downloadedAtMillis?.let { nowMillis - it > STALE_MS } ?: false

    fun encode(): Map<String, Any?> = mapOf(
        "id" to id, "name" to name,
        "north" to bounds.north, "east" to bounds.east, "south" to bounds.south, "west" to bounds.west,
        "status" to status.name, "progress" to progress.toDouble(),
        "estimatedBytes" to estimatedBytes, "actualBytes" to actualBytes,
        "downloadedAtMillis" to downloadedAtMillis,
        "licenseAttribution" to licenseAttribution,
        "roadWayCount" to roadWayCount, "signalCount" to signalCount, "cameraCount" to cameraCount,
        "errorMessage" to errorMessage,
    )

    companion object {
        const val STALE_MS = 30L * 24 * 60 * 60 * 1000

        fun decode(m: Map<String, Any?>): OfflineRegion? {
            val id = m["id"] as? String ?: return null
            val north = m["north"].num() ?: return null
            val east = m["east"].num() ?: return null
            val south = m["south"].num() ?: return null
            val west = m["west"].num() ?: return null
            return OfflineRegion(
                id = id,
                name = m["name"] as? String ?: "",
                bounds = SignalBounds(north, east, south, west),
                status = OfflineRegionStatus.entries.firstOrNull { it.name == m["status"] }
                    ?: OfflineRegionStatus.ESTIMATED,
                progress = (m["progress"].num()?.toFloat() ?: 0f).coerceIn(0f, 1f),
                estimatedBytes = m["estimatedBytes"].long() ?: 0L,
                actualBytes = m["actualBytes"].long() ?: 0L,
                downloadedAtMillis = m["downloadedAtMillis"].long(),
                licenseAttribution = m["licenseAttribution"] as? String ?: OfflineProviderPolicy.OSM_ATTRIBUTION,
                roadWayCount = m["roadWayCount"].int() ?: 0,
                signalCount = m["signalCount"].int() ?: 0,
                cameraCount = m["cameraCount"].int() ?: 0,
                errorMessage = m["errorMessage"] as? String,
            )
        }
    }
}

/** Deterministic area/size estimation for bounded offline regions. */
object OfflineRegionEstimator {
    /** ~45 KB of road/limit/signal/camera context per km², stored as compact JSON. */
    const val BYTES_PER_KM2 = 45_000.0

    data class Estimate(val areaKm2: Double, val estimatedBytes: Long, val withinCap: Boolean)

    fun areaKm2(bounds: SignalBounds): Double {
        val latKm = kotlin.math.abs(bounds.north - bounds.south) * 110.574
        var lngSpan = bounds.east - bounds.west
        if (lngSpan < 0.0) lngSpan += 360.0
        val centerLatRad = ((bounds.north + bounds.south) / 2.0) * PI / 180.0
        val lngKm = lngSpan * 111.320 * cos(centerLatRad)
        return latKm * lngKm
    }

    fun estimatedBytes(areaKm2: Double): Long = (areaKm2 * BYTES_PER_KM2).roundToLong()

    fun estimate(bounds: SignalBounds): Estimate {
        val area = areaKm2(bounds)
        return Estimate(area, estimatedBytes(area), area <= OfflineProviderPolicy.MAX_AREA_KM2)
    }

    /** Stored-payload size for a completed download (deterministic from record counts). */
    fun actualBytes(roadWayCount: Int, signalCount: Int, cameraCount: Int): Long =
        roadWayCount * 180L + signalCount * 160L + cameraCount * 140L

    const val MAX_CELLS = 16
    const val CELL_STEP_DEG = 0.25

    /**
     * Bounded download grid: ≤[MAX_CELLS] cells of at least [CELL_STEP_DEG]°, widening
     * step on large regions so a download never becomes hundreds of Overpass queries.
     * Antimeridian bounds wrap (a crossing cell has east < west, by design).
     */
    fun gridCells(bounds: SignalBounds): List<SignalBounds> {
        val latSpan = kotlin.math.abs(bounds.north - bounds.south)
        var lngSpan = bounds.east - bounds.west
        if (lngSpan < 0.0) lngSpan += 360.0
        if (latSpan <= 0.0 || lngSpan <= 0.0) return listOf(bounds)
        val step = maxOf(CELL_STEP_DEG, maxOf(latSpan, lngSpan) / 4.0)
        val out = mutableListOf<SignalBounds>()
        var south = bounds.south
        while (south < bounds.north && out.size < MAX_CELLS) {
            var west = bounds.west
            val eastLimit = bounds.west + lngSpan
            while (west < eastLimit && out.size < MAX_CELLS) {
                out += SignalBounds(
                    north = minOf(south + step, bounds.north),
                    east = normalizeLng(minOf(west + step, eastLimit)),
                    south = south,
                    west = normalizeLng(west),
                )
                west += step
            }
            south += step
        }
        return out.ifEmpty { listOf(bounds) }
    }

    private fun normalizeLng(lng: Double): Double {
        var value = lng % 360.0
        if (value > 180.0) value -= 360.0
        if (value < -180.0) value += 360.0
        return value
    }
}

/** Pure region-list state machine: create/update/remove/summarize, lifecycle-safe. */
object OfflineRegionStore {

    fun upsert(regions: List<OfflineRegion>, region: OfflineRegion): List<OfflineRegion> =
        if (regions.any { it.id == region.id }) {
            regions.map { if (it.id == region.id) region else it }
        } else {
            listOf(region) + regions
        }

    fun remove(regions: List<OfflineRegion>, id: String): List<OfflineRegion> =
        regions.filterNot { it.id == id }

    fun byId(regions: List<OfflineRegion>, id: String): OfflineRegion? =
        regions.firstOrNull { it.id == id }

    /** Storage reclaimed by deleting [ids] (their actual stored bytes leave with them). */
    fun reclaimedBytes(regions: List<OfflineRegion>, ids: Set<String>): Long =
        regions.filter { it.id in ids }.sumOf { it.actualBytes }

    fun totalActualBytes(regions: List<OfflineRegion>): Long = regions.sumOf { it.actualBytes }

    fun totalEstimatedBytes(regions: List<OfflineRegion>): Long = regions.sumOf { it.estimatedBytes }

    fun staleRegions(regions: List<OfflineRegion>, nowMillis: Long): List<OfflineRegion> =
        regions.filter { it.isStale(nowMillis) }

    /** Cancel rollback: partial progress/counts never survive as a corrupt READY entry. */
    fun cancelled(region: OfflineRegion): OfflineRegion = region.copy(
        status = OfflineRegionStatus.CANCELLED,
        progress = 0f,
        actualBytes = 0L,
        downloadedAtMillis = null,
        roadWayCount = 0,
        signalCount = 0,
        cameraCount = 0,
        errorMessage = null,
    )

    /**
     * Completion decision: a download where NO cell succeeded (offline/429/504 — the
     * fetchers return null instead of throwing) is FAILED, never READY with 0 bytes.
     */
    fun finishedDownload(
        region: OfflineRegion,
        succeededCells: Int,
        roadWayCount: Int,
        signalCount: Int,
        cameraCount: Int,
        nowMillis: Long,
        failureMessage: String,
    ): OfflineRegion =
        if (succeededCells <= 0) {
            failed(region, failureMessage)
        } else {
            region.copy(
                status = OfflineRegionStatus.READY,
                progress = 1f,
                actualBytes = OfflineRegionEstimator.actualBytes(roadWayCount, signalCount, cameraCount),
                downloadedAtMillis = nowMillis,
                roadWayCount = roadWayCount,
                signalCount = signalCount,
                cameraCount = cameraCount,
                errorMessage = null,
            )
        }

    fun failed(region: OfflineRegion, message: String): OfflineRegion = region.copy(
        status = OfflineRegionStatus.FAILED,
        progress = 0f,
        errorMessage = message,
    )

    /**
     * Cold-start recovery: a region persisted as DOWNLOADING has no live job after a
     * kill/crash, so it rolls back to CANCELLED instead of spinning forever.
     */
    fun recoverInterrupted(regions: List<OfflineRegion>): List<OfflineRegion> =
        regions.map { if (it.status == OfflineRegionStatus.DOWNLOADING) cancelled(it) else it }
}
