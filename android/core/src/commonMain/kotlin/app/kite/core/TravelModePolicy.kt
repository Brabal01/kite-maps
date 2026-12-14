package app.kite.core

/** G19 travel-mode setting: how units and clock format follow the detected country. */
enum class TravelModeSetting(val key: String) {
    OFF("off"),
    AUTO("auto"),
    MANUAL_METRIC("metric"),
    MANUAL_IMPERIAL("imperial");

    companion object {
        fun of(key: String?): TravelModeSetting =
            entries.firstOrNull { it.key == key } ?: OFF
    }
}

/** Resolved travel-mode output for one moment/country. Language is NEVER part of this. */
data class ResolvedTravelMode(
    val metric: Boolean,
    val hour24: Boolean,
)

object TravelModeResolver {
    /** Imperial everyday units: United States, United Kingdom, Liberia, Myanmar. */
    val IMPERIAL_COUNTRIES = setOf("US", "GB", "LR", "MM")

    fun isImperialCountry(country: String?): Boolean =
        country?.trim()?.uppercase() in IMPERIAL_COUNTRIES

    /**
     * OFF keeps the device's own units/clock; AUTO follows the country (metric + 24h
     * elsewhere, imperial + 12h in imperial countries); MANUAL_* always wins.
     * The app language is deliberately not an input — it is never switched here.
     */
    fun resolve(
        setting: TravelModeSetting,
        country: String?,
        deviceMetric: Boolean,
        deviceHour24: Boolean,
    ): ResolvedTravelMode = when (setting) {
        TravelModeSetting.OFF -> ResolvedTravelMode(deviceMetric, deviceHour24)
        TravelModeSetting.AUTO -> if (isImperialCountry(country)) {
            ResolvedTravelMode(metric = false, hour24 = false)
        } else {
            ResolvedTravelMode(metric = true, hour24 = true)
        }
        TravelModeSetting.MANUAL_METRIC -> ResolvedTravelMode(metric = true, hour24 = true)
        TravelModeSetting.MANUAL_IMPERIAL -> ResolvedTravelMode(metric = false, hour24 = false)
    }
}

/**
 * G19 border hysteresis: near a country border, units only switch after sustained
 * travel in the new country (≥5 km moved OR ≥120 s dwell) so border driving never
 * flickers km ↔ mi on every fix.
 */
class BorderHysteresisTracker {
    private var candidateCountry: String? = null
    private var candidateSinceMillis: Long = 0L
    private var candidateDistanceMeters: Double = 0.0

    /**
     * @param movedMeters distance travelled since the previous call.
     * @return the effective imperial flag after this update.
     */
    fun update(
        country: String?,
        movedMeters: Double,
        nowMillis: Long,
        currentImperial: Boolean,
    ): Boolean {
        val normalized = country?.trim()?.uppercase()
        val candidateImperial = TravelModeResolver.isImperialCountry(normalized)
        if (candidateImperial == currentImperial) {
            candidateCountry = null
            candidateDistanceMeters = 0.0
            return currentImperial
        }
        if (candidateCountry != normalized) {
            candidateCountry = normalized
            candidateSinceMillis = nowMillis
            candidateDistanceMeters = 0.0
        }
        candidateDistanceMeters += movedMeters.coerceAtLeast(0.0)
        val sustained = candidateDistanceMeters >= DISTANCE_THRESHOLD_METERS ||
            nowMillis - candidateSinceMillis >= DWELL_THRESHOLD_MS
        if (sustained) {
            candidateCountry = null
            candidateDistanceMeters = 0.0
            return candidateImperial
        }
        return currentImperial
    }

    fun reset() {
        candidateCountry = null
        candidateSinceMillis = 0L
        candidateDistanceMeters = 0.0
    }

    companion object {
        const val DISTANCE_THRESHOLD_METERS = 5_000.0
        const val DWELL_THRESHOLD_MS = 120_000L
    }
}
