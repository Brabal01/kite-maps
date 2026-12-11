package app.kite.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Exact-route signal evidence fetched as soon as a route is selected in planning.
 *
 * Stage C: verified traffic lights from this evidence are shown in planning (both
 * renderers, via `Signals.planningLights`); STOP signs and crossings stay
 * guidance-only. The same generation-scoped evidence is shared into Start/reroute
 * (`take`/`await` in Navigator), so guidance does not open empty while the full road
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
 * Stage A follow-up: one generation asks only a bounded batch of windows. Short
 * routes (≤20 km) are fetched whole at planning; longer routes fetch the first
 * ~8 km, then [extend] rolls coverage forward as guidance progress advances
 * (horizon ≈ progress + 8 km), coalescing into the single in-flight job instead of
 * launching per-tick or per-reroute duplicates. Coverage is monotonic per
 * generation: a window is asked once, partial/failed batches stop at the first
 * uncovered window and retry only after progress moves past a small backoff.
 * Partial answers (including HTTP-200 remark bodies) never count as complete.
 */
object RouteSignalPrefetch {

    enum class Status { IDLE, LOADING, READY, READY_FROM_CACHE, NO_EVIDENCE, FAILED }

    /** One batch's ending: merged evidence, batch completeness, and coverage reached. */
    data class DetailedResult(
        val signals: List<RoadSignal>,
        val complete: Boolean,
        val exhausted: Boolean = complete,
        val coveredUntilMeters: Double = -1.0,
        val totalMeters: Double = 0.0,
    )

    private const val INITIAL_COVERAGE_METERS = 8_000.0
    private const val WHOLE_ROUTE_COVERAGE_METERS = 20_000.0
    private const val LOOKAHEAD_METERS = 8_000.0
    private const val RETRY_BACKOFF_METERS = 500.0

    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null
    private var readyCallback: (() -> Unit)? = null
    private var coveredUntil = -1.0
    private var totalMeters = 0.0
    private var pendingHorizon = -1.0
    private var retryAfterMeters = 0.0

    var status: Status = Status.IDLE
        private set

    private fun statusText(): String = when (status) {
        Status.IDLE, Status.LOADING -> status.name.lowercase()
        Status.READY -> "ready(${ready.size})"
        Status.READY_FROM_CACHE -> "cache(${ready.size})"
        Status.NO_EVIDENCE -> "no-evidence"
        Status.FAILED -> "failed"
    }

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
            Overpass.signalsAlongRoute(route.polyline, onWindow, fromMeters = fromMeters)
                ?.let {
                    DetailedResult(it.signals, it.complete, it.exhausted, it.coveredUntilMeters, it.totalMeters)
                }
        }

    /** Cached usable evidence for this exact route, already direction/topology checked when stored. */
    internal var cacheFallback: (Route) -> List<RoadSignal> = { route ->
        RoadCache.shared.along(route.polyline).signals
    }

    fun warm(scope: CoroutineScope, route: Route, onReady: (() -> Unit)? = null) {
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
        if (key != route.id) readyCallback = null
        key = route.id
        loaded = false
        ready = emptyList()
        coveredUntil = -1.0
        pendingHorizon = -1.0
        retryAfterMeters = 0.0
        totalMeters = if (route.polyline.size >= 2) Geo.length(route.polyline) else 0.0
        status = Status.LOADING
        if (onReady != null) readyCallback = onReady
        job?.cancel()
        job = scope.launch {
            try {
                if (fetcher === productionFetcher) {
                    val target = if (totalMeters in 1.0..WHOLE_ROUTE_COVERAGE_METERS) totalMeters
                    else INITIAL_COVERAGE_METERS
                    runBatches(route, target)
                } else {
                    val found = fetcher(route)
                    if (key == route.id && found != null) {
                        ready = found
                        loaded = true
                        coveredUntil = totalMeters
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
            }
            if (job === coroutineContext[Job]) job = null
        }
    }

    /**
     * Roll this generation's coverage forward so the stretch around [nearMeters]
     * (current guidance progress) is fetched well ahead of the puck. Coalesced:
     * while a batch job runs this only raises the horizon it will honour next;
     * when already covered, exhausted, or in failure backoff it asks nothing.
     * A mismatched route id starts that route's generation instead.
     */
    fun extend(scope: CoroutineScope, route: Route, nearMeters: Double, onReady: (() -> Unit)? = null) {
        val target = nearMeters + LOOKAHEAD_METERS
        if (key != route.id) {
            warm(scope, route, onReady)
            pendingHorizon = maxOf(pendingHorizon, target)
            return
        }
        if (job != null) {
            if (onReady != null) readyCallback = onReady
            pendingHorizon = maxOf(pendingHorizon, target)
            return
        }
        if (totalMeters > 0.0 && coveredUntil >= totalMeters - 1.0) {
            // Already exhausted: hand the current evidence to this consumer now
            // instead of dropping its registration until progress moves again.
            onReady?.invoke()
            return
        }
        if (target <= coveredUntil || nearMeters < retryAfterMeters) {
            onReady?.invoke()
            return
        }
        if (onReady != null) readyCallback = onReady
        job = scope.launch {
            try {
                runBatches(route, target)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key == route.id && coveredUntil < 0.0) publishCacheOrFailure(route)
            }
            if (job === coroutineContext[Job]) job = null
        }
    }

    private suspend fun runBatches(route: Route, firstTarget: Double) {
        var target = firstTarget
        while (key == route.id) {
            val from = if (coveredUntil < 0.0) 0.0 else coveredUntil
            if (totalMeters > 0.0 && from >= totalMeters - 1.0) break
            val result = try {
                detailedFetcher(route, from) { piece -> publishPiece(route.id, piece) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (key != route.id) return
            if (result == null) {
                if (coveredUntil < 0.0) publishCacheOrFailure(route)
                retryAfterMeters = coveredUntil.coerceAtLeast(0.0) + RETRY_BACKOFF_METERS
                break
            }
            if (result.coveredUntilMeters >= 0.0) {
                coveredUntil = maxOf(coveredUntil, result.coveredUntilMeters)
            }
            if (result.totalMeters > 0.0) totalMeters = result.totalMeters
            if (result.signals.isNotEmpty()) {
                ready = Signals.mergeSignals(ready, result.signals)
                loaded = true
                status = Status.READY
                readyCallback?.invoke()
            } else if (result.complete && ready.isEmpty()) {
                loaded = true
                status = Status.NO_EVIDENCE
            }
            if (result.exhausted) {
                if (loaded && ready.isEmpty()) status = Status.NO_EVIDENCE
                break
            }
            if (!result.complete) {
                // Partial batch (failed/remark windows): keep any usable evidence,
                // merge cached evidence once, and stop hammering this stretch.
                if (ready.isEmpty()) {
                    val cached = cacheFallback(route)
                    if (cached.isNotEmpty()) {
                        ready = cached
                        loaded = true
                        status = Status.READY_FROM_CACHE
                        readyCallback?.invoke()
                    } else if (!loaded) {
                        status = Status.NO_EVIDENCE
                    }
                }
                retryAfterMeters = coveredUntil.coerceAtLeast(from) + RETRY_BACKOFF_METERS
                break
            }
            val desired = maxOf(target, pendingHorizon)
            pendingHorizon = -1.0
            if (coveredUntil >= desired) break
            target = desired
        }
    }

    private fun publishPiece(routeId: String, piece: List<RoadSignal>) {
        if (key == routeId && piece.isNotEmpty()) {
            ready = Signals.mergeSignals(ready, piece)
            loaded = true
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
        if (key == routeId && loaded) ready else null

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
        totalMeters = 0.0
        pendingHorizon = -1.0
        retryAfterMeters = 0.0
        readyCallback = null
        job?.cancel()
        job = null
    }
}
