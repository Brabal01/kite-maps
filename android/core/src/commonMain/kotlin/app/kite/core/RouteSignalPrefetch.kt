package app.kite.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Exact-route signal evidence fetched as soon as a route is selected in planning.
 *
 * Stage C: verified traffic lights from this evidence are shown in planning (both
 * renderers, via `Signals.planningLights`); STOP signs and crossings stay
 * guidance-only. The same generation-scoped evidence is shared into Start/reroute
 * via the window callback, so guidance does not open empty while the full road
 * query waits for speed-limit matching. Only the newest route identity is kept; a
 * replacement invalidates it, and browse/search never warms this with viewport
 * objects. [warm]'s `onReady` fires on the caller's scope when each stretch of this
 * route's evidence lands, so planning can repaint the lights without waiting for
 * another pan, and again when the far windows land.
 *
 * Ownership (C follow-up): renderers must only ever call [peek] — a pure read that
 * never mutates, cancels, or invalidates, even on a key mismatch (a renderer racing
 * a route switch must not kill the owner's in-flight exact-route work). [take] and
 * [await] remain the Navigator owner's explicit invalidation points.
 *
 * Stage A field pass: the fetch is the bounded near-first window query
 * ([Overpass.signalsAlongRoute]) instead of one route-wide question that could time
 * out as a whole, and a source failure falls back to already-cached usable evidence
 * for this exact route (same direction/topology checks, from [RoadCache]) instead of
 * leaving planning empty forever. [status] keeps the three honest endings apart for
 * diagnostics: answered ([Status.READY] / [Status.NO_EVIDENCE]), served from cache
 * ([Status.READY_FROM_CACHE]), or no window answered and nothing cached
 * ([Status.FAILED]). No coordinates appear in any of it.
 *
 * Walk the selected route once, near first. Publish each window immediately,
 * retain bounded requests and retry gaps on progress. A new selection cancels
 * the old generation, even when it returns to the same route id.
 */
object RouteSignalPrefetch {

    enum class Status { IDLE, LOADING, READY, PARTIAL, READY_FROM_CACHE, NO_EVIDENCE, FAILED }

    /** One batch's ending: merged evidence, batch completeness, and coverage reached. */
    data class DetailedResult(
        val signals: List<RoadSignal>,
        val complete: Boolean,
        val exhausted: Boolean = complete,
        val coveredUntilMeters: Double = -1.0,
        val totalMeters: Double = 0.0,
    )

    private const val RETRY_BACKOFF_METERS = 500.0

    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null
    private var plannedWindows: List<Pair<Double, List<LatLng>>>? = null
    private val answered = mutableSetOf<Double>()
    private var readyCallback: (() -> Unit)? = null
    private var coveredUntil = -1.0
    private var totalMeters = 0.0
    /** True only once every planned window has answered (or cache covers the full route). */
    private var exhausted = false
    private var retryAfterMeters = 0.0
    private var retryAfterAtMs: Long = 0L
    private var retryAttempt: Int = 0
    private var retryJob: Job? = null
    /** Test seam: production uses the 15s/30s/60s ladder unchanged. */
    internal var retryDelayProvider: (Int) -> Long = { retryDelayMs(it) }
    private var ownerScope: CoroutineScope? = null
    private var pendingViewport: SignalBounds? = null
    private val cacheLock = KLock()
    private val recentEvidence = LinkedHashMap<String, List<RoadSignal>>()

    /** I3: bounded LRU of recently prefetched route evidence (oldest evicted first). */
    fun cacheEvidence(routeId: String, signals: List<RoadSignal>) {
        if (routeId.isBlank()) return
        cacheLock.locked {
            recentEvidence.remove(routeId)
            recentEvidence[routeId] = signals
            CacheLimits.trimOldest(recentEvidence, CacheLimits.MAX_CACHED_ROUTES)
        }
    }

    private fun takeEvidence(routeId: String): List<RoadSignal>? {
        val hit = cacheLock.locked { recentEvidence.remove(routeId) } ?: return null
        // Promote the hit to MRU before returning it.
        cacheLock.locked { recentEvidence[routeId] = hit }
        return hit
    }

    fun clearEvidenceCache() = cacheLock.locked { recentEvidence.clear() }

    fun cachedRouteCount(): Int = cacheLock.locked { recentEvidence.size }
    fun isCached(routeId: String): Boolean = cacheLock.locked { routeId in recentEvidence }

    /** When the newest signal evidence actually landed (epoch ms), null before any. */
    var lastUpdatedAtMs: Long? = null
        private set

    /** Bounded exponential retry delay: 15s, 30s, then 60s capped. */
    fun retryDelayMs(attempt: Int): Long = when {
        attempt <= 1 -> 15_000L
        attempt == 2 -> 30_000L
        else -> 60_000L
    }

    /**
     * E4 window prioritization (pure): unanswered windows inside the visible viewport
     * first (panning kilometres ahead stays instant), then near-term windows ahead of
     * [nearMeters], then the rest in plan order. Answered windows never reappear.
     */
    fun prioritizeWindows(
        windows: List<Pair<Double, List<LatLng>>>,
        answered: Set<Double>,
        nearMeters: Double,
        viewport: SignalBounds?,
    ): List<Pair<Double, List<LatLng>>> {
        val outstanding = windows.filterNot { it.first in answered }
        val visible = outstanding.filter { w -> viewport != null && w.second.any { viewport.contains(it) } }
        val visibleStarts = visible.mapTo(mutableSetOf()) { it.first }
        val near = outstanding.filter {
            it.first !in visibleStarts && it.first >= nearMeters - 1.0 && it.first <= nearMeters + NEAR_WINDOW_METERS
        }
        val nearStarts = near.mapTo(mutableSetOf()) { it.first }
        val rest = outstanding.filter { it.first !in visibleStarts && it.first !in nearStarts }
        return visible + near + rest
    }

    /** E4: the renderer reports the currently visible map bounds (pan-ahead priority). */
    fun prioritizeViewport(bounds: SignalBounds?) {
        pendingViewport = bounds
    }

    /**
     * E4 pan-ahead wake: store the bounds AND start fetching when visible windows are
     * still unanswered and no batch is running (paused/partial/backed-off states included,
     * subject to the timed backoff). Not started yet for this route -> [warm].
     */
    fun prioritizeViewport(scope: CoroutineScope, route: Route, bounds: SignalBounds?) {
        pendingViewport = bounds
        ownerScope = scope
        if (key != route.id) {
            warm(scope, route)
            return
        }
        if (bounds == null || job != null) return
        val plan = plannedWindows ?: run {
            warm(scope, route)
            return
        }
        val hasUnansweredVisible = plan.any { w -> w.first !in answered && w.second.any { bounds.contains(it) } }
        if (!hasUnansweredVisible) return
        if (retryAttempt > 0 && nowMillis() < retryAfterAtMs) return
        retryJob?.cancel()
        retryJob = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runBatches(route)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key == route.id && coveredUntil < 0.0) publishCacheOrFailure(route)
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
        job?.start()
    }

    var status: Status = Status.IDLE
        private set

    private fun statusText(): String = when (status) {
        Status.IDLE, Status.LOADING -> status.name.lowercase()
        Status.READY -> "ready(${ready.size})"
        Status.PARTIAL -> "partial(${ready.size})"
        Status.READY_FROM_CACHE -> "cache(${ready.size})"
        Status.NO_EVIDENCE -> "no-evidence"
        Status.FAILED -> "failed"
    }

    private const val NEAR_WINDOW_METERS = 5_000.0

    /** Concise, coordinate-free diagnostics for the renderer signal logs. */
    fun diagnostics(): String =
        "prefetch=${statusText()} covered=${coveredUntil.toInt().coerceAtLeast(0)}/${totalMeters.toInt()}"

    /** Test seam: the production fetch is the bounded exact-route window query. */
    internal var fetcher: suspend (Route) -> List<RoadSignal>? = { route ->
        Overpass.alongRoute(route.polyline, speed = false, plate = false, limits = false)?.signals
    }

    private val productionFetcher = fetcher

    /**
     * Production seam: one bounded batch of near-first windows from [fromMeters],
     * publishing each window as it lands. Null means no window answered (source
     * failure); a result with `complete=false` answered only part of its batch.
     */
    internal var detailedFetcher: suspend (Route, Double, suspend (List<RoadSignal>) -> Unit) -> DetailedResult? =
        { route, fromMeters, onWindow ->
            // Slice the route once off the UI thread, not once per batch. A failed
            // window cannot block the rest of the country. After the first pass,
            // retry only the holes, and retain the progress backoff on outages.
            val plan = plannedWindows ?: withContext(Dispatchers.Default) {
                Overpass.signalWindows(route.polyline)
            }.also { plannedWindows = it }
            val outstanding = plan.filterNot { it.first in answered }
            // E4: viewport windows first (pan-ahead), then near-term from the frontier,
            // then the rest — bounded to one batch, answered windows never refetched.
            val batch = prioritizeWindows(outstanding, answered, nearMeters = fromMeters,
                viewport = pendingViewport).take(Overpass.SIGNAL_BATCH_WINDOWS)
            val response = Overpass.signalsAlongRoute(route.polyline, onWindow, fromMeters = fromMeters,
                planned = batch, onAnswered = { answered.add(it) })
            if (response == null) null else {
                val remaining = outstanding.filterNot { it.first in answered }
                DetailedResult(
                    response.signals, complete = batch.all { it.first in answered },
                    exhausted = remaining.isEmpty(),
                    // Contiguous coverage ends at the first still-open hole, wherever the
                    // prioritized batches have already reached beyond it.
                    coveredUntilMeters = remaining.minOfOrNull { it.first } ?: response.totalMeters,
                    totalMeters = response.totalMeters,
                )
            }
        }

    /** Cached usable evidence for this exact route, already direction/topology checked when stored. */
    internal var cacheFallback: (Route) -> List<RoadSignal> = { route ->
        RoadCache.shared.along(route.polyline).signals
    }

    fun warm(scope: CoroutineScope, route: Route, onReady: (() -> Unit)? = null) {
        ownerScope = scope
        if (key == route.id && job != null) {
            // Keep the newest repaint request and let the running batches honour it.
            // A caller that passes no callback must not clobber one already registered
            // (Navigator's merge callback was being replaced by a default no-op while
            // standing at Start, delaying every window publish to batch end).
            if (onReady != null) readyCallback = onReady
            return
        }
        if (key == route.id && loaded) {
            // Evidence is already here: hand it to the (possibly new) consumer now
            // instead of dropping the registration until the next progress tick.
            onReady?.invoke()
            return
        }
        // I3: switching back to a recently prefetched route reuses bounded LRU evidence instead
        // of hitting Overpass again. The hit is promoted to most-recently-used.
        val cached = takeEvidence(route.id)
        if (cached != null) {
            if (key != route.id) {
                job?.cancel(); job = null
                retryJob?.cancel(); retryJob = null
                readyCallback = null
                if (key != null && loaded) cacheEvidence(key!!, ready)
            }
            key = route.id
            loaded = true
            ready = cached
            totalMeters = if (route.polyline.size >= 2) Geo.length(route.polyline) else 0.0
            coveredUntil = totalMeters
            exhausted = true
            plannedWindows = null
            answered.clear()
            retryAfterMeters = 0.0
            retryAfterAtMs = 0L
            retryAttempt = 0
            pendingViewport = null
            status = Status.READY_FROM_CACHE
            lastUpdatedAtMs = nowMillis()
            readyCallback = onReady
            onReady?.invoke()
            return
        }
        if (key != route.id) readyCallback = null
        // I3: moving to another route keeps the old evidence only in the bounded LRU.
        if (key != null && loaded) cacheEvidence(key!!, ready)
        key = route.id
        loaded = false
        ready = emptyList()
        coveredUntil = -1.0
        exhausted = false
        plannedWindows = null
        answered.clear()
        retryAfterMeters = 0.0
        retryAfterAtMs = 0L
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        pendingViewport = null
        lastUpdatedAtMs = null
        totalMeters = if (route.polyline.size >= 2) Geo.length(route.polyline) else 0.0
        status = Status.LOADING
        if (onReady != null) readyCallback = onReady
        job?.cancel()
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (fetcher === productionFetcher) {
                    runBatches(route)
                } else {
                    val found = fetcher(route)
                    coroutineContext.ensureActive()
                    if (key == route.id && found != null) {
                        ready = found
                        loaded = true
                        coveredUntil = totalMeters
                        exhausted = true
                        status = Status.READY
                        readyCallback?.invoke()
                    } else if (key == route.id) {
                        publishCacheOrFailure(route)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key == route.id && coveredUntil < 0.0) publishCacheOrFailure(route)
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
        job?.start()
    }

    /** Subscribe to the running generation, or resume a failed stretch after backoff. */
    fun extend(scope: CoroutineScope, route: Route, nearMeters: Double, onReady: (() -> Unit)? = null) {
        ownerScope = scope
        if (key != route.id || job != null) {
            warm(scope, route, onReady)
            return
        }
        if (totalMeters > 0.0 && coveredUntil >= totalMeters - 1.0) {
            onReady?.invoke()
            return
        }
        // E4 backoff gate: retry when progress passes the meter backoff OR the timed
        // backoff expires — whichever comes first. Standing still retries by time alone;
        // moving retries by progress (existing contract), never hammering the source.
        val progressDue = nearMeters >= retryAfterMeters
        val timeDue = retryAttempt == 0 || nowMillis() >= retryAfterAtMs
        if (!progressDue && !timeDue) {
            onReady?.invoke()
            return
        }
        retryJob?.cancel()
        retryJob = null
        if (onReady != null) readyCallback = onReady
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runBatches(route)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key == route.id && coveredUntil < 0.0) publishCacheOrFailure(route)
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
        job?.start()
    }

    /**
     * E4 timed retry: after [retryDelayMs] (15s -> 30s -> 60s capped) re-enter the batch
     * loop if this route is still current and no slice is already running. This is what
     * lets a standing-still planner/Start recover from a transient failure; progress-based
     * retries through [extend] remain the fast path while moving. Cancelled with the route.
     */
    private fun scheduleTimedRetry(route: Route) {
        val scope = ownerScope ?: return
        retryAttempt++
        val delayMs = retryDelayProvider(retryAttempt)
        retryAfterAtMs = nowMillis() + delayMs
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            if (key == route.id && job == null && !exhausted &&
                (coveredUntil < totalMeters - 1.0 || totalMeters <= 0.0 ||
                    status == Status.FAILED || status == Status.PARTIAL || status == Status.READY_FROM_CACHE)
            ) {
                job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        runBatches(route)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (key == route.id && coveredUntil < 0.0) publishCacheOrFailure(route)
                    } finally {
                        if (job === coroutineContext[Job]) job = null
                    }
                }
                job?.start()
            }
        }
    }

    private suspend fun runBatches(route: Route) {
        while (key == route.id) {
            val from = if (coveredUntil < 0.0) 0.0 else coveredUntil
            if (totalMeters > 0.0 && from >= totalMeters - 1.0) break
            val answeredBefore = answered.size
            val result = try {
                detailedFetcher(route, from) { piece ->
                    coroutineContext.ensureActive()
                    publishPiece(route.id, piece)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            coroutineContext.ensureActive()
            if (key != route.id) return
            if (result == null) {
                exhausted = false
                if (coveredUntil < 0.0) publishCacheOrFailure(route)
                retryAfterMeters = coveredUntil.coerceAtLeast(0.0) + RETRY_BACKOFF_METERS
                scheduleTimedRetry(route)
                break
            }
            if (result.coveredUntilMeters >= 0.0) {
                coveredUntil = result.coveredUntilMeters
            }
            if (result.totalMeters > 0.0) totalMeters = result.totalMeters
            if (result.signals.isNotEmpty()) {
                ready = Signals.mergeSignals(ready, result.signals)
                loaded = true
                lastUpdatedAtMs = nowMillis()
                status = Status.READY
                readyCallback?.invoke()
            } else if (result.complete && result.exhausted && ready.isEmpty()) {
                // Answered-empty is evidence only once every window has answered.
                loaded = true
                status = Status.NO_EVIDENCE
            }
            exhausted = result.exhausted || (totalMeters > 0.0 && coveredUntil >= totalMeters - 1.0)
            if (result.exhausted) {
                if (loaded && ready.isEmpty()) status = Status.NO_EVIDENCE
                break
            }
            if (!result.complete) {
                exhausted = false
                // E4 partial batch: evidence may exist but windows are missing — that is
                // PARTIAL, never collapsed into NO_EVIDENCE. Keep usable evidence, merge
                // cached evidence once, arm both backoffs, and stop hammering this stretch.
                if (ready.isNotEmpty()) {
                    status = Status.PARTIAL
                } else {
                    val cached = cacheFallback(route)
                    if (cached.isNotEmpty()) {
                        ready = cached
                        loaded = true
                        lastUpdatedAtMs = nowMillis()
                        status = Status.READY_FROM_CACHE
                        readyCallback?.invoke()
                    } else {
                        status = Status.PARTIAL
                    }
                }
                retryAfterMeters = coveredUntil.coerceAtLeast(0.0) + RETRY_BACKOFF_METERS
                scheduleTimedRetry(route)
                break
            }
            // A complete batch that actually answered windows re-arms the retry ladder.
            if (answered.size > answeredBefore) {
                retryAttempt = 0
                retryAfterAtMs = 0L
            }
            // Never spin on a non-advancing answer (no new windows, no new coverage).
            if (coveredUntil <= from && answered.size == answeredBefore) {
                exhausted = totalMeters > 0.0 && coveredUntil >= totalMeters - 1.0
                break
            }
        }
    }

    private fun publishPiece(routeId: String, piece: List<RoadSignal>) {
        if (key == routeId && piece.isNotEmpty()) {
            ready = Signals.mergeSignals(ready, piece)
            loaded = true
            lastUpdatedAtMs = nowMillis()
            status = Status.READY
            readyCallback?.invoke()
        }
    }

    /**
     * The source did not (fully) answer: keep whichever cached exact-route evidence is
     * still usable, labelled as cache, rather than inventing or dropping it silently.
     * With nothing cached the failure stays distinguishable ([Status.FAILED]) and
     * retryable by [warm] (loaded stays false, so the next warm re-asks).
     */
    private fun publishCacheOrFailure(route: Route) {
        val cached = cacheFallback(route)
        if (cached.isNotEmpty()) {
            ready = Signals.mergeSignals(ready, cached)
            loaded = true
            lastUpdatedAtMs = nowMillis()
            status = Status.READY_FROM_CACHE
            readyCallback?.invoke()
            return
        }
        status = Status.FAILED
    }

    /**
     * Read-only view for renderers: ready evidence for [routeId], else null.
     * Never mutates state, never cancels the in-flight job, on any key.
     */
    fun peek(routeId: String): List<RoadSignal>? =
        if (key == routeId && loaded) ready
        else cacheLock.locked { recentEvidence[routeId] }

    /** Owner read (Navigator): a mismatched key explicitly invalidates the old work. */
    fun take(routeId: String): List<RoadSignal>? {
        if (key != routeId) {
            invalidate()
            return null
        }
        return if (loaded) ready else null
    }

    /** Waits for an in-flight exact-route prefetch, so Start reuses it instead of asking twice. */
    suspend fun await(routeId: String): List<RoadSignal>? {
        if (key != routeId) {
            invalidate()
            return null
        }
        job?.join()
        return if (key == routeId && loaded) ready else null
    }

    fun invalidate() {
        key = null
        loaded = false
        ready = emptyList()
        status = Status.IDLE
        coveredUntil = -1.0
        exhausted = false
        plannedWindows = null
        answered.clear()
        totalMeters = 0.0
        retryAfterMeters = 0.0
        retryAfterAtMs = 0L
        retryAttempt = 0
        pendingViewport = null
        lastUpdatedAtMs = null
        readyCallback = null
        retryJob?.cancel()
        retryJob = null
        job?.cancel()
        job = null
    }
}
