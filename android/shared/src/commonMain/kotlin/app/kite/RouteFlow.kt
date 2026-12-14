package app.kite

import app.kite.core.*
import kotlinx.coroutines.*

/** One independent traffic request per plan, shared by every candidate. Only
 * user endpoints and stops are sent, never another provider's route geometry. */
suspend fun List<Route>.withLiveFlow(plan: RouteEndpoints?): List<Route> = withLiveFlowResult(plan).first

/**
 * E1: as [withLiveFlow], plus the per-route regional fetch outcomes aligned by index, so
 * callers can record the last real fetch state for honest coverage status.
 */
suspend fun List<Route>.withLiveFlowResult(plan: RouteEndpoints?): Pair<List<Route>, List<TrafficFlowFetch>> {
    if (!AppSettings.traffic || none { it.mode == TravelMode.DRIVE }) {
        return this to List(size) { TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.EMPTY) }
    }
    val google = AppSettings.welcomed && !AppSettings.noGoogle
    val highways = AppSettings.avoidHighways
    val tolls = AppSettings.avoidTolls
    return withContext(Dispatchers.Default) {
        val remote = async {
            if (!google || plan == null) return@async null
            try {
                withTimeoutOrNull(12_000) {
                    val routes = GoogleClient.shared.directions(
                        plan.from, plan.to, TravelMode.DRIVE, highways, tolls, plan.via,
                    )
                    if (routes.none { it.polyline.size >= 3 }) null
                    else TrafficFlowRoute.directionsSegments(routes, nowMillis())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val regional = map { BrnoWazeFlow.fetch(it.polyline) }
        val links = remote.await()
        val decorated = mapIndexed { index, route ->
            TrafficFlowRoute.combine(route, regional[index], links, nowMillis())
        }
        decorated to regional
    }
}

/** Merge onto the latest state so a response cannot undo a lane or speed-limit update. */
fun Route.withFlowFrom(other: Route) = copy(
    trafficSpans = other.trafficSpans,
    measuredTrafficSpans = other.measuredTrafficSpans,
    trafficAttribution = other.trafficAttribution,
)
