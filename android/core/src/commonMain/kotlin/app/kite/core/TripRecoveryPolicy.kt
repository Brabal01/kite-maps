package app.kite.core

/** I6: the persisted trip fields needed to decide whether it may be offered again. */
data class TripRecoveryCandidate(
    val destinationName: String,
    val destinationLat: Double,
    val destinationLng: Double,
    val stops: List<Pair<Double, Double>>,
    val mode: Int,
    val atMillis: Long,
    val nowMillis: Long,
    val arrived: Boolean = false,
    val ended: Boolean = false,
    val simulated: Boolean = false,
)

enum class TripRecoveryDecision {
    OFFER_RESUME,
    DISCARD_EXPIRED,
    DISCARD_INVALID,
    DISCARD_ENDED,
    DISCARD_SIMULATED,
}

object TripRecoveryPolicy {
    const val MAX_RECOVERY_AGE_MS = 2 * 3600_000L
    const val FUTURE_TOLERANCE_MS = 60_000L

    fun decide(candidate: TripRecoveryCandidate): TripRecoveryDecision {
        if (candidate.simulated) return TripRecoveryDecision.DISCARD_SIMULATED
        val modeValid = TravelMode.entries.any { it.raw == candidate.mode }
        val destinationValid = candidate.destinationName.isNotBlank() &&
            validLat(candidate.destinationLat) && validLng(candidate.destinationLng)
        val stopsValid = candidate.stops.all { validLat(it.first) && validLng(it.second) }
        val timeValid = candidate.atMillis <= candidate.nowMillis + FUTURE_TOLERANCE_MS
        if (!modeValid || !destinationValid || !stopsValid || !timeValid) return TripRecoveryDecision.DISCARD_INVALID
        if (candidate.ended || candidate.arrived) return TripRecoveryDecision.DISCARD_ENDED
        val age = candidate.nowMillis - candidate.atMillis
        if (age > MAX_RECOVERY_AGE_MS) return TripRecoveryDecision.DISCARD_EXPIRED
        return TripRecoveryDecision.OFFER_RESUME
    }

    /** G20: a simulated route must never become a resumable real trip. */
    fun shouldSave(simulated: Boolean): Boolean = !simulated

    private fun validLat(v: Double): Boolean = v.isFinite() && v in -90.0..90.0
    private fun validLng(v: Double): Boolean = v.isFinite() && v in -180.0..180.0
}
