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
 * objects. [warm]'s `onReady` fires on the caller's scope when this route's evidence
 * lands, so planning can repaint the lights without waiting for another pan.
 *
 * Ownership (C follow-up): renderers must only ever call [peek] — a pure read that
 * never mutates, cancels, or invalidates, even on a key mismatch (a renderer racing
 * a route switch must not kill the owner's in-flight exact-route work). [take] and
 * [await] remain the Navigator owner's explicit invalidation points.
 */
object RouteSignalPrefetch {
    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null
    private var readyCallback: (() -> Unit)? = null

    /** Test seam: the production fetch is the exact-route Overpass signals query. */
    internal var fetcher: suspend (Route) -> List<RoadSignal>? = { route ->
        Overpass.alongRoute(route.polyline, speed = false, plate = false, limits = false)?.signals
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
        readyCallback = onReady
        job?.cancel()
        job = scope.launch {
            val found = try {
                fetcher(route)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (key == route.id && found != null) {
                ready = found
                loaded = true
                readyCallback?.invoke()
            }
            if (job === coroutineContext[Job]) job = null
        }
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
        readyCallback = null
        job?.cancel()
        job = null
    }
}
