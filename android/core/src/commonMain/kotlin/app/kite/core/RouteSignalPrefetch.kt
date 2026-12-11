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
 */
object RouteSignalPrefetch {

    enum class Status { IDLE, LOADING, READY, READY_FROM_CACHE, NO_EVIDENCE, FAILED }

    /** One fetch's ending: the merged evidence, and whether every window answered. */
    data class DetailedResult(val signals: List<RoadSignal>, val complete: Boolean)

    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null
    private var readyCallback: (() -> Unit)? = null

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
    fun diagnostics(): String = "prefetch=${statusText()}"

    /** Test seam: the production fetch is the bounded exact-route window query. */
    internal var fetcher: suspend (Route) -> List<RoadSignal>? = { route ->
        Overpass.alongRoute(route.polyline, speed = false, plate = false, limits = false)?.signals
    }

    private val productionFetcher = fetcher

    /**
     * Production seam: bounded near-first windows, publishing each window as it lands.
     * Null means no window answered (source failure); a result with `complete=false`
     * answered only some windows.
     */
    internal var detailedFetcher: suspend (Route, suspend (List<RoadSignal>) -> Unit) -> DetailedResult? =
        { route, onWindow ->
            Overpass.signalsAlongRoute(route.polyline, onWindow)?.let { DetailedResult(it.signals, it.complete) }
        }

    /** Cached usable evidence for this exact route, already direction/topology checked when stored. */
    internal var cacheFallback: (Route) -> List<RoadSignal> = { route ->
        RoadCache.shared.along(route.polyline).signals
    }

    fun warm(scope: CoroutineScope, route: Route, onReady: () -> Unit = {}) {
        if (key == route.id && (loaded || job != null)) {
            // Keep the newest repaint request for the in-flight/landed evidence.
            if (job != null) readyCallback = onReady
            return
        }
        key = route.id
        loaded = false
        ready = emptyList()
        status = Status.LOADING
        readyCallback = onReady
        job?.cancel()
        job = scope.launch {
            try {
                if (fetcher === productionFetcher) {
                    val result = detailedFetcher(route) { piece ->
                        if (key == route.id && piece.isNotEmpty()) {
                            ready = Signals.mergeSignals(ready, piece)
                            loaded = true
                            status = Status.READY
                            readyCallback?.invoke()
                        }
                    }
                    if (key == route.id) {
                        when {
                            result != null && (result.signals.isNotEmpty() || result.complete) -> {
                                ready = Signals.mergeSignals(ready, result.signals)
                                loaded = true
                                status = if (ready.isEmpty()) Status.NO_EVIDENCE else Status.READY
                                readyCallback?.invoke()
                            }
                            else -> publishCacheOrFailure(route, result)
                        }
                    }
                } else {
                    val found = fetcher(route)
                    if (key == route.id && found != null) {
                        ready = found
                        loaded = true
                        status = Status.READY
                        readyCallback?.invoke()
                    } else if (key == route.id) {
                        publishCacheOrFailure(route, null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key == route.id) publishCacheOrFailure(route, null)
            }
            if (job === coroutineContext[Job]) job = null
        }
    }

    /**
     * The source did not (fully) answer: keep whichever cached exact-route evidence is
     * still usable, labelled as cache, rather than inventing or dropping it silently.
     * With nothing cached the failure stays distinguishable ([Status.FAILED], or
     * [Status.NO_EVIDENCE] when some windows answered empty) and retryable by [warm].
     */
    private fun publishCacheOrFailure(route: Route, result: DetailedResult?) {
        val cached = cacheFallback(route)
        if (cached.isNotEmpty()) {
            ready = Signals.mergeSignals(ready, cached)
            loaded = true
            status = Status.READY_FROM_CACHE
            readyCallback?.invoke()
            return
        }
        status = if (result != null && !result.complete) Status.NO_EVIDENCE else Status.FAILED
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
        readyCallback = null
        job?.cancel()
        job = null
    }
}
