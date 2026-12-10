package app.kite

import app.kite.core.Overpass
import app.kite.core.RoadSignal
import app.kite.core.Route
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
 */
object RouteSignalPrefetch {
    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null
    private var readyCallback: (() -> Unit)? = null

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
                Overpass.alongRoute(route.polyline, speed = false, plate = false, limits = false)?.signals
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

    /** Whatever exact-route evidence is ready now; null when this route has none yet. */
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
