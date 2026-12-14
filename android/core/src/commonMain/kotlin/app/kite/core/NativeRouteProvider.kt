package app.kite.core

/**
 * A platform-native routing provider (Apple Maps on iOS). The provider returns complete [Route]
 * objects only: geometry, maneuvers, duration and distance all come from the same native result.
 * It never borrows steps or geometry from another router.
 */
interface NativeRouteProvider {
    fun supports(mode: TravelMode): Boolean
    fun supportsAvoid(avoidHighways: Boolean, avoidTolls: Boolean): Boolean = !avoidHighways && !avoidTolls
    /** True when highway/toll preferences can be passed through on this OS version. */
    fun supportsAvoidOptions(): Boolean = false
    suspend fun routes(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        via: List<LatLng> = emptyList(),
        alternatives: Boolean = false,
        heading: Double? = null,
        avoidHighways: Boolean = false,
        avoidTolls: Boolean = false,
    ): Directions.Result?

    /**
     * C7 scheduled variant. The default delegates to the unscheduled [routes] so existing
     * providers (and test fakes) keep compiling unchanged; a provider that really accepts a
     * departure/arrival overrides this — and must not claim schedule support it lacks.
     */
    suspend fun scheduledRoutes(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        via: List<LatLng> = emptyList(),
        alternatives: Boolean = false,
        heading: Double? = null,
        avoidHighways: Boolean = false,
        avoidTolls: Boolean = false,
        schedule: TripSchedule? = null,
        scheduleNowMillis: Long = nowMillis(),
    ): Directions.Result? = routes(a, b, mode, via, alternatives, heading, avoidHighways, avoidTolls)
}

/** Registered by the iOS shell; null on platforms without Apple Maps. */
object NativeRouteProviders {
    var apple: NativeRouteProvider? = null

    fun appleAvailable(mode: TravelMode): Boolean = apple?.supports(mode) == true
}

/** Apple Map Data belongs on the Apple map; it must never be painted by MapLibre. */
object RouteOwnership {
    fun canRenderOnMapLibre(route: Route): Boolean = route.source != "apple"
}
