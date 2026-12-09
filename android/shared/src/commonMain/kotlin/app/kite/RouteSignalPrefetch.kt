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
 * Exact-route signal evidence fetched while the route is being planned, never drawn there.
 *
 * Photo 3's preview must stay free of lights/STOP/crossings, but the same route's validated
 * objects can be ready before Start so active guidance does not open with an empty overlay while
 * the full road query waits for speed-limit matching. Only the newest route identity is kept; a
 * replacement invalidates it, and browse/search never warms this with viewport objects.
 */
object RouteSignalPrefetch {
    private var key: String? = null
    private var loaded = false
    private var ready: List<RoadSignal> = emptyList()
    private var job: Job? = null

    fun warm(scope: CoroutineScope, route: Route) {
        if (key == route.id && (loaded || job != null)) return
        key = route.id
        loaded = false
        ready = emptyList()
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
        job?.cancel()
        job = null
    }
}
