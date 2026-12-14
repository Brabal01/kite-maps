package app.kite.core

import kotlin.math.abs

data class AboutSection(val title: String, val items: List<String>)

/** One place, as the place sheet shows it. Every field but name and location is optional:
 *  Google sends a different subset per business, and Photon sends almost none. */
data class Place(
    var id: String,
    var name: String,
    var location: LatLng,
    /** Where the place came from: "google", "osm", "postcodes.io". */
    var source: String,
    var category: String? = null,
    var address: String? = null,
    var rating: Double? = null,
    var reviewCount: Int? = null,
    var priceText: String? = null,
    var website: String? = null,
    var phone: String? = null,
    var statusText: String? = null,
    var openNow: Boolean? = null,
    var permanentlyClosed: Boolean = false,
    var hours: List<String> = emptyList(),
    var photoUrls: List<String> = emptyList(),
    var featuredReview: String? = null,
    var editorialSummary: String? = null,
    var about: List<AboutSection> = emptyList(),
    var featureId: String? = null,
    var placeId: String? = null,
    var distanceMeters: Double? = null,
) {
    /** The same nearby named feature across map and search providers. */
    fun matchesNearby(other: Place): Boolean {
        if (id == other.id) return true
        val a = fold(name.trim())
        val b = fold(other.name.trim())
        if (a.isEmpty() || a != b) return false
        return location.distanceTo(other.location) <= 150
    }

    /** A map link for sharing. Apple's own POIs get an Apple Maps link, never a Google relabel. */
    val shareUrl: String
        get() {
            if (source == "apple") return "https://maps.apple.com/?ll=${location.lat.plain()},${location.lng.plain()}&q=" + enc(name)
            placeId?.let {
                return "https://www.google.com/maps/search/?api=1&query=" + enc(name) + "&query_place_id=" + enc(it)
            }
            return "https://www.google.com/maps/search/?api=1&query=${location.lat.plain()},${location.lng.plain()}"
        }

    companion object {
        /** A stop opened from the transit layer; its sheet keeps only the name and departure rows. */
        const val TRANSIT_STOP_CATEGORY = "transit-stop"

        fun fold(s: String): String =
            foldAccents(s).lowercase()

        private fun enc(s: String) = formEnc(s).replace("+", "%20")
    }
}

/** True for the clean transit-stop sheet, never for a regular POI that happens to be a station. */
val Place.isTransitStopSheet: Boolean
    get() = category == Place.TRANSIT_STOP_CATEGORY

enum class TravelMode(val raw: Int, val label: String, val osrmBackend: String, val osrmProfile: String) {
    DRIVE(0, "Drive", "routed-car", "driving"),
    BIKE(1, "Bike", "routed-bike", "bike"),
    WALK(2, "Walk", "routed-foot", "foot"),
}

/** Which router plans a trip. Automatic uses the existing Valhalla/OSRM path; Apple Maps is explicit. */
enum class RouterChoice(val label: String) {
    AUTO("Automatic"),
    VALHALLA("Valhalla"),
    OSRM("OSRM"),
    APPLE("Apple Maps"),
}

enum class ManeuverType {
    DEPART, ARRIVE, STRAIGHT,
    TURN_LEFT, TURN_RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT, UTURN,
    MERGE, RAMP_LEFT, RAMP_RIGHT, FORK_LEFT, FORK_RIGHT, KEEP_LEFT, KEEP_RIGHT,
    ROUNDABOUT, UNKNOWN,
}

/** One lane: where it goes ("left", "straight", "slight right"…), whether it's usable, and the best one. */
data class Lane(
    val indications: List<String>,
    val valid: Boolean,
    /** Valhalla's "active": the best lane for the maneuver. OSRM has no such field, so it stays false. */
    val active: Boolean = false,
    /** Drawn from route/merge geometry rather than provider lane data; never used for lane advice. */
    val synthetic: Boolean = false,
    /** From a mapped `turn:lanes` way rather than the routing provider's own lane payload. */
    val mapped: Boolean = false,
    /** False when the source lane's turn indication is unknown; unknown never becomes advice. */
    val known: Boolean = true,
    /** Explicit provider evidence per arrow. Empty means layout only, null means lane-level data. */
    val recommendedDirections: List<String>? = null,
    val preferredDirections: List<String>? = null,
)

data class Maneuver(
    var type: ManeuverType,
    var instruction: String,
    /** Where on the route line the maneuver happens. */
    var location: LatLng,
    /** Meters from the route start to this maneuver, along the line. */
    var alongMeters: Double,
    /** Length of the step this maneuver starts. */
    var distanceMeters: Double,
    var road: String? = null,
    var laneHint: String? = null,
    /** The lanes on the way into this maneuver, left to right, when OpenStreetMap maps them. */
    var lanes: List<Lane> = emptyList(),
    /**
     * Kilometrage of the maneuver whose approach produced [lanes]. A lane strip is only valid for
     * that approach: a later, separate junction must not inherit the previous one's lanes. Null
     * means the provider did not say (legacy fixtures) and the data is used as supplied.
     */
    var lanesAt: Double? = null,
    /** Which exit to take at a roundabout. */
    var exit: Int? = null,
    /** The roundabout's real layout, for drawing it. */
    var roundabout: RoundaboutShape? = null,
    /** The point where the route leaves a roundabout, shown with that roundabout's picture. */
    var leavesRoundabout: Boolean = false,
    /** Only the road's name changes here: kept for the road name, never shown or said. */
    var silent: Boolean = false,
    /** A slip road Google names without saying which side it leaves on. */
    var sideUnknown: Boolean = false,
    /** Valhalla's provider bearing on the approach / after the maneuver, when it sent one. */
    var bearingBefore: Double? = null,
    var bearingAfter: Double? = null,
)

/**
 * Lane data only when it belongs to this maneuver's own approach. A strip copied from another
 * junction, an opposite approach or a POI is not evidence for the turn being announced.
 */
val Maneuver.usableLanes: List<Lane>
    get() {
        if (lanes.isEmpty()) return emptyList()
        val at = lanesAt ?: return lanes
        return if (abs(alongMeters - at) <= 40.0) lanes else emptyList()
    }

/** The posted limit from [startMeters] on, in km/h; null where it isn't mapped. */
data class SpeedLimit(val startMeters: Double, val kmh: Double?)

/** A congested stretch of the route: level 1 slow, 2 heavy, 3 stopped. */
data class TrafficSpan(val level: Int, val startMeters: Double, val lengthMeters: Double)

/** One measured regional span with the source observation time that owns its expiry. */
data class MeasuredTrafficSpan(
    val span: TrafficSpan,
    val observedAtMillis: Long,
    val fromDirections: Boolean = false,
)

data class Route(
    var mode: TravelMode,
    var polyline: List<LatLng>,
    var distanceMeters: Double,
    /** Seconds without traffic. */
    var typicalSeconds: Double,
    /** Seconds in current traffic, when Google knows it. */
    var trafficSeconds: Double?,
    var summary: String?,
    var maneuvers: MutableList<Maneuver>,
    /** Provider-native measured spans (for example Google's own congestion). */
    var trafficSpans: List<TrafficSpan> = emptyList(),
    /** Separately refreshed, direction-matched flow spans; expiry never touches [trafficSpans]. */
    var measuredTrafficSpans: List<MeasuredTrafficSpan> = emptyList(),
    /** Speed limits along the route, from OpenStreetMap. */
    var speedLimits: List<SpeedLimit> = emptyList(),
    /** "google", "osm", "valhalla" or "apple": shown, so a fallback is never silent. */
    var source: String,
    /** False when Google left steps out (it folds long motorway stretches away), so the turns can't be placed. */
    var stepsComplete: Boolean = true,
    /** "valhalla" when verified Valhalla instructions ride on this Apple route's own geometry. */
    var guidanceSource: String? = null,
    /** Visible fallback reason ([AppleGuideRejection] name) when Apple steps stayed by design. */
    var guidanceFallbackReason: String? = null,
    /** True when this route is a whole Valhalla route standing in for an Apple plan (Stage B bundle). */
    var guidanceBundle: Boolean = false,
    /** Visible attribution when measured flow paints this route; null when it uses provider spans only. */
    var trafficAttribution: String? = null,
    val id: String = newId(),
    /** Transit line colour while an active ride follows a provider shape; null for ordinary routes. */
    var colorHex: Long? = null,
    /**
     * Provider/matcher toll evidence for this route. Defaults to UNKNOWN: missing data is never
     * promoted to "no tolls". [tollNames] is empty unless [tollEvidence] is HAS_TOLLS.
     */
    var tollEvidence: TollEvidence = TollEvidence.UNKNOWN,
    var tollNames: List<String> = emptyList(),
) {
    val durationSeconds: Double get() = trafficSeconds ?: typicalSeconds

    /** The common interval input both renderers consume; provider and regional spans coexist. */
    val effectiveTrafficSpans: List<TrafficSpan>
        get() = if (measuredTrafficSpans.isEmpty()) trafficSpans
        else trafficSpans + measuredTrafficSpans.map { it.span }

    /** The limit at [meters] along the route. */
    fun speedLimit(meters: Double): Double? = speedLimits.lastOrNull { it.startMeters <= meters }?.kmh

    /**
     * The next lower limit within [within] meters ahead of [meters], for a heads-up before it starts.
     * Only a known drop from a known limit counts: an unmapped stretch, or a limit that goes up first,
     * shows nothing, so nothing is ever guessed. Drops of under 5 km/h (map noise) don't count either.
     * Same as the iPhone's.
     */
    fun nextLimitDrop(meters: Double, within: Double): SpeedLimit? {
        val now = speedLimit(meters) ?: return null
        val next = speedLimits.firstOrNull { it.startMeters > meters } ?: return null
        val kmh = next.kmh ?: return null
        return if (next.startMeters - meters <= within && kmh < now - 5) next else null
    }

    /**
     * The next confirmed speed-limit change in either direction, within [within] metres. An
     * unmapped or unknown next entry is ambiguous and shows nothing; a passed boundary is never
     * returned. This is the increase-aware sibling of [nextLimitDrop].
     */
    fun nextLimitChange(meters: Double, within: Double): SpeedLimit? {
        val now = speedLimit(meters) ?: return null
        for (entry in speedLimits.sortedBy { it.startMeters }) {
            if (entry.startMeters <= meters) continue
            val kmh = entry.kmh ?: return null
            if (abs(kmh - now) < 5.0) continue
            return if (entry.startMeters - meters <= within) entry else null
        }
        return null
    }

    /** How much slower than usual: 0 green, 1 amber, 2 red. */
    val delayLevel: Int
        get() {
            val t = trafficSeconds ?: return 0
            if (typicalSeconds <= 0) return 0
            val r = t / typicalSeconds
            return if (r > 1.35) 2 else if (r > 1.12) 1 else 0
        }

    /** A copy whose steps can be changed without touching this one (Swift structs copy on assignment). */
    fun deep(): Route = copy(maneuvers = maneuvers.map { it.copy() }.toMutableList())
}

fun String.capitalizedFirst(): String = if (isEmpty()) this else substring(0, 1).uppercase() + substring(1)

fun String.nilIfBlank(): String? = if (isBlank()) null else this
