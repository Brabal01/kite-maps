package app.kite.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.concurrent.Volatile
import kotlin.math.floor

/**
 * Stage I (Checkpoint 1): the ONE shared fuel-price service behind every surface
 * (nearby search, map viewport, station detail, along-route). Provider choice follows
 * the searched geography only. Failures are isolated per provider/window: a missing
 * MapaPump key in Czechia never clears Austrian or Italian results. Concurrency is
 * bounded, results cache per (tile, provider, grade, TTL), HTTP 429 + Retry-After
 * backs a provider off, and stale route revisions are rejected instead of applied.
 */

enum class FuelProviderCallStatus { OK, REQUIRES_CREDENTIALS, FAILED, RATE_LIMITED }

data class FuelQueryResult(
    val quotes: List<FuelStationQuote>,
    val providerStatuses: Map<String, FuelProviderCallStatus>,
    val fetchedAtMillis: Long,
    val grade: FuelGrade?,
)

data class FuelRouteResult(
    val quotes: List<FuelStationQuote>,
    val providerStatuses: Map<String, FuelProviderCallStatus>,
    val fetchedAtMillis: Long,
    val grade: FuelGrade?,
    val routeRevision: Long,
    val staleGeneration: Boolean,
    val windowCount: Int,
)

data class FuelStationResult(
    val placeId: String,
    val matches: List<FuelStationMatcher.Match>,
    val providerStatuses: Map<String, FuelProviderCallStatus>,
    val fetchedAtMillis: Long,
) {
    val primary: FuelStationMatcher.Match? get() = matches.firstOrNull()
}

data class FuelRouteWindow(
    val index: Int,
    val center: LatLng,
    val bounds: FuelGeoBounds,
    val radiusMeters: Double,
    val alongStartMeters: Double,
    val points: List<LatLng>,
) {
    val crossesAntimeridian: Boolean get() = bounds.crossesAntimeridian
}

/**
 * Splits a remaining route polyline into overlapping geographic windows, honoring the
 * antimeridian (a window never straddles ±180°; the route is first cut there) and
 * repeated border crossings (windows simply follow the geometry). Windows overlap so
 * border stations are seen by both sides; earlier windows cover the road ahead first.
 */
object FuelRouteWindowPlanner {

    fun windows(
        polyline: List<LatLng>,
        windowMeters: Double = 30_000.0,
        overlapMeters: Double = 5_000.0,
    ): List<FuelRouteWindow> {
        if (polyline.isEmpty()) return emptyList()
        if (polyline.size == 1) {
            val p = polyline.single()
            return listOf(
                FuelRouteWindow(0, p, FuelGeoBounds.around(p, windowMeters / 2), windowMeters / 2, 0.0, polyline),
            )
        }
        val legs = splitAtAntimeridian(polyline)
        val out = mutableListOf<FuelRouteWindow>()
        var alongBase = 0.0
        for (leg in legs) {
            if (leg.size == 1) {
                val p = leg.single()
                out += FuelRouteWindow(
                    index = out.size,
                    center = p,
                    bounds = FuelGeoBounds.around(p, windowMeters / 2),
                    radiusMeters = windowMeters / 2,
                    alongStartMeters = alongBase,
                    points = leg,
                )
                continue
            }
            val cum = Geo.cumulative(leg)
            var start = 0
            while (start < leg.lastIndex) {
                var end = start + 1
                while (end < leg.lastIndex && cum[end] - cum[start] < windowMeters) end++
                val points = leg.subList(start, end + 1)
                val bounds = FuelGeoBounds.of(points)
                val center = bounds.center
                val radius = points.maxOfOrNull { center.distanceTo(it) } ?: 0.0
                out += FuelRouteWindow(
                    index = out.size,
                    center = center,
                    bounds = FuelGeoBounds.around(center, radius + 1_000.0),
                    radiusMeters = radius + 1_000.0,
                    alongStartMeters = alongBase + cum[start],
                    points = points,
                )
                if (end >= leg.lastIndex) break
                // Overlap: next window starts overlapMeters before this window's end.
                var next = start + 1
                while (next < end && cum[next] < cum[end] - overlapMeters) next++
                start = if (next > start) next else end
            }
            alongBase += cum[leg.lastIndex]
        }
        return out
    }

    /** Cuts the polyline wherever longitude jumps across the antimeridian (±180°). */
    fun splitAtAntimeridian(polyline: List<LatLng>): List<List<LatLng>> {
        if (polyline.size < 2) return listOf(polyline)
        val legs = mutableListOf<MutableList<LatLng>>()
        var current = mutableListOf(polyline.first())
        for (i in 1 until polyline.size) {
            val prev = polyline[i - 1]
            val cur = polyline[i]
            if (kotlin.math.abs(cur.lng - prev.lng) > 180.0) {
                legs += current
                current = mutableListOf(cur)
            } else {
                current += cur
            }
        }
        legs += current
        return legs.filter { it.isNotEmpty() }
    }
}

class FuelPriceService(
    private val registry: FuelProviderRegistry = FuelProviderRegistry.default,
    private val credentials: FuelCredentialProvider = NoFuelCredentials,
    private val now: () -> Long = { nowMillis() },
    private val maxConcurrent: Int = 3,
    /** Injectable fetch used by deterministic tests; production defaults to the real adapters. */
    private val fetcher: suspend (FuelProviderAdapter, FuelNearQuery) -> FuelFetchOutcome = { adapter, query ->
        adapter.fetch(query, credentials)
    },
    /** Trusted timestamped rates available for cross-currency ranking (Checkpoint 2 wires live sources). */
    val exchangeRates: List<FuelExchangeRate> = emptyList(),
) {
    private val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
    private val lock = KLock()
    private val cache = mutableMapOf<String, Pair<Long, List<FuelStationQuote>>>()
    private val backoffUntilMillis = mutableMapOf<String, Long>()

    @Volatile
    var activeRouteRevision: Long = Long.MIN_VALUE
        private set

    /** A reroute invalidates any along-route fetch still running for an older revision. */
    fun invalidateRoute(revision: Long) {
        activeRouteRevision = revision
    }

    suspend fun nearby(center: LatLng, radiusMeters: Double, grade: FuelGrade?, limit: Int = 25): FuelQueryResult {
        val bounds = FuelGeoBounds.around(center, radiusMeters)
        val providers = registry.providersForBounds(bounds)
        val query = FuelNearQuery(center, radiusMeters, grade, limit)
        val (quotes, statuses) = fetchProviders(providers, query) { q ->
            q.location.distanceTo(center) <= radiusMeters * 1.05 + 500.0
        }
        return FuelQueryResult(dedupeQuotes(quotes), statuses, now(), grade)
    }

    suspend fun viewport(bounds: FuelGeoBounds, grade: FuelGrade?, limit: Int = 50): FuelQueryResult {
        val center = bounds.center
        val corners = listOf(
            LatLng(bounds.minLat, bounds.minLng), LatLng(bounds.minLat, bounds.maxLng),
            LatLng(bounds.maxLat, bounds.minLng), LatLng(bounds.maxLat, bounds.maxLng),
        )
        val radius = corners.maxOfOrNull { center.distanceTo(it) } ?: 0.0
        val providers = registry.providersForBounds(bounds)
        val query = FuelNearQuery(center, radius, grade, limit)
        val (quotes, statuses) = fetchProviders(providers, query) { q ->
            q.location.distanceTo(center) <= radius * 1.05 + 500.0
        }
        return FuelQueryResult(dedupeQuotes(quotes), statuses, now(), grade)
    }

    /**
     * Quotes for one searched place (station detail / surfacing a discovered station).
     * Discovery always comes from ordinary place search; this only attaches verified
     * prices via [FuelStationMatcher]. No match means Price unavailable, never a guess.
     */
    suspend fun station(place: Place, grade: FuelGrade?): FuelStationResult {
        val radius = 1_500.0
        val providers = registry.providersForPoint(place.location)
        val query = FuelNearQuery(place.location, radius, grade, limit = 10)
        val (quotes, statuses) = fetchProviders(providers, query) { q ->
            q.location.distanceTo(place.location) <= radius * 1.05 + 500.0
        }
        val matches = FuelStationMatcher.candidates(place, dedupeQuotes(quotes))
        return FuelStationResult(place.id, matches, statuses, now())
    }

    /**
     * Along-route fuel: windows follow the remaining geometry across borders (and the
     * antimeridian), each fetched through its own region's providers with bounded
     * concurrency. One country's failure/429/missing key never clears another's quotes.
     * Results for a superseded [routeRevision] are discarded as stale.
     */
    suspend fun alongRoute(
        remainingPolyline: List<LatLng>,
        stops: List<Place> = emptyList(),
        grade: FuelGrade?,
        routeRevision: Long,
        corridorMeters: Double = 5_000.0,
        windowMeters: Double = 30_000.0,
        limitPerWindow: Int = 25,
    ): FuelRouteResult {
        activeRouteRevision = routeRevision
        val routeWindows = FuelRouteWindowPlanner.windows(remainingPolyline, windowMeters)
        val stopWindows = stops.mapIndexed { i, stop ->
            FuelRouteWindow(
                index = routeWindows.size + i,
                center = stop.location,
                bounds = FuelGeoBounds.around(stop.location, corridorMeters),
                radiusMeters = corridorMeters,
                alongStartMeters = 0.0,
                points = listOf(stop.location),
            )
        }
        val windows = routeWindows + stopWindows
        val cum = if (remainingPolyline.size >= 2) Geo.cumulative(remainingPolyline) else null

        val collected = mutableListOf<FuelStationQuote>()
        val aggregate = mutableMapOf<String, FuelProviderCallStatus>()
        for (window in windows) {
            if (activeRouteRevision != routeRevision) break
            val providers = registry.providersForBounds(window.bounds)
            val query = FuelNearQuery(window.center, window.radiusMeters.coerceAtLeast(1_000.0), grade, limitPerWindow)
            val (quotes, statuses) = fetchProviders(providers, query) { q ->
                q.location.distanceTo(window.center) <= window.radiusMeters * 1.05 + 500.0
            }
            collected += quotes
            for ((id, status) in statuses) {
                val prev = aggregate[id]
                aggregate[id] = when {
                    prev == FuelProviderCallStatus.OK || status == FuelProviderCallStatus.OK -> FuelProviderCallStatus.OK
                    prev == FuelProviderCallStatus.REQUIRES_CREDENTIALS || status == FuelProviderCallStatus.REQUIRES_CREDENTIALS ->
                        FuelProviderCallStatus.REQUIRES_CREDENTIALS
                    prev == FuelProviderCallStatus.RATE_LIMITED || status == FuelProviderCallStatus.RATE_LIMITED ->
                        FuelProviderCallStatus.RATE_LIMITED
                    else -> FuelProviderCallStatus.FAILED
                }
            }
        }

        if (activeRouteRevision != routeRevision) {
            return FuelRouteResult(emptyList(), aggregate, now(), grade, routeRevision, staleGeneration = true, windowCount = windows.size)
        }

        val corridorFiltered = if (cum != null) {
            collected.filter { q ->
                val projection = Geo.project(q.location, remainingPolyline, cum)
                projection.offset <= corridorMeters
            }
        } else {
            collected
        }
        val deduped = dedupeQuotes(corridorFiltered)
        val sorted = if (cum != null) {
            deduped.sortedBy { Geo.project(it.location, remainingPolyline, cum).along }
        } else {
            deduped
        }
        return FuelRouteResult(sorted, aggregate, now(), grade, routeRevision, staleGeneration = false, windowCount = windows.size)
    }

    /** Cheapest-first ranking for a grade in a target currency (see [FuelPriceComparison]). */
    fun rank(quotes: List<FuelStationQuote>, grade: FuelGrade, targetCurrency: String): List<FuelRankedQuote> =
        FuelPriceComparison.rank(
            quotes = quotes,
            grade = grade,
            targetCurrency = targetCurrency,
            rates = exchangeRates,
            nowMillis = now(),
            ttlForProvider = { registry.descriptor(it)?.ttlMillis ?: 24L * 3600 * 1000 },
        )

    private fun dedupeQuotes(quotes: List<FuelStationQuote>): List<FuelStationQuote> {
        val best = LinkedHashMap<String, FuelStationQuote>()
        for (q in quotes) {
            val prev = best[q.identityKey]
            if (prev == null || q.fetchedAtMillis > prev.fetchedAtMillis ||
                (q.fetchedAtMillis == prev.fetchedAtMillis && q.prices.size > prev.prices.size)
            ) {
                best[q.identityKey] = q
            }
        }
        return best.values.toList()
    }

    private fun tileKey(providerId: String, query: FuelNearQuery): String {
        // MapaPump free tier is 100 calls/month: one 0.15° (~15 km) tile with limit=20
        // serves a whole town/stretch, instead of refetching per small viewport tile.
        val tileDeg = if (providerId == "cz-mapapump") 0.15 else 0.05
        val tileLat = floor(query.center.lat / tileDeg).toInt()
        val tileLng = floor(query.center.lng / tileDeg).toInt()
        return "$providerId|$tileLat|$tileLng|${query.grade?.name ?: "ALL"}"
    }

    private suspend fun fetchProviders(
        providers: List<FuelProviderDescriptor>,
        query: FuelNearQuery,
        accept: (FuelStationQuote) -> Boolean,
    ): Pair<List<FuelStationQuote>, Map<String, FuelProviderCallStatus>> = coroutineScope {
        val deferred = providers.map { descriptor ->
            async {
                val adapter = FuelAdapters.adapter(descriptor.id)
                if (adapter == null) {
                    descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.FAILED)
                } else {
                    fetchOne(descriptor, adapter, query, accept)
                }
            }
        }
        val results = deferred.awaitAll()
        val quotes = results.flatMap { it.second.first }
        val statuses = results.associate { it.first to it.second.second }
        quotes to statuses
    }

    private suspend fun fetchOne(
        descriptor: FuelProviderDescriptor,
        adapter: FuelProviderAdapter,
        query: FuelNearQuery,
        accept: (FuelStationQuote) -> Boolean,
    ): Pair<String, Pair<List<FuelStationQuote>, FuelProviderCallStatus>> {
        val at = now()
        // Missing credential: clean REQUIRES_CREDENTIALS, stations stay search-visible.
        if (descriptor.requiresKey && credentials.credentialFor(descriptor.id).isNullOrBlank()) {
            return descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.REQUIRES_CREDENTIALS)
        }
        // Per-provider Retry-After backoff.
        val backedOff = lock.locked { backoffUntilMillis[descriptor.id] }
        if (backedOff != null && at < backedOff) {
            return descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.RATE_LIMITED)
        }
        // Tile cache (tile, provider, grade, TTL).
        val key = tileKey(descriptor.id, query)
        val cached = lock.locked { cache[key] }
        if (cached != null && at - cached.first in 0..<descriptor.ttlMillis) {
            return descriptor.id to (cached.second.filter(accept) to FuelProviderCallStatus.OK)
        }
        // Quota economy for MapaPump's free tier (see tileKey): one wide, full call (<=20 km,
        // limit 20) covers the tile; callers' narrower radii still filter locally on return.
        val effectiveQuery = if (descriptor.id == "cz-mapapump") {
            query.copy(radiusMeters = query.radiusMeters.coerceAtLeast(5_000.0).coerceAtMost(20_000.0), limit = 20)
        } else {
            query
        }
        val outcome = semaphore.withPermit {
            try {
                fetcher(adapter, effectiveQuery)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FuelFetchOutcome.Failed(descriptor.id, message = e.message)
            }
        }
        return when (outcome) {
            is FuelFetchOutcome.Success -> {
                val accepted = outcome.quotes.filter(accept)
                lock.locked { cache[key] = now() to outcome.quotes }
                descriptor.id to (accepted to FuelProviderCallStatus.OK)
            }
            is FuelFetchOutcome.RequiresCredentials ->
                descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.REQUIRES_CREDENTIALS)
            is FuelFetchOutcome.Failed -> {
                if (outcome.httpCode == 429) {
                    val until = now() + (outcome.retryAfterMillis ?: 60_000L)
                    lock.locked { backoffUntilMillis[descriptor.id] = until }
                    descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.RATE_LIMITED)
                } else {
                    descriptor.id to (emptyList<FuelStationQuote>() to FuelProviderCallStatus.FAILED)
                }
            }
        }
    }
}
