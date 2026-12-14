package app.kite

import app.kite.core.*
import app.kite.ui.SettingsText
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private fun appleText(cs: String, en: String): String =
    SettingsText.pick(cs, en, AppLanguageChoice.language)

/** One MKRoute step's instruction, distance and its own provider polyline. */
data class AppleDirectionsStep(
    val instruction: String,
    val distanceMeters: Double,
    val polyline: List<LatLng> = emptyList(),
)

/** One MKRoute result: geometry, steps and the duration/distance all from the same native route. */
data class AppleDirectionsRoute(
    val name: String?,
    val distanceMeters: Double,
    val seconds: Double,
    val polyline: List<LatLng>,
    val steps: List<AppleDirectionsStep>,
)

data class AppleDirectionsResponse(
    val routes: List<AppleDirectionsRoute>,
    val error: String? = null,
)

/**
 * Swift bridge for public MKDirections. It is deliberately callback-based so the same interface is
 * easy to implement in KiteApp.swift; every callback is consumed on the main queue.
 */
interface AppleDirectionsBridge {
    /** iOS 16+ can apply MKDirections highway and toll preferences. */
    fun supportsAvoidOptions(): Boolean
    fun route(
        fromLat: Double,
        fromLng: Double,
        toLat: Double,
        toLng: Double,
        mode: String,
        alternatives: Boolean,
        avoidHighways: Boolean,
        avoidTolls: Boolean,
        /** C7 epoch millis for `MKDirections.Request.departureDate`; -1 when unset. */
        departureEpochMillis: Long,
        /** C7 epoch millis for `MKDirections.Request.arrivalDate`; -1 when unset. */
        arrivalEpochMillis: Long,
        completion: (AppleDirectionsResponse) -> Unit,
    )
}

object AppleDirections {
    /** Set once by the iOS shell; registering it also enables the explicit Apple route provider. */
    var bridge: AppleDirectionsBridge? = null
        set(value) {
            field = value
            NativeRouteProviders.apple = if (value != null) AppleNativeRoutes else null
        }
}

private object AppleNativeRoutes : NativeRouteProvider {
    override fun supports(mode: TravelMode): Boolean =
        AppleDirections.bridge != null && mode in setOf(TravelMode.DRIVE, TravelMode.BIKE, TravelMode.WALK)

    override fun supportsAvoid(avoidHighways: Boolean, avoidTolls: Boolean): Boolean =
        supportsAvoidOptions() || (!avoidHighways && !avoidTolls)

    override fun supportsAvoidOptions(): Boolean = AppleDirections.bridge?.supportsAvoidOptions() == true

    override suspend fun routes(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        via: List<LatLng>,
        alternatives: Boolean,
        heading: Double?,
        avoidHighways: Boolean,
        avoidTolls: Boolean,
    ): Directions.Result? = scheduledRoutes(
        a, b, mode, via, alternatives, heading, avoidHighways, avoidTolls, schedule = null,
    )

    override suspend fun scheduledRoutes(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        via: List<LatLng>,
        alternatives: Boolean,
        heading: Double?,
        avoidHighways: Boolean,
        avoidTolls: Boolean,
        schedule: TripSchedule?,
        scheduleNowMillis: Long,
    ): Directions.Result? {
        // MKDirections is point-to-point and has no heading input. Highway/toll preferences are
        // passed on iOS 16+ and rejected above on older systems so a route never silently ignores
        // those choices; heading is only a U-turn preference and does not change the endpoints.
        // C7: departureDate/arrivalDate carry the schedule (epoch millis, -1 = unset).
        val appleSchedule = schedule?.let { ScheduleSupport.appleSchedule(it, scheduleNowMillis) }
            ?: AppleSchedule(null, null)
        if (via.isEmpty()) {
            val response = request(
                a, b, mode, alternatives, avoidHighways, avoidTolls,
                departureEpochMillis = appleSchedule.departureMillis ?: -1L,
                arrivalEpochMillis = appleSchedule.arrivalMillis ?: -1L,
            )
            val routes = response.routes.mapNotNull { toRoute(it, mode) }
            return if (routes.isEmpty()) {
                Directions.Result(
                    emptyList(),
                    appleText("Apple Maps tuto trasu nedokázaly naplánovat.", "Apple Maps couldn't plan this route."),
                    response.error ?: appleText(
                        "Apple Maps pro tuto cestu nevrátily žádnou použitelnou trasu.",
                        "Apple Maps returned no usable route for this trip.",
                    ),
                )
            } else Directions.Result(routes)
        }

        // MKDirections is point-to-point: chain the real legs and join only when the provider's ends
        // really meet. A mismatch is reported, never bridged with an invented straight line.
        val points = listOf(a) + via + listOf(b)
        val candidatesByLeg = mutableListOf<List<Route>>()
        for (i in 0 until points.size - 1) {
            // Only the first leg is varied. Later legs start at the same fixed stop and therefore
            // stay valid for every first-leg candidate; each combination remains a real provider path.
            // C7 across chained legs: the departure belongs to the first leg, the requested
            // arrival to the last — intermediate legs carry no schedule date of their own.
            val lastLeg = i == points.size - 2
            val response = request(points[i], points[i + 1], mode, alternatives = alternatives && i == 0,
                avoidHighways = avoidHighways, avoidTolls = avoidTolls,
                departureEpochMillis = if (i == 0) appleSchedule.departureMillis ?: -1L else -1L,
                arrivalEpochMillis = if (lastLeg) appleSchedule.arrivalMillis ?: -1L else -1L)
            val routes = response.routes.mapNotNull { toRoute(it, mode) }
            if (routes.isEmpty()) {
                return Directions.Result(
                    emptyList(),
                    appleText("Apple Maps nedokázaly naplánovat jednu část této cesty.", "Apple Maps couldn't plan one leg of this trip."),
                    response.error ?: appleText(
                        "Apple Maps nevrátily žádnou použitelnou trasu pro část přes mezizastávku.",
                        "Apple Maps returned no usable route for a waypoint leg.",
                    ),
                )
            }
            candidatesByLeg += routes
        }
        val joined = AppleViaLegs.variants(candidatesByLeg).mapNotNull { AppleViaLegs.join(it) }
        if (joined.isEmpty()) {
            return Directions.Result(
                emptyList(),
                appleText("Části trasy Apple Maps na sebe nenavazují.", "Apple Maps legs don't join cleanly."),
                appleText(
                    "Apple Maps vrátily nespojené části přes mezizastávky. Zvolte Automaticky, Valhalla nebo OSRM, nebo odeberte zastávku.",
                    "Apple Maps returned disconnected waypoint legs. Choose Automatic, Valhalla or OSRM, or remove a stop.",
                ),
            )
        }
        return Directions.Result(joined)
    }

    private suspend fun request(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        alternatives: Boolean,
        avoidHighways: Boolean,
        avoidTolls: Boolean,
        departureEpochMillis: Long,
        arrivalEpochMillis: Long,
    ): AppleDirectionsResponse {
        val bridge = AppleDirections.bridge
            ?: return AppleDirectionsResponse(
                emptyList(),
                appleText("Směrování Apple Maps není na tomto zařízení dostupné.", "Apple Maps routing isn't available on this device."),
            )
        return suspendCancellableCoroutine { cont ->
            bridge.route(
                fromLat = a.lat, fromLng = a.lng,
                toLat = b.lat, toLng = b.lng,
                mode = when (mode) {
                    TravelMode.DRIVE -> "drive"
                    TravelMode.BIKE -> "bike"
                    TravelMode.WALK -> "walk"
                },
                alternatives = alternatives,
                avoidHighways = avoidHighways,
                avoidTolls = avoidTolls,
                departureEpochMillis = departureEpochMillis,
                arrivalEpochMillis = arrivalEpochMillis,
            ) { response ->
                if (cont.isActive) cont.resume(response)
            }
        }
    }

    private fun toRoute(raw: AppleDirectionsRoute, mode: TravelMode): Route? {
        val line = RouteGeometry.clean(raw.polyline)
        if (line.size < 2) return null
        val total = Geo.length(line)
        val maneuvers = mutableListOf<Maneuver>()
        val cum = Geo.cumulative(line)
        var along = 0.0
        var previousAt = 0.0
        raw.steps.forEach { step ->
            val instruction = step.instruction.trim().ifEmpty { appleText("Pokračujte", "Continue") }
            // Use the real MKDirections step geometry for the anchor. A malformed/missing step
            // polyline falls back to the previous step's own distance, never another provider's.
            // The window starts after the previous step so a loop or parallel segment cannot pull
            // a later step back onto an earlier branch.
            val anchor = AppleStepInstruction.anchorAlong(step.polyline, line, cum, previousAt)
            val at = (anchor ?: along).coerceIn(previousAt, total)
            val before = Geo.point(line, maxOf(0.0, at - 12.0), cum)
            val here = Geo.point(line, at, cum)
            val after = Geo.point(line, minOf(total, at + 15.0), cum)
            val incoming = if (before.distanceTo(here) > 3.0) Geo.bearing(before, here) else null
            val outgoing = if (here.distanceTo(after) > 3.0) Geo.bearing(here, after) else null
            val longBefore = Geo.point(line, maxOf(0.0, at - 30.0), cum)
            val longAfter = Geo.point(line, minOf(total, at + 40.0), cum)
            val incomingLong = if (longBefore.distanceTo(here) > 6.0) Geo.bearing(longBefore, here) else null
            val outgoingLong = if (here.distanceTo(longAfter) > 6.0) Geo.bearing(here, longAfter) else null
            val shortTurn = AppleStepInstruction.signedTurn(incoming, outgoing)
            val longTurn = AppleStepInstruction.signedTurn(incomingLong, outgoingLong)
            val geometryConfident = shortTurn != null && longTurn != null &&
                kotlin.math.abs(shortTurn - longTurn) <= 22.0
            val type = AppleStepInstruction.maneuverType(
                instruction, incoming, outgoing, geometryConfident,
            )
            maneuvers += Maneuver(
                type = type,
                instruction = instruction,
                location = RouteGeometry.pointAt(line, at),
                alongMeters = at,
                distanceMeters = step.distanceMeters.coerceAtLeast(0.0),
                exit = AppleStepInstruction.exitNumber(instruction),
            )
            // Targeted release-safe diagnostic: typed arrow, anchor and text shape only. Street
            // and destination identifiers are deliberately redacted.
            klog("KiteApple", "step type=${type.name} anchor=${at.toInt()}m chars=${instruction.length}")
            previousAt = at
            along = (at + step.distanceMeters.coerceAtLeast(0.0)).coerceAtMost(total)
        }
        if (maneuvers.isEmpty() || maneuvers.first().alongMeters > 2.0) {
            maneuvers.add(0, Maneuver(
                type = ManeuverType.DEPART,
                instruction = appleText("Vyjeďte", "Start"),
                location = line.first(),
                alongMeters = 0.0,
                distanceMeters = 0.0,
            ))
        }
        if (maneuvers.none { it.type == ManeuverType.ARRIVE }) {
            maneuvers += Maneuver(
                type = ManeuverType.ARRIVE,
                instruction = appleText("Dorazili jste do cíle", "You have arrived"),
                location = line.last(),
                alongMeters = total,
                distanceMeters = 0.0,
            )
        }
        val distance = raw.distanceMeters.takeIf { it.isFinite() && it > 0 } ?: total
        val seconds = raw.seconds.takeIf { it.isFinite() && it > 0 } ?: 0.0
        return Route(
            mode = mode,
            polyline = line,
            distanceMeters = distance,
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = raw.name?.takeIf { it.isNotBlank() },
            maneuvers = maneuvers,
            source = "apple",
        )
    }

}
