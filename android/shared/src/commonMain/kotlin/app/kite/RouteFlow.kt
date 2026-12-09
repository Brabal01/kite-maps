package app.kite

import app.kite.core.*

/**
 * The single measured-flow attachment point. Geometry, maneuvers and [Route.source] stay exactly
 * as the routing provider returned them; only congestion spans and attribution are added.
 */
suspend fun Route.attachMeasuredFlow(
    trafficOn: Boolean,
    now: Long = nowMillis(),
): Route {
    // Expire per source observation even when the next refresh fails, so a long-open preview
    // never keeps last hour's jam colour alive.
    val current = TrafficFlowRoute.expire(this, now)
    if (!trafficOn || mode != TravelMode.DRIVE || polyline.size < 2) return current
    val fetch = BrnoWazeFlow.fetch(polyline, now)
    return TrafficFlowRoute.apply(current, fetch, now)
}
