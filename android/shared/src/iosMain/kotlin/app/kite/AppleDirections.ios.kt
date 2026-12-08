package app.kite

import app.kite.core.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** One MKRoute step's instruction and distance. Geometry stays on the parent route. */
data class AppleDirectionsStep(
    val instruction: String,
    val distanceMeters: Double,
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
    fun route(
        fromLat: Double,
        fromLng: Double,
        toLat: Double,
        toLng: Double,
        mode: String,
        alternatives: Boolean,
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
        !avoidHighways && !avoidTolls

    override suspend fun routes(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        via: List<LatLng>,
        alternatives: Boolean,
        heading: Double?,
    ): Directions.Result? {
        // MKDirections has no avoid-road/heading inputs. Avoid-highways/tolls are rejected above so a
        // route never silently ignores those explicit choices; heading is only a U-turn preference
        // and does not change the requested origin/destination.
        if (via.isEmpty()) {
            val response = request(a, b, mode, alternatives)
            val routes = response.routes.mapNotNull { toRoute(it, mode) }
            return if (routes.isEmpty()) {
                Directions.Result(
                    emptyList(),
                    "Apple Maps couldn't plan this route.",
                    response.error ?: "Apple Maps returned no usable route for this trip.",
                )
            } else Directions.Result(routes)
        }

        // MKDirections is point-to-point: chain the real legs and join only when the provider's ends
        // really meet. A mismatch is reported, never bridged with an invented straight line.
        val points = listOf(a) + via + listOf(b)
        val legs = mutableListOf<AppleDirectionsRoute>()
        for (i in 0 until points.size - 1) {
            val response = request(points[i], points[i + 1], mode, alternatives = false)
            val leg = response.routes.firstOrNull()
                ?: return Directions.Result(
                    emptyList(),
                    "Apple Maps couldn't plan one leg of this trip.",
                    response.error ?: "Apple Maps returned no usable route for a waypoint leg.",
                )
            legs += leg
        }
        val line = RouteGeometry.joinLegs(legs.map { it.polyline })
            ?: return Directions.Result(
                emptyList(),
                "Apple Maps legs don't join cleanly.",
                "Apple Maps returned disconnected waypoint legs. Choose Automatic, Valhalla or OSRM, or remove a stop.",
            )
        val maneuvers = mutableListOf<Maneuver>()
        var offset = 0.0
        var distance = 0.0
        var seconds = 0.0
        legs.forEachIndexed { index, leg ->
            val legRoute = toRoute(leg, mode) ?: return Directions.Result(emptyList(), "Apple Maps couldn't read a waypoint leg.")
            val lastLeg = index == legs.lastIndex
            legRoute.maneuvers.forEach { m ->
                if (!lastLeg && m.type == ManeuverType.ARRIVE) return@forEach
                val at = (offset + m.alongMeters).coerceIn(0.0, Geo.length(line))
                maneuvers += m.copy(alongMeters = at, location = RouteGeometry.pointAt(line, at))
            }
            offset += Geo.length(legRoute.polyline)
            distance += leg.distanceMeters
            seconds += leg.seconds
        }
        if (maneuvers.none { it.type == ManeuverType.ARRIVE }) {
            maneuvers += Maneuver(
                type = ManeuverType.ARRIVE,
                instruction = "You have arrived",
                location = line.last(),
                alongMeters = Geo.length(line),
                distanceMeters = 0.0,
            )
        }
        return Directions.Result(listOf(Route(
            mode = mode,
            polyline = line,
            distanceMeters = distance,
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = null,
            maneuvers = maneuvers,
            source = "apple",
        )))
    }

    private suspend fun request(
        a: LatLng,
        b: LatLng,
        mode: TravelMode,
        alternatives: Boolean,
    ): AppleDirectionsResponse {
        val bridge = AppleDirections.bridge
            ?: return AppleDirectionsResponse(emptyList(), "Apple Maps routing isn't available on this device.")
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
        var along = 0.0
        raw.steps.forEach { step ->
            val instruction = step.instruction.trim().ifEmpty { "Continue" }
            val at = along.coerceIn(0.0, total)
            maneuvers += Maneuver(
                type = maneuverType(instruction),
                instruction = instruction,
                location = RouteGeometry.pointAt(line, at),
                alongMeters = at,
                distanceMeters = step.distanceMeters.coerceAtLeast(0.0),
                exit = exitNumber(instruction),
            )
            along = (along + step.distanceMeters.coerceAtLeast(0.0)).coerceAtMost(total)
        }
        if (maneuvers.isEmpty() || maneuvers.first().alongMeters > 2.0) {
            maneuvers.add(0, Maneuver(
                type = ManeuverType.DEPART,
                instruction = "Start",
                location = line.first(),
                alongMeters = 0.0,
                distanceMeters = 0.0,
            ))
        }
        if (maneuvers.none { it.type == ManeuverType.ARRIVE }) {
            maneuvers += Maneuver(
                type = ManeuverType.ARRIVE,
                instruction = "You have arrived",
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

    /** Only words the provider actually wrote; no lane, exit or direction is invented. */
    private fun maneuverType(instruction: String): ManeuverType {
        val t = instruction.lowercase()
        return when {
            t.contains("arrive") || t.contains("destination") -> ManeuverType.ARRIVE
            t.contains("roundabout") || t.contains("take the") && t.contains("exit") -> ManeuverType.ROUNDABOUT
            t.contains("u-turn") || t.contains("uturn") -> ManeuverType.UTURN
            t.contains("sharp left") -> ManeuverType.SHARP_LEFT
            t.contains("sharp right") -> ManeuverType.SHARP_RIGHT
            t.contains("slight left") -> ManeuverType.SLIGHT_LEFT
            t.contains("slight right") -> ManeuverType.SLIGHT_RIGHT
            t.contains("keep left") -> ManeuverType.KEEP_LEFT
            t.contains("keep right") -> ManeuverType.KEEP_RIGHT
            t.contains("merge") -> ManeuverType.MERGE
            t.contains("turn left") || t.contains("left onto") -> ManeuverType.TURN_LEFT
            t.contains("turn right") || t.contains("right onto") -> ManeuverType.TURN_RIGHT
            t.contains("ramp") && t.contains("left") -> ManeuverType.RAMP_LEFT
            t.contains("ramp") && t.contains("right") -> ManeuverType.RAMP_RIGHT
            t.contains("continue") || t.contains("straight") || t.contains("head") -> ManeuverType.STRAIGHT
            else -> ManeuverType.UNKNOWN
        }
    }

    private fun exitNumber(instruction: String): Int? =
        Regex("""(\d+)(?:st|nd|rd|th)?\s+exit""", RegexOption.IGNORE_CASE)
            .find(instruction)?.groupValues?.getOrNull(1)?.toIntOrNull()
}
