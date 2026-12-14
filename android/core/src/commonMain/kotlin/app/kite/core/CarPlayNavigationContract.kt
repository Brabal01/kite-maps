package app.kite.core

/**
 * G4 honest capability state. This repository holds no Apple-approved
 * `com.apple.developer.carplay-navigation` entitlement or CarPlay provisioning
 * profile, so the honest default is [MISSING_ENTITLEMENT] and the template scene
 * refuses to start until Apple authorizes it — never a fake preview.
 */
enum class CarPlayCapabilityState {
    MISSING_ENTITLEMENT,
    READY_IDLE,
    CONNECTED,
    DISCONNECTED_HANDSET_RESUMED,
}

/** One selectable route on a (future) CarPlay route-selection template. */
data class CarPlayRouteOption(
    val routeId: String,
    val summary: String,
    val durationSeconds: Double?,
    val distanceMeters: Double?,
    val selected: Boolean,
)

/** Trip estimate for the selected route (traffic-aware when traffic data exists). */
data class CarPlayTripEstimate(
    val durationSeconds: Double?,
    val distanceMeters: Double?,
    val arrivalEpochMillis: Long?,
    val trafficDelaySeconds: Double? = null,
)

/**
 * Active maneuver card. While rerouting it clears stale distance/road exactly like the
 * G1 Live Activity payload — the car never shows guidance to a missed turn.
 */
data class CarPlayManeuverTemplate(
    val symbol: String,
    val distance: String,
    val instruction: String,
    val road: String?,
    val rerouting: Boolean,
    val arrived: Boolean,
)

/**
 * CarPlay session projection. Phone guidance, voice and camera ownership live on the
 * handset session fields and survive a disconnect untouched: [onDisconnect] hands
 * ownership straight back to the iPhone with active navigation uninterrupted.
 */
data class CarPlaySessionState(
    val capability: CarPlayCapabilityState = CarPlayCapabilityState.MISSING_ENTITLEMENT,
    val entitlementAuthorized: Boolean = false,
    val navigationActive: Boolean = false,
    val handsetGuidanceActive: Boolean = false,
    val handsetCameraFollowing: Boolean = false,
    val voiceEnabled: Boolean = true,
    val selectedRouteId: String? = null,
    val maneuver: CarPlayManeuverTemplate? = null,
)

object CarPlayTemplateCoordinator {

    fun capabilityFor(entitlementAuthorized: Boolean, connected: Boolean = false): CarPlayCapabilityState =
        when {
            !entitlementAuthorized -> CarPlayCapabilityState.MISSING_ENTITLEMENT
            connected -> CarPlayCapabilityState.CONNECTED
            else -> CarPlayCapabilityState.READY_IDLE
        }

    /** Honest localized explanation of the missing external prerequisite. */
    fun gapExplanation(czech: Boolean): String =
        if (czech) {
            "CarPlay vyžaduje oprávnění Apple com.apple.developer.carplay-navigation, " +
                "které tento build nemá. Navigace běží dál na iPhonu."
        } else {
            "CarPlay needs Apple's com.apple.developer.carplay-navigation entitlement, " +
                "which this build doesn't have. Navigation keeps running on iPhone."
        }

    /** The template scene may start only with a real entitlement (READY_IDLE or CONNECTED). */
    fun canStartScene(state: CarPlaySessionState): Boolean =
        state.entitlementAuthorized && state.capability != CarPlayCapabilityState.MISSING_ENTITLEMENT

    /** Project real route choices; selection is by stable route id, never by index alone. */
    fun routeOptions(routes: List<Route>, selectedRouteId: String?): List<CarPlayRouteOption> =
        routes.map { route ->
            CarPlayRouteOption(
                routeId = route.id,
                summary = route.summary?.takeIf { it.isNotBlank() } ?: route.id,
                durationSeconds = route.durationSeconds,
                distanceMeters = route.distanceMeters,
                selected = route.id == selectedRouteId,
            )
        }

    fun estimate(route: Route, trafficSeconds: Double?, nowMillis: Long = nowMillis()): CarPlayTripEstimate {
        val duration = trafficSeconds ?: route.durationSeconds
        return CarPlayTripEstimate(
            durationSeconds = duration,
            distanceMeters = route.distanceMeters,
            arrivalEpochMillis = duration?.let { nowMillis + (it * 1000).toLong() },
            trafficDelaySeconds = trafficSeconds?.let { it - route.typicalSeconds },
        )
    }

    fun maneuverTemplate(
        symbol: String,
        distance: String,
        instruction: String,
        road: String?,
        rerouting: Boolean,
        arrived: Boolean,
        czech: Boolean,
    ): CarPlayManeuverTemplate =
        if (rerouting && !arrived) {
            CarPlayManeuverTemplate(
                symbol = "arrow.triangle.2.circlepath",
                distance = "",
                instruction = LiveActivityPolicy.reroutingLabel(czech),
                road = null,
                rerouting = true,
                arrived = false,
            )
        } else {
            CarPlayManeuverTemplate(symbol, distance, instruction, road, rerouting, arrived)
        }

    /** Voice sync mirrors the handset voice settings verbatim. */
    fun voiceFromSettings(enabled: Boolean): Boolean = enabled

    fun onConnect(state: CarPlaySessionState): CarPlaySessionState =
        if (!state.entitlementAuthorized) {
            state
        } else {
            state.copy(
                capability = CarPlayCapabilityState.CONNECTED,
                navigationActive = true,
                handsetGuidanceActive = false,
            )
        }

    /**
     * CarPlay disconnect: ownership returns to the handset immediately. Active
     * navigation, voice settings and camera following are preserved untouched —
     * phone guidance never drops because the car went away.
     */
    fun onDisconnect(state: CarPlaySessionState): CarPlaySessionState = state.copy(
        capability = CarPlayCapabilityState.DISCONNECTED_HANDSET_RESUMED,
        handsetGuidanceActive = state.navigationActive,
        handsetCameraFollowing = true,
    )

    fun onGuidanceEnded(state: CarPlaySessionState): CarPlaySessionState = state.copy(
        capability = capabilityFor(state.entitlementAuthorized),
        navigationActive = false,
        handsetGuidanceActive = false,
        handsetCameraFollowing = false,
        maneuver = null,
    )
}
