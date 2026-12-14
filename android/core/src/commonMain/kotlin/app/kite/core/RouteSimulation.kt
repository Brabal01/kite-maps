package app.kite.core

/**
 * G20 planned-route simulation state. Explicitly user-started only, from a planned
 * route. Advancement is deterministic along the route polyline; the engine knows
 * nothing about GPS, history or sharing — isolation lives in [SimulationIsolationPolicy].
 */
data class RouteSimulationState(
    val active: Boolean = false,
    val paused: Boolean = false,
    val speedMultiplier: Int = 1,
    val alongMeters: Double = 0.0,
    val finished: Boolean = false,
    val destinationName: String = "",
    val routeId: String = "",
) {
    val speedLabel: String get() = "${speedMultiplier}×"
}

/** One synthetic step: where the simulated vehicle is and how it got there. */
data class SimulationStep(
    val position: LatLng,
    val bearing: Double,
    val speedMps: Double,
    val alongMeters: Double,
    val finished: Boolean,
)

object RouteSimulationEngine {
    val SPEEDS = listOf(1, 2, 4, 8)

    fun started(destinationName: String, routeId: String): RouteSimulationState =
        RouteSimulationState(active = true, destinationName = destinationName, routeId = routeId)

    fun toggledPause(state: RouteSimulationState): RouteSimulationState =
        if (state.active) state.copy(paused = !state.paused) else state

    fun cycledSpeed(state: RouteSimulationState): RouteSimulationState {
        if (!state.active) return state
        val next = SPEEDS[(SPEEDS.indexOf(state.speedMultiplier) + 1).mod(SPEEDS.size)]
        return state.copy(speedMultiplier = next)
    }

    fun stopped(state: RouteSimulationState): RouteSimulationState = state.copy(
        active = false,
        paused = false,
        speedMultiplier = 1,
        alongMeters = 0.0,
        finished = false,
    )

    /**
     * Advance by [deltaMs] of simulated driving. Speed follows the route's own
     * average (length ÷ duration) times the multiplier — deterministic, no clock reads.
     */
    fun step(
        routeLine: List<LatLng>,
        routeDurationSeconds: Double,
        state: RouteSimulationState,
        deltaMs: Long,
    ): Pair<RouteSimulationState, SimulationStep?> {
        if (!state.active || state.paused || routeLine.size < 2) return state to null
        val total = Geo.length(routeLine)
        val baseSpeed = if (routeDurationSeconds > 0) total / routeDurationSeconds else 13.9
        val speedMps = baseSpeed * state.speedMultiplier
        val nextAlong = (state.alongMeters + speedMps * deltaMs / 1000.0).coerceAtMost(total)
        val position = Geo.point(routeLine, nextAlong)
        val ahead = Geo.point(routeLine, minOf(total, nextAlong + 10.0))
        val behind = Geo.point(routeLine, maxOf(0.0, nextAlong - 10.0))
        val finished = nextAlong >= total - 0.5
        val nextState = state.copy(alongMeters = nextAlong, finished = finished)
        return nextState to SimulationStep(
            position = position,
            bearing = Geo.bearing(behind, ahead),
            speedMps = speedMps,
            alongMeters = nextAlong,
            finished = finished,
        )
    }
}

/**
 * G20 strict isolation: while a simulation owns navigation, real GPS, history,
 * sharing, parking saves, incident reporting and live probes (traffic/Waze/Live
 * Activity/Watch) are all blocked — simulated drives never pollute real state.
 */
object SimulationIsolationPolicy {
    fun blocksRealGps(simulationActive: Boolean): Boolean = simulationActive
    fun blocksTripHistory(simulationActive: Boolean, simulatedTrip: Boolean): Boolean =
        simulationActive || simulatedTrip
    fun blocksLiveSharing(simulationActive: Boolean): Boolean = simulationActive
    fun blocksParkingSave(simulationActive: Boolean): Boolean = simulationActive
    fun blocksIncidentReporting(simulationActive: Boolean): Boolean = simulationActive
    fun blocksLiveProbes(simulationActive: Boolean): Boolean = simulationActive

    /**
     * G20 convergence: the isolated Navigator flag for synthetic drives. True means every
     * Waze/police-aircraft/crossing/live-probe network call and WazeHistory write inside
     * Navigator is blocked so synthetic coordinates never reach live providers.
     */
    fun blocksNavigatorLiveProbes(simulated: Boolean): Boolean = simulated

    fun bannerLabel(state: RouteSimulationState, czech: Boolean): String =
        if (czech) "SIMULACE · ${state.speedLabel}" else "SIMULATION · ${state.speedLabel}"
}
